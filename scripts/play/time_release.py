"""Prepare and verify the Firebase Android client of the paid Play release."""
import argparse
import base64
import json
import os
from pathlib import Path
import re
import sys
from zipfile import BadZipFile, ZipFile

PROJECT = "hebi-baro-translate-7e53"
NUMBER = "801904060802"
PACKAGE = "com.hebi.livetranslate"
ORIGIN = "https://baro-wallet-prod-801904060802.asia-northeast3.run.app"
# Public certificate of the Play-installed app, distinct from the AAB upload signer.
PLAY_SHA1 = "fffab58abfd98c428a0d3535f93b42d6387b1918"
CLIENT = Path("app/src/release/google-services.json")
BUILD = Path("app/build/generated/source/buildConfig/release/com/charles/livecaptionn/BuildConfig.java")
BUNDLE = Path("app/build/outputs/bundle/release/app-release.aab")


def client_values(config):
    """Return only the resource values expected in the release client's bundle."""
    try:
        project = config["project_info"]
        if (set(config) - {"project_info", "client", "configuration_version"}
                or project["project_id"] != PROJECT or project["project_number"] != NUMBER):
            raise ValueError("Unexpected Android project")
        client, = [item for item in config["client"]
                   if item["client_info"]["android_client_info"]["package_name"] == PACKAGE]
        app = client["client_info"]["mobilesdk_app_id"]
        key = client["api_key"][0]["current_key"]
        oauth = client["oauth_client"]
        web, = [item["client_id"] for item in oauth if item["client_type"] == 3]
        pattern = NUMBER + r"-[a-z0-9]+\.apps\.googleusercontent\.com"
        if (not re.fullmatch("1:" + NUMBER + ":android:[0-9a-f]+", app)
                or not isinstance(key, str) or not key.strip() or not re.fullmatch(pattern, web)):
            raise ValueError("Invalid Android client")
        if not any(item["client_type"] == 1 and re.fullmatch(pattern, item["client_id"])
                   and item["android_info"]["package_name"] == PACKAGE
                   and item["android_info"]["certificate_hash"].lower() == PLAY_SHA1
                   for item in oauth):
            raise ValueError("Missing Play signing client")
        return PROJECT, app, key, web
    except (KeyError, IndexError, TypeError, AttributeError) as error:
        raise ValueError("Malformed Android client") from error


def decode_client(encoded):
    config = json.loads(base64.b64decode(encoded.strip(), validate=True))
    client_values(config)
    return config


def verify(build, config, bundle):
    # R8 folds BuildConfig constants. Check their generated values and the actual AAB.
    for declaration in (
            f'String APPLICATION_ID = "{PACKAGE}";', 'String BUILD_TYPE = "release";',
            'boolean TIME_METERING_ENABLED = true;', 'boolean TIME_SALES_ENABLED = true;',
            f'String CAPTION_RELAY_ORIGIN = "{ORIGIN}";'):
        if f"public static final {declaration}" not in build:
            raise ValueError("Release wallet settings not applied")
    with ZipFile(bundle) as archive:
        resources = archive.read("base/resources.pb")
        if any(value.encode() not in resources for value in client_values(config)):
            raise ValueError("Missing Android login resources")
        needed = {ORIGIN.encode(), b"/v1/account/", b"time_30m", b"time_60m", b"time_180m"}
        for entry in archive.namelist():
            if re.fullmatch(r"base/dex/classes\d*\.dex", entry):
                data = archive.read(entry)
                needed = {item for item in needed if item not in data}
        if needed:
            raise ValueError("Missing production wallet or time product")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("prepare", "verify"))
    mode = parser.parse_args().mode
    try:
        if mode == "prepare":
            config = decode_client(os.environ["GOOGLE_SERVICES_JSON_B64"])
            CLIENT.parent.mkdir(parents=True, exist_ok=True)
            with CLIENT.open("x", encoding="utf-8") as output:
                json.dump(config, output)
            print("Verified Firebase Android client, Play app signing fingerprint and OAuth clients.")
        else:
            verify(BUILD.read_text(encoding="utf-8"), json.loads(CLIENT.read_bytes()), BUNDLE)
            print("Verified release login resources, metering, sales, production relay and three products.")
    except (ValueError, OSError, KeyError, BadZipFile):
        # Never include client values, exception details or raw JSON in Actions logs.
        sys.exit("Paid Play release blocked. Check the Android client, release configuration and AAB.")


if __name__ == "__main__":
    main()
