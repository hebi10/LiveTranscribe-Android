"""Release-only Firebase client wiring and paid bundle checks. Synthetic data only."""
import base64
import copy
import io
import json
from pathlib import Path
import sys
import unittest
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "scripts/play"))
ORIGIN = "https://baro-wallet-prod-801904060802.asia-northeast3.run.app"
PACKAGE = "com.hebi.livetranslate"
WEB = "801904060802-example.apps.googleusercontent.com"
APP_ID = "1:801904060802:android:" + "a" * 20
CONFIG = {
    "project_info": {"project_id": "hebi-baro-translate-7e53", "project_number": "801904060802"},
    "client": [{
        "client_info": {"mobilesdk_app_id": APP_ID, "android_client_info": {"package_name": PACKAGE}},
        "oauth_client": [
            {"client_type": 1, "client_id": "801904060802-android.apps.googleusercontent.com",
             "android_info": {"package_name": PACKAGE, "certificate_hash": "fffab58abfd98c428a0d3535f93b42d6387b1918"}},
            {"client_type": 3, "client_id": WEB}
        ],
        "api_key": [{"current_key": "synthetic-key"}],
    }],
}
BUILD = f"""
  public static final String APPLICATION_ID = "{PACKAGE}";
  public static final String BUILD_TYPE = "release";
  public static final boolean TIME_METERING_ENABLED = true;
  public static final boolean TIME_SALES_ENABLED = true;
  public static final String CAPTION_RELAY_ORIGIN = "{ORIGIN}";
"""
DEX = f"{ORIGIN} /v1/account/ time_30m time_60m time_180m"
RES = f"{APP_ID} {WEB} synthetic-key hebi-baro-translate-7e53"


def bundle(dex=DEX, resources=RES):
    payload = io.BytesIO()
    with ZipFile(payload, "w") as archive:
        archive.writestr("base/dex/classes.dex", dex)
        archive.writestr("base/resources.pb", resources)
    payload.seek(0)
    return payload


class PaidReleaseTests(unittest.TestCase):
    def test_only_play_release_provisions_the_client_and_checks_it_before_artifact_upload(self):
        release = (ROOT / ".github/workflows/play-internal.yml").read_text(encoding="utf-8")
        self.assertIn("python3 scripts/play/time_release.py prepare", release)
        self.assertEqual(1, release.count("secrets.GOOGLE_SERVICES_JSON_B64"))
        self.assertNotIn("GOOGLE_SERVICES_JSON_B64", (ROOT / ".github/workflows/build.yml").read_text())
        build = release.split("- name: Build release AAB and APK with the existing release signer")[1].split("- name:")[0]
        for option in ("-PtimeSalesEnabled=true", "-PtimeMeteringEnabled=true", "-PcaptionRelayOrigin=" + ORIGIN):
            self.assertIn(option, build)
        self.assertNotIn("GOOGLE_SERVICES_JSON_B64", build)
        self.assertLess(release.index("time_release.py prepare"), release.index("bundleRelease"))
        self.assertLess(release.index("bundleRelease"), release.index("python3 scripts/play/time_release.py verify"))
        self.assertLess(release.index("time_release.py verify"), release.index("actions/upload-artifact"))
        self.assertIn("if: always() && steps.time_config.outcome == 'success'", release)
        self.assertIn("rm -f -- app/src/release/google-services.json", release)

    def verifier(self):
        self.assertTrue((ROOT / "scripts/play/time_release.py").is_file(), "Missing paid build verifier")
        import time_release
        return time_release

    def test_client_configuration_requires_a_release_package_and_both_oauth_clients(self):
        check = self.verifier().client_values
        self.assertIn(WEB, check(CONFIG))
        for path, value in [
            (("project_info", "project_id"), "unrelated"),
            (("project_info", "project_number"), "123"),
            (("client", 0, "client_info", "android_client_info", "package_name"), PACKAGE + ".debug"),
            (("client", 0, "client_info", "mobilesdk_app_id"), "1:123:android:abcd"),
            (("client", 0, "oauth_client", 0, "android_info", "certificate_hash"), "b" * 40),
            (("client", 0, "oauth_client", 0, "android_info", "package_name"), PACKAGE + ".debug"),
            (("client", 0, "oauth_client", 1, "client_id"), "not-an-oauth-client"),
            (("client", 0, "api_key"), []),
            (("client",), CONFIG["client"] * 2),
        ]:
            with self.subTest(path=path), self.assertRaises(ValueError):
                source = copy.deepcopy(CONFIG)
                target = source
                for part in path[:-1]:
                    target = target[part]
                target[path[-1]] = value
                check(source)

    def test_rejects_malformed_input_and_non_client_credentials(self):
        decode = self.verifier().decode_client
        def encode(obj):
            return base64.b64encode(json.dumps(obj).encode()).decode()
        self.assertEqual(CONFIG, decode(encode(CONFIG)))
        for value in ("", "***", "e30=", encode(dict(CONFIG, private_key="synthetic-private"))):
            with self.subTest(), self.assertRaises(ValueError):
                decode(value)

    def test_artifact_requires_sales_metering_production_origin_and_matching_resources(self):
        verify = self.verifier().verify
        verify(BUILD, CONFIG, bundle())
        for field in ("TIME_METERING_ENABLED", "TIME_SALES_ENABLED"):
            with self.subTest(field=field), self.assertRaises(ValueError):
                verify(BUILD.replace(field + " = true", field + " = false"), CONFIG, bundle())
        for source in (BUILD.replace(ORIGIN, "https://example.invalid"), BUILD.replace("release", "debug")):
            with self.assertRaises(ValueError):
                verify(source, CONFIG, bundle())
        for data in (bundle(DEX.replace(ORIGIN, "https://example.invalid")),
                     bundle(DEX.replace("time_30m", "")), bundle(resources=RES.replace(WEB, ""))):
            with self.assertRaises(ValueError):
                verify(BUILD, CONFIG, data)


if __name__ == "__main__":
    unittest.main()
