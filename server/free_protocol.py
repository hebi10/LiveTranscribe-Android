"""Validate the Android LIVE-006 protocol. Never forward an untrusted object."""
import base64
from dataclasses import dataclass
from hashlib import sha256
import json
import re
from time import monotonic

UUID4 = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
ASR = "conversation.item.input_audio_transcription."
PCM_RATE = 24_000 * 2
FRAME_RATE = 128


class RelayError(Exception):
    """Only locally selected reasons reach the client."""

    def __init__(self, code):
        self.code = code


def parse(raw: str) -> dict:
    def unique(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError
            result[key] = value
        return result

    obj = json.loads(raw, object_pairs_hook=unique)
    if not isinstance(obj, dict) or not isinstance(obj.get("type", ""), str):
        raise ValueError
    return obj


@dataclass(frozen=True)
class Capture:
    task: str
    language: str
    safety_id: str


def ticket_details(raw: bytes) -> tuple[Capture, str]:
    obj = parse(raw.decode("utf-8"))
    if (obj.keys() != {"task", "language", "installation", "nonce"}
            or obj["task"] not in ("transcribe", "translate")
            or obj["language"] not in ("auto", "en", "ja")
            or any(not isinstance(obj[k], str) or not UUID4.fullmatch(obj[k])
                   for k in ("installation", "nonce"))):
        raise ValueError
    return Capture(obj["task"], obj["language"], installation_id(obj["installation"])), obj["nonce"]


def installation_id(installation: str) -> str:
    return sha256(b"livetranscribe-free-v1\n" + installation.encode("utf-8")).hexdigest()


def configuration(capture: Capture, *, upstream=False) -> dict:
    if capture.task == "translate":
        session = {"audio": {"output": {"language": "ko"}}}
    else:
        speech = {"model": "gpt-live-transcribe"}
        if capture.language != "auto":
            # Android uses one hint. gpt-live-transcribe requires a list.
            if upstream:
                speech["languages"] = [capture.language]
            else:
                speech["language"] = capture.language
        session = {"type": "transcription", "audio": {"input": {
            "format": {"type": "audio/pcm", "rate": 24_000},
            "transcription": speech,
            "turn_detection": None,
        }}}
    return {"type": "session.update", "session": session}


class AudioInput:
    """24 kHz mono PCM16. Allow a two-second burst, never bank unused time."""

    def __init__(self, task: str):
        self.translation = task == "translate"
        self.append = "session.input_audio_buffer.append" if self.translation else "input_audio_buffer.append"
        self.last = monotonic()
        self.bytes_left = 2 * PCM_RATE
        self.frames_left = 2 * FRAME_RATE
        self.turn = 0
        self.total_bytes = 0
        self.closed = False

    def accept(self, event: dict) -> dict:
        now = monotonic()
        elapsed = now - self.last
        self.last = now
        self.frames_left = min(2 * FRAME_RATE, self.frames_left + elapsed * FRAME_RATE) - 1
        self.bytes_left = min(2 * PCM_RATE, self.bytes_left + elapsed * PCM_RATE)
        kind = event.get("type")
        if self.closed or self.frames_left < 0:
            raise RelayError("config")
        if kind == self.append and event.keys() == {"type", "audio"}:
            audio = event["audio"]
            if not isinstance(audio, str) or not 4 <= len(audio) <= 12_800:
                raise RelayError("config")
            try:
                pcm = base64.b64decode(audio, validate=True)
            except ValueError:
                raise RelayError("config") from None
            size = len(pcm)
            if (not 2 <= size <= 9_600 or size % 2 or size > self.bytes_left
                    or base64.b64encode(pcm).decode("ascii") != audio):
                raise RelayError("config")
            self.bytes_left -= size
            if not self.translation:
                # Android commits or clears at 12 s, plus at most one 200 ms frame.
                self.turn += size
                if self.turn > 13 * PCM_RATE:
                    raise RelayError("config")
            self.total_bytes += size
            return {"type": self.append, "audio": audio}
        if event.keys() != {"type"}:
            raise RelayError("config")
        if self.translation and kind == "session.close":
            self.closed = True
        elif not self.translation and self.turn and kind in ("input_audio_buffer.commit", "input_audio_buffer.clear"):
            self.turn = 0
        else:
            raise RelayError("config")
        return {"type": kind}


def provider_event(task: str, event: dict) -> dict | None:
    """Project text and optional frame timing. No raw errors, audio, usage or session data."""
    kind = event.get("type")
    if kind == "error":
        details = event.get("error")
        code = details.get("code") if isinstance(details, dict) else None
        if code in ("invalid_api_key", "invalid_authentication", "authentication_error", "unauthorized",
                    "model_not_found", "invalid_model"):
            raise RelayError("config")
        if code in ("insufficient_quota", "rate_limit_exceeded", "credit_balance_exhausted", "quota_exceeded"):
            raise RelayError("quota")
        if code == "server_error" or isinstance(details, dict) and details.get("type") == "server_error":
            raise RelayError("server")
        raise RelayError("upstream")
    if kind == "session.updated":
        return {"type": kind}
    output = {"type": kind}
    if task == "translate":
        if kind == "session.closed":
            return output
        if kind != "session.output_transcript.delta":
            return None
        field = "delta"
        # Frame offset, not a timestamp or an event ID. Several words can share it.
        elapsed = event.get("elapsed_ms")
        if type(elapsed) is int and 0 <= elapsed <= 2_147_483_647:
            output["elapsed_ms"] = elapsed
    else:
        if kind == ASR + "failed":
            raise RelayError("upstream")
        if kind not in ("input_audio_buffer.committed", ASR + "delta", ASR + "completed"):
            return None
        item = event.get("item_id")
        if not isinstance(item, str) or not re.fullmatch(r"[A-Za-z0-9_.:-]{1,128}", item):
            raise RelayError("upstream")
        output["item_id"] = item
        if kind == "input_audio_buffer.committed":
            return output
        field = "delta" if kind == ASR + "delta" else "transcript"
    text = event.get(field)
    if not isinstance(text, str) or len(text.encode("utf-16-le")) > 2 * 8192:
        raise RelayError("upstream")
    output[field] = text
    return output
