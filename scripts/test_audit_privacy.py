import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


class PrivacyAuditTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        source = Path(__file__).resolve().parents[1]
        for relative in (
            "scripts/audit_privacy.py", "scripts/prepare_language_id.py",
            "app/src/main/java/com/charles/livecaptionn/monetization/PurchaseVerifier.kt",
            "app/src/main/java/com/charles/livecaptionn/monetization/MonetizationPolicy.kt",
            "app/src/main/java/com/charles/livecaptionn/monetization/HomeAdBanner.kt",
            "app/build.gradle.kts", "app/src/main/AndroidManifest.xml",
            "app/src/main/res/xml/data_extraction_rules.xml",
            "app/src/main/java/com/charles/livecaptionn/data/TranscriptHistoryStore.kt",
            "app/src/main/java/com/charles/livecaptionn/speech/OfflineSpokenLanguageIdentifier.kt",
            "app/src/main/java/com/charles/livecaptionn/speech/LanguageRecommendationTracker.kt",
            "app/src/main/java/com/charles/livecaptionn/translation/TranslationModelSetup.kt",
        ):
            target = self.root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source / relative, target)

    def audit(self):
        return subprocess.run([sys.executable, str(self.root / "scripts/audit_privacy.py")],
                              text=True, capture_output=True)

    def test_bundled_comic_ocr_only(self):
        path = self.root / "app/build.gradle.kts"
        source = path.read_text()
        self.assertEqual(0, self.audit().returncode)
        for extra in ("text-recognition:16.0.1", "text-recognition:16.+", "face-detection:16.0.1"):
            path.write_text(source + f'\nimplementation("com.google.mlkit:{extra}")\n')
            self.assertNotEqual(0, self.audit().returncode)
        path.write_text(source)
        unexpected = self.root / "app/src/main/java/com/charles/livecaptionn/Other.kt"
        unexpected.write_text("import com.google.mlkit.vision.text.TextRecognition")
        self.assertNotEqual(0, self.audit().returncode)

    def test_mlkit_dependency_is_rejected(self):
        path = self.root / "app/build.gradle.kts"
        path.write_text(path.read_text() + '\nimplementation("com.google.mlkit:translate:17.0.3")\n')
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Forbidden runtime dependency", result.stderr)

    def test_integrity_sdk_cannot_be_used_outside_monetization(self):
        path = self.root / "app/src/main/java/com/charles/livecaptionn/IntegrityLeak.kt"
        path.write_text("import com.google.android.play.core.integrity.IntegrityManagerFactory\n")
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("isolated package", result.stderr)

    def test_fixed_model_get_transport_is_permitted(self):
        path = self.root / "app/src/main/java/com/charles/livecaptionn/models/ModelDownloadTransport.kt"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('import java.net.URL\nimport javax.net.ssl.HttpsURLConnection\n'
                        'connection.requestMethod = "GET"\nconnection.doOutput = false\n')
        result = self.audit()
        self.assertEqual(0, result.returncode, result.stderr)

    def test_model_transport_cannot_send_request_body(self):
        path = self.root / "app/src/main/java/com/charles/livecaptionn/models/ModelDownloadTransport.kt"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('import java.net.URL\nconnection.requestMethod = "POST"\n'
                        'connection.doOutput = true\nconnection.outputStream.write(text.toByteArray())\n')
        result = self.audit()
        self.assertNotEqual(0, result.returncode)

    def test_cleartext_network_is_rejected(self):
        path = self.root / "app/src/main/AndroidManifest.xml"
        path.write_text(path.read_text().replace('android:usesCleartextTraffic="false"',
                                                'android:usesCleartextTraffic="true"'))
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Cleartext", result.stderr)

    def test_missing_file_domain_is_rejected_even_with_root_exclusion(self):
        path = self.root / "app/src/main/res/xml/data_extraction_rules.xml"
        path.write_text('<data-extraction-rules><cloud-backup><exclude domain="root" path="." />'
                        '</cloud-backup><device-transfer><exclude domain="root" path="." />'
                        '</device-transfer></data-extraction-rules>')
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("backup domains", result.stderr)

    def test_conflicting_internet_declaration_is_rejected(self):
        path = self.root / "app/src/main/AndroidManifest.xml"
        path.write_text(path.read_text().replace('<application',
                        '<uses-permission android:name="android.permission.INTERNET" /><application', 1))
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("INTERNET", result.stderr)

    def test_clean_audit_states_sdk_telemetry_is_not_verified(self):
        result = self.audit()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("SDK internals/telemetry", result.stdout)
        self.assertIn("unverified", result.stdout)

    def test_removed_internet_permission_is_rejected(self):
        path = self.root / "app/src/main/AndroidManifest.xml"
        contents = path.read_text()
        if 'xmlns:tools=' not in contents:
            contents = contents.replace('xmlns:android=',
                'xmlns:tools="http://schemas.android.com/tools" xmlns:android=', 1)
        contents = contents.replace('android:name="android.permission.INTERNET" />',
            'android:name="android.permission.INTERNET" tools:node="remove" />')
        path.write_text(contents)
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("INTERNET", result.stderr)

    def test_missing_network_state_permission_is_rejected(self):
        path = self.root / "app/src/main/AndroidManifest.xml"
        contents = path.read_text()
        path.write_text("\n".join(line for line in contents.splitlines()
            if "android.permission.ACCESS_NETWORK_STATE" not in line))
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("ACCESS_NETWORK_STATE", result.stderr)

    def test_direct_app_network_code_is_still_rejected(self):
        path = self.root / "app/src/main/java/com/charles/livecaptionn/Upload.kt"
        path.write_text("import java.net.HttpURLConnection\n")
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Forbidden behavior", result.stderr)

    def test_only_pinned_caption_websocket_dependency_is_permitted(self):
        build = self.root / "app/build.gradle.kts"
        declaration = 'implementation("com.squareup.okhttp3:okhttp:5.4.0")'
        text = build.read_text(encoding="utf-8")
        if declaration not in text:
            build.write_text(text + "\n" + declaration + "\n", encoding="utf-8")
        result = self.audit()
        self.assertEqual(0, result.returncode, result.stderr)
        build.write_text(build.read_text(encoding="utf-8") +
                         '\nimplementation("com.squareup.okhttp3:logging-interceptor:5.4.0")\n', encoding="utf-8")
        self.assertNotEqual(0, self.audit().returncode)

    def test_caption_network_library_cannot_be_used_from_the_service(self):
        path = self.root / "app/src/main/java/com/charles/livecaptionn/RetainAudio.kt"
        path.write_text("import okhttp3.OkHttpClient\n", encoding="utf-8")
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Forbidden behavior", result.stderr)

    def test_openai_address_cannot_be_used_outside_caption_transport(self):
        path = self.root / "app/src/main/java/com/charles/livecaptionn/OpenAiOutsideTransport.kt"
        path.write_text('const val URL = "wss://api.openai.com/v1/realtime"\n', encoding="utf-8")
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("OpenAI address", result.stderr)

    def test_caption_transport_allows_only_scoped_free_relay(self):
        path = Path("app/src/main/java/com/charles/livecaptionn/cloud/OpenAiCaptionTransport.kt")
        source = (Path(__file__).resolve().parents[1] / path).read_text(encoding="utf-8")
        path = self.root / path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(source, encoding="utf-8")
        self.assertEqual(0, self.audit().returncode)
        for modified in (
            source.replace("/v1/free/stream", "/v1/other"),
            source.replace("/v1/public/ticket", "/v1/free/ticket"),
            source.replace("/v1/public/stream", "/v1/free/stream"),
            source.replace("/v1/free/comic", "/v1/uploads"),
            source + '\nimport android.graphics.Bitmap\n',
            source + '\nval other = "wss://api.openai.com/v1/realtime"\n',
            source + '\nval extra = Request.Builder().url(other)\n',
            source.replace("followRedirects(false)", "followRedirects(true)"),
            source.replace("X-Play-Integrity", "Unused"),
        ):
            path.write_text(modified, encoding="utf-8")
            result = self.audit()
            self.assertNotEqual(0, result.returncode, result.stderr)
            self.assertIn("relay", result.stderr)

    def test_personal_route_is_limited_to_fixed_provider_endpoints(self):
        path = Path("app/src/main/java/com/charles/livecaptionn/cloud/PersonalOpenAiTransport.kt")
        source = (Path(__file__).resolve().parents[1] / path).read_text(encoding="utf-8")
        path = self.root / path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(source, encoding="utf-8")
        self.assertEqual(0, self.audit().returncode)
        for modified in (
            source.replace("api.openai.com", "example.org"),
            source.replace("/v1/responses", "/v1/uploads"),
            source.replace("wss://", "ws://"),
            source + '\nval extra = Request.Builder().url(other)\n',
            source + '\nval origin = BuildConfig.CAPTION_RELAY_ORIGIN\n',
            source + '\nval id = "X-Play-Integrity"\n',
            source + '\nimport android.graphics.Bitmap\n',
            source + '\nval other = OkHttpClient.Builder()\n',
            source.replace('put("store", false)', 'put("store", true)'),
        ):
            path.write_text(modified, encoding="utf-8")
            self.assertNotEqual(0, self.audit().returncode)

    def test_credential_use_is_local_to_the_personal_transport(self):
        path = self.root / "app/src/main/java/com/charles/livecaptionn/Outside.kt"
        path.write_text("val header = store.personalCredential()", encoding="utf-8")
        self.assertNotEqual(0, self.audit().returncode)

    def test_operator_credentials_never_in_app_build_or_client(self):
        path = self.root / "app/build.gradle.kts"
        path.write_text(path.read_text(encoding="utf-8") + '\nval property = "OPENAI_API_KEY"\n', encoding="utf-8")
        self.assertIn("operator credential", self.audit().stderr)
        path.write_text(path.read_text(encoding="utf-8").replace("OPENAI_API_KEY", "test"), encoding="utf-8")
        path = self.root / "app/src/main/java/com/charles/livecaptionn/cloud/CloudCaptionClient.kt"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("val value = legacyStore.readKey()", encoding="utf-8")
        self.assertIn("operator credential", self.audit().stderr)

    def write_browser_link(self, code):
        path = self.root / "app/src/main/java/com/charles/livecaptionn/ui/MainScreen.kt"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(code, encoding="utf-8")

    def test_fixed_external_privacy_policy_is_permitted(self):
        self.write_browser_link('Intent(Intent.ACTION_VIEW, Uri.parse("https://hebi10.github.io/LiveTranscribe-Android/privacy-policy.html"))')
        result = self.audit()
        self.assertEqual(0, result.returncode, result.stderr)

    def test_transcript_in_external_browser_url_is_rejected(self):
        self.write_browser_link('Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/?text=$transcript"))')
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("fixed public privacy policy", result.stderr)

    def test_additional_external_browser_intent_is_rejected(self):
        self.write_browser_link('Intent(Intent.ACTION_VIEW, Uri.parse("https://hebi10.github.io/LiveTranscribe-Android/privacy-policy.html"))\nIntent(Intent.ACTION_VIEW, arbitraryUri)')
        self.assertNotEqual(0, self.audit().returncode)

    def test_device_transfer_shared_preferences_exclusion_is_required(self):
        path = self.root / "app/src/main/res/xml/data_extraction_rules.xml"
        contents = path.read_text()
        start = contents.index("<device-transfer>")
        path.write_text(contents[:start] + contents[start:].replace(
            '<exclude domain="sharedpref" path="." />', '', 1))
        result = self.audit()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("device-transfer", result.stderr)


if __name__ == "__main__":
    unittest.main()
