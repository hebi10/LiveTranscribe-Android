"""Exercise the allowlist in the real relay without any sockets, client or API keys."""
import unittest

from server.free_protocol import provider_event


class TranslationTimingTest(unittest.TestCase):
    def test_translation_keeps_optional_frame_position_and_only_approved_fields(self):
        event = {"type": "session.output_transcript.delta", "delta": " 30분 뒤"}
        for position in (0, 1200, 1200, 1_799_800):
            expected = {**event, "elapsed_ms": position}
            wire = {**expected, "event_id": "private", "audio": "ignored", "usage": {}}
            self.assertEqual(expected, provider_event("translate", wire))

    def test_bad_or_missing_metadata_does_not_cost_a_word_or_invent_an_offset(self):
        event = {"type": "session.output_transcript.delta", "delta": "아닙니다."}
        self.assertEqual(event, provider_event("translate", event))
        for bad in (True, -1, "200", 1.5, None, [], {}, 2**63):
            self.assertEqual(event, provider_event("translate", {**event, "elapsed_ms": bad}))
        self.assertIsNone(provider_event("translate", {"type": "session.output_audio.delta",
                                                       "delta": "ignored", "elapsed_ms": 200}))
        speech = {"type": "conversation.item.input_audio_transcription.delta",
                  "delta": "hello", "item_id": "item1"}
        self.assertEqual(speech, provider_event("transcribe", {**speech, "elapsed_ms": 200}))
