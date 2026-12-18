#!/usr/bin/env python3
"""Enforce the online-only model boundary on debug and signed release APKs."""
import argparse
from pathlib import Path
from zipfile import ZipFile

from play.verify_native import verify_payload


def verify_apk(path):
    with ZipFile(path) as apk:
        verify_payload(apk, apk=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    verify_apk(parser.parse_args().apk)
    print("Verified application payload and absence of local AI assets and runtimes")
