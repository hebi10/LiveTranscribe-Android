from pathlib import Path
import tempfile
import unittest
import warnings
from zipfile import ZipFile

import verify_apk_assets as audit


class ApkAssetsTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.apk = Path(directory.name) / "fixture.apk"
        self.files = {
            "AndroidManifest.xml": b"manifest",
            "assets/mlkit-google-ocr-models/recognizer.tflite": b"comic OCR",
            "lib/arm64-v8a/libmlkit_google_ocr_pipeline.so": b"arm",
            "lib/x86_64/libmlkit_google_ocr_pipeline.so": b"x86",
        }

    def verify(self):
        with ZipFile(self.apk, "w") as output:
            for name, contents in self.files.items():
                output.writestr(name, contents)
        audit.verify_apk(self.apk)

    def test_bundled_comic_ocr_remains_available_on_phone_and_emulator(self):
        self.verify()
        for abi in ("arm64-v8a", "x86_64"):
            with self.subTest(abi=abi):
                name = f"lib/{abi}/libmlkit_google_ocr_pipeline.so"
                original = self.files.pop(name)
                with self.assertRaisesRegex(RuntimeError, abi):
                    self.verify()
                self.files[name] = original

    def test_offline_asr_translation_and_support_artifacts_are_rejected(self):
        for name in (
            "assets/models/legacy.bin", "assets/translation/model.gguf",
            "assets/asr/encoder.onnx", "assets/speech/silero_vad.onnx",
            "assets/language-id/tiny/tokens.txt", "assets/other/model.GGUF",
            "assets/other/encoder.ONNX", "lib/x86_64/libsherpa-onnx-jni.so",
            "lib/arm64-v8a/liblivecaption_translation.so", "lib/arm64-v8a/libonnxruntime.so",
            "lib/x86_64/libllama.so", "lib/x86_64/libggml-cpu.so",
        ):
            with self.subTest(name=name):
                self.files[name] = b"unexpected"
                with self.assertRaisesRegex(RuntimeError, "Offline"):
                    self.verify()
                del self.files[name]

    def test_rejects_duplicate_entries(self):
        self.verify()
        with ZipFile(self.apk, "a") as output, warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            output.writestr("AndroidManifest.xml", b"second manifest")
        with self.assertRaisesRegex(RuntimeError, "Duplicate"):
            audit.verify_apk(self.apk)


if __name__ == "__main__":
    unittest.main()
