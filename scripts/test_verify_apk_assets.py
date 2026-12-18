from io import BytesIO
import unittest
from zipfile import ZipFile

import verify_apk_assets as audit


class ApkAssetsTest(unittest.TestCase):
    def setUp(self):
        self.files = {
            "AndroidManifest.xml": "com.hebi.livetranslate.debug".encode("utf-16le"),
            "classes.dex": b"dex\n039\x00" + bytes(104),
        }

    def verify(self):
        apk = BytesIO()
        with ZipFile(apk, "w") as output:
            for name, contents in self.files.items():
                output.writestr(name, contents)
        apk.seek(0)
        audit.verify_apk(apk)

    def test_model_free_application_with_optional_non_ai_libraries(self):
        self.verify()
        self.files["lib/arm64-v8a/libunrelated.so"] = b"checked by verify_native"
        self.verify()

    def test_local_models_and_runtimes_are_rejected(self):
        for name in ("assets/models/legacy.bin", "assets/translation/model.GGUF",
                     "assets/asr/encoder.onnx", "assets/speech/silero_vad.onnx",
                     "assets/language-id/tiny/vocab.txt", "res/raw/old.tflite",
                     "lib/arm64-v8a/liblivecaption_translation.so", "lib/x86_64/libsherpa-onnx-jni.so",
                     "lib/arm64-v8a/libllama.so", "lib/arm64-v8a/libonnxruntime.so"):
            with self.subTest(name=name):
                self.files[name] = b"unexpected"
                with self.assertRaisesRegex(RuntimeError, "bundled"):
                    self.verify()
                del self.files[name]

    def test_unrelated_or_empty_archive_is_rejected(self):
        for name in tuple(self.files):
            with self.subTest(name=name):
                content = self.files.pop(name)
                with self.assertRaises(RuntimeError):
                    self.verify()
                self.files[name] = content
        self.files["AndroidManifest.xml"] = b"com.example.other"
        with self.assertRaises(RuntimeError):
            self.verify()


if __name__ == "__main__":
    unittest.main()
