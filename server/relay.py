"""LIVE-005 authenticated streaming boundary, served as relay:app from server/."""
import asyncio
import contextlib
import json
import struct
import time

from fastapi import FastAPI, WebSocket

from relay_provider import RelayError, open_provider
from wallet import Session, WalletError, redeem, router
from wallet_ledger import RATE

app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
app.include_router(router)

MAX_TURN = 3 * RATE
QUIET_END = 550 * RATE // 1000
SILENCE_LIMIT = 10 * RATE
ERROR_CODES = {"auth", "balance", "busy", "upstream", "silence", "config", "connection"}


def remaining_ms(samples: int) -> int:
    # Preserve sub-second tails; only display zero once the sample balance is zero.
    return (1000 * samples + RATE - 1) // RATE


def check_start(text: str) -> tuple[str, str]:
    try:
        if len(text) > 512:
            raise ValueError
        data = json.loads(text)
        if (not isinstance(data, dict) or data.get("type") != "start"
                or data.get("task") not in ("translate", "transcribe")
                or data.get("language") not in ("auto", "ja", "en")):
            raise ValueError
        return data["task"], data["language"]
    except (ValueError, TypeError):
        raise RelayError("config") from None


def check_pace(start: float, samples: int):
    # Two seconds of network jitter are permitted. Never ingest an accelerated file.
    if samples > RATE * (time.monotonic() - start + 2):
        raise RelayError("config")


