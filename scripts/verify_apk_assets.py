#!/usr/bin/env python3
"""Keep offline speech and translation assets out of phone and emulator builds."""
import argparse
from pathlib import Path
from zipfile import ZipFile

OFFLINE_ASSETS = ("assets/models/", "assets/speech/", "assets/language-id/",
                  "assets/qwen3-asr/", "assets/translation/", "assets/vosk/")
OFFLINE_NATIVE = ("liblivecaption_translation", "libsherpa-onnx", "libonnxruntime",
                  "libllama", "libggml", "libvosk")


def verify_apk(path):
    with ZipFile(path) as apk:
        names = apk.namelist()
        if len(names) != len(set(names)):
            raise RuntimeError("Duplicate APK entries cannot be verified")
        for name in names:
            lower = name.lower()
            if (lower.startswith(OFFLINE_ASSETS) or lower.endswith((".gguf", ".onnx"))
                    or (lower.endswith(".so") and lower.rsplit("/", 1)[-1].startswith(OFFLINE_NATIVE))):
                raise RuntimeError(f"Offline recognition or translation artifact in APK: {name}")
        for abi in ("arm64-v8a", "x86_64"):
            ocr = f"lib/{abi}/libmlkit_google_ocr_pipeline.so"
            if ocr not in names or apk.getinfo(ocr).file_size == 0:
                raise RuntimeError(f"Bundled comic OCR runtime is missing for {abi}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    verify_apk(parser.parse_args().apk)
    print("Verified online-only translation and bundled comic OCR for arm64-v8a and x86_64")
