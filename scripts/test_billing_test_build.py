"""Static policy checks for the opt-in, local Play license APK. No Android build or keys needed."""
from pathlib import Path
import re
import unittest


BUILD = (Path(__file__).resolve().parents[1] / "app/build.gradle.kts").read_text(encoding="utf-8")


class BillingTestBuildPolicyTest(unittest.TestCase):
    def test_only_the_explicit_local_apk_task_can_enable_the_variant(self):
        self.assertIn('gradle.startParameter.projectProperties["baroLicenseTest"] == "true"', BUILD)
        self.assertRegex(BUILD, r'if \(baroLicenseTest\) \{\s*create\("billingTest"\) \{')
        self.assertIn('require(gradle.startParameter.taskNames == listOf(":app:assembleBillingTest"))', BUILD)
        self.assertIn('require(!includeAdsSdk && playCaptureAbi == null)', BUILD)
        self.assertIn('require(timeMetering && options["timeMeteringEnabled"] == "true")', BUILD)
        self.assertIn('require(!timeSales || options["timeSalesEnabled"] == "true")', BUILD)
        self.assertIn('require(options["captionRelayOrigin"] == captionRelayOrigin &&', BUILD)
        self.assertIn('file("src/billingTest").resolve(com.google.gms.googleservices.GoogleServicesTask.JSON_FILE_NAME)', BUILD)

    def test_relay_pattern_accepts_only_qa_cloud_run_origins(self):
        pattern = re.search(r'val billingTestOrigin = Regex\("""(.*?)"""\)', BUILD)
        self.assertIsNotNone(pattern, "Missing license APK relay allowlist")
        allowed = re.compile(pattern.group(1))
        for ok in ("https://baro-wallet-qa-123456.asia-northeast3.run.app",
                   "https://baro-wallet-qa-123456-asia-northeast3.run.app",
                   "https://baro-wallet-qa-develop-abc-du.a.run.app"):
            self.assertIsNotNone(allowed.fullmatch(ok), ok)
        for bad in ("https://baro-wallet.run.app", "https://baro-wallet-qa-.run.app",
                    "http://baro-wallet-qa-example.run.app", "https://baro-wallet-qa-x.run.app/",
                    "https://baro-wallet-qa-x.run.app#test", "https://baro-wallet-qa-x.run.app:443",
                    "https://baro-wallet-qa-x.run.app?prod", "https://baro-wallet-qa-x.run.app.example.org",
                    "https://baro-wallet-qa-x@prod.run.app", "https://baro-wallet-qa-x..run.app"):
            self.assertIsNone(allowed.fullmatch(bad), bad)

    def test_license_package_inherits_debug_signing_and_excludes_live_endpoints(self):
        self.assertIn('applicationId = "com.hebi.livetranslate"', BUILD)
        self.assertIn('applicationIdSuffix = ".debug"', BUILD)
        marker = 'create("billingTest") {'
        self.assertEqual(1, BUILD.count(marker))
        variant = BUILD.partition(marker)[2].partition("\n            }")[0]
        self.assertIn('initWith(getByName("debug"))', variant)
        self.assertIn('check(isDebuggable && signingConfig?.name == "debug")', variant)
        self.assertIn("applicationIdSuffix = null", variant)
        self.assertNotIn("existingRelease", variant)
        self.assertIn('buildConfigField("boolean", "GMA_ADS_ENABLED", "false")', variant)
        self.assertIn('buildConfigField("long", "PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER", "0L")', variant)
        self.assertIn(r'buildConfigField("String", "BILLING_VERIFIER_URL", "\"\"")', variant)
        self.assertIn('getByName("billingTest").manifest.srcFile("src/noAds/AndroidManifest.xml")', BUILD)


if __name__ == "__main__":
    unittest.main()