class LiveStream:
    def __init__(self, socket: WebSocket, account: Session, provider, task: str):
        self.socket, self.account, self.provider, self.task = socket, account, provider, task
        self.sequence = self.samples = self.turn_id = 0
        self.held = self.sent = self.delivered = 0
        self.turn = self.quiet = self.silent = self.gap = 0
        self.pending = None
        self.started = None
        self.deadline = 0.0
        self.has_voice = False
        self.unrecognized = 0

    async def reserve(self):
        self.deadline = asyncio.get_running_loop().time() + 27
        self.held = await asyncio.to_thread(self.account.reserve)
        if self.held <= 0:
            raise RelayError("balance")
        self.sent = self.delivered = 0

    async def settle(self):
        if self.held:
            self.held = 0
            # Cancelling a coroutine cannot cancel a running Firestore thread. Do
            # not let session.close race a debit for already delivered captions.
            write = asyncio.create_task(asyncio.to_thread(self.account.settle, self.delivered))
            try:
                return await asyncio.shield(write)
            except asyncio.CancelledError:
                await write
                raise
        return self.account.remaining_samples

    async def _complete(self, turn_id, samples):
        # This task may run while the next turn's raw audio is streaming.
        async with asyncio.timeout(8):
            original = await self.provider.transcript()
            if not original:
                # An unintelligible turn has no billable output.
                self.unrecognized += samples
                if self.unrecognized >= SILENCE_LIMIT:
                    raise RelayError("silence")
                return
            self.unrecognized = 0
            text = original
            if self.task == "translate":
                await self.socket.send_json({
                    "type": "caption", "id": turn_id, "original": original, "text": "", "final": False,
                })
                text = await self.provider.translate(original)
            await self.socket.send_json({
                "type": "caption", "id": turn_id, "original": original, "text": text, "final": True,
            })
            self.delivered += samples
            if self.delivered < self.held:
                await self.socket.send_json({
                    "type": "balance",
                    "remainingMs": remaining_ms(self.account.remaining_samples - self.delivered),
                })

    async def drain(self):
        if self.pending is not None:
            work, self.pending = self.pending, None
            await work

    async def commit(self):
        if self.turn:
            await self.drain()
            await self.provider.commit()
            self.turn_id += 1
            self.pending = asyncio.create_task(self._complete(self.turn_id, self.turn + self.gap))
            self.turn = self.quiet = self.gap = 0

    async def _write(self, pcm: bytes):
        # One provider commit in flight. Every commit stays inside exactly one hold.
        while pcm:
            samples = min(len(pcm) // 2, self.held - self.sent, MAX_TURN - self.turn)
            chunk, pcm = pcm[:samples * 2], pcm[samples * 2:]
            await self.provider.append(chunk)
            self.turn += samples
            self.sent += samples
            energy = sum(x * x for (x,) in struct.iter_unpack("<h", chunk))
            self.quiet = self.quiet + samples if energy < samples * 240**2 else 0
            if self.turn >= MAX_TURN or self.quiet >= QUIET_END or self.sent >= self.held:
                await self.commit()
            if self.sent >= self.held:
                await self.drain()
                remaining = await self.settle()
                await self.socket.send_json({"type": "balance", "remainingMs": remaining_ms(remaining)})
                if remaining == 0:
                    raise RelayError("balance")
                # A short final hold with no transcript did not spend any time.
                # Do not split the rest of this frame into repeated tiny, padded
                # ASR requests against the same remaining sample(s).
                if self.delivered == 0:
                    raise RelayError("silence")
                await self.reserve()

    async def audio(self, frame: bytes):
        if not 6 <= len(frame) <= RATE * 2 + 4 or len(frame) % 2:
            raise RelayError("config")
        if struct.unpack_from(">I", frame)[0] != self.sequence:
            raise RelayError("config")
        self.sequence += 1
        self.samples += (len(frame) - 4) // 2
        check_pace(self.started, self.samples)
        if self.pending is not None and self.pending.done():
            await self.drain()
        pcm = frame[4:]
        if not any(pcm):
            # Protected playback often returns all-zero samples. Delay metering a
            # gap until another signal arrives. Never send a blocked stream to ASR.
            self.silent += len(pcm) // 2
            if self.silent >= QUIET_END:
                await self.commit()
            if self.silent >= SILENCE_LIMIT:
                await self.drain()
                raise RelayError("silence")
            return
        if self.has_voice and self.silent:
            # Assign an inter-phrase gap to the next successful caption. It is
            # never charged on its own. Prioritize the real frame over the gap
            # when only a fraction of a second is left in the current hold.
            gap = min(self.silent, max(0, self.held - self.sent - len(pcm) // 2))
            self.sent += gap
            self.gap += gap
        self.silent = 0
        self.has_voice = True
        await self._write(pcm)


async def read_frames(socket: WebSocket, frames: asyncio.Queue):
    # Continue observing disconnects while an ASR commit or translation is in
    # flight. The queue is bounded and belongs only to this socket.
    while True:
        message = await socket.receive()
        if message["type"] != "websocket.receive":
            raise RelayError("connection")
        await frames.put(message)
        if message.get("bytes") is None:
            return  # finish is the only allowed text message after start


async def consume_frames(stream: LiveStream, frames: asyncio.Queue):
    while True:
        # Apply the lease limit even if a peer trickles sub-frame messages.
        async with asyncio.timeout_at(stream.deadline):
            message = await asyncio.wait_for(frames.get(), timeout=5)
            if message.get("bytes") is not None:
                await stream.audio(message["bytes"])
                continue
            text = message.get("text") or ""
            try:
                if len(text) > 64 or json.loads(text) != {"type": "finish"}:
                    raise RelayError("config")
            except ValueError:
                raise RelayError("config")
            await stream.commit()
            await stream.drain()
            remaining = await stream.settle()
            await stream.socket.send_json({"type": "balance", "remainingMs": remaining_ms(remaining)})
            await stream.socket.send_json({"type": "closed"})
            return


async def play(stream: LiveStream):
    try:
        await stream.reserve()
        await stream.socket.send_json({
            "type": "ready", "remainingMs": remaining_ms(stream.account.remaining_samples),
        })
        stream.started = time.monotonic()
        frames = asyncio.Queue(maxsize=10)
        reader = asyncio.create_task(read_frames(stream.socket, frames))
        worker = asyncio.create_task(consume_frames(stream, frames))
        try:
            done, _ = await asyncio.wait((reader, worker), return_when=asyncio.FIRST_COMPLETED)
            if reader in done:
                await reader  # disconnect cancels the worker, normal finish drains it
            await worker
        finally:
            reader.cancel()
            worker.cancel()
            await asyncio.gather(reader, worker, return_exceptions=True)
    finally:
        # Pause/revocation and abrupt disconnect skip the final commit. Only
        # captions already handed to the client survive cancellation.
        if stream.pending is not None:
            stream.pending.cancel()
            await asyncio.gather(stream.pending, return_exceptions=True)
        await stream.settle()


@app.websocket("/v1/live")
async def websocket_live(socket: WebSocket):
    await socket.accept()
    session = None
    error = None
    try:
        auth = socket.headers.get("authorization", "")
        if not auth.startswith("Bearer ") or not 7 < len(auth) <= 1024:
            raise RelayError("auth")
        task, language = check_start(await asyncio.wait_for(socket.receive_text(), timeout=5))
        session = await asyncio.to_thread(redeem, auth[7:])
        async with contextlib.AsyncExitStack() as stack:
            async with asyncio.timeout(8):
                provider = await stack.enter_async_context(open_provider(session.account_id, language))
            # Release the account lease before waiting for an upstream close
            # handshake so that pausing and immediately resuming cannot deadlock.
            try:
                await play(LiveStream(socket, session, provider, task))
            finally:
                await asyncio.to_thread(session.close)
                session = None
    except WalletError as exc:
        error = {"forbidden": "auth", "expired": "auth"}.get(exc.code, exc.code)
    except RelayError as exc:
        error = str(exc)
    except TimeoutError:
        error = "connection"
    except Exception:
        # SDK exceptions may contain signed URLs, provider bodies and transcripts.
        error = "upstream"
    finally:
        if session is not None:
            with contextlib.suppress(Exception):
                await asyncio.to_thread(session.close)
        with contextlib.suppress(Exception):
            if error:
                await socket.send_json({"type": "error", "code": error if error in ERROR_CODES else "upstream"})
            await socket.close()
