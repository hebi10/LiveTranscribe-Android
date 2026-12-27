#!/usr/bin/env python3
"""Source-level regression audit; does not inspect SDK internals or device traffic."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET
root = Path(__file__).resolve().parents[1]
app = root / "app"
manifest = (app / "src/main/AndroidManifest.xml").read_text(encoding="utf-8")
build = (app / "build.gradle.kts").read_text(encoding="utf-8")
caption_websocket_dependency = r'^\s*implementation\("com\.squareup\.okhttp3:okhttp:5\.4\.0"\)\s*$'
build_without_caption_websocket = re.sub(caption_websocket_dependency, "", build, count=1, flags=re.MULTILINE)
# Permit the three pinned, bundled comic OCR recognizers once each. Translation,
# remote ML models, dynamic versions and all other ML Kit SDKs stay forbidden.
for artifact in ("text-recognition", "text-recognition-japanese", "text-recognition-chinese"):
    dependency = f'implementation("com.google.mlkit:{artifact}:16.0.1")'
    build_without_caption_websocket = re.sub(r"(?m)^[ \t]*" + re.escape(dependency) + r"[ \t]*$", "",
                                            build_without_caption_websocket, count=1)
blocked_dependencies = (
    "firebase", "play-services-ads", "retrofit", "okhttp",
    "work-runtime", "google-services", "mlkit", "play-services"
)
for item in blocked_dependencies:
    if item in build_without_caption_websocket.lower():
        raise SystemExit(f"Forbidden runtime dependency: {item}")
android = "{http://schemas.android.com/apk/res/android}"
tools = "{http://schemas.android.com/tools}"
manifest_xml = ET.fromstring(manifest)
# Downloads are explicitly requested and may use Wi-Fi or mobile data.
# Network capability alone cannot prove that payloads stay local; audit the
# only permitted model GET transport separately from all other application code.
for permission in ("INTERNET", "ACCESS_NETWORK_STATE"):
    nodes = [node for node in manifest_xml if node.tag.startswith("uses-permission")
             and node.get(android + "name") == f"android.permission.{permission}"]
    if (len(nodes) != 1 or nodes[0].tag != "uses-permission"
            or nodes[0].get(tools + "node") == "remove"
            or nodes[0].get(android + "maxSdkVersion") is not None):
        raise SystemExit(f"Model downloads require one unrestricted {permission} declaration")
application = manifest_xml.find("application")
if application is None or application.get(android + "allowBackup") != "false":
    raise SystemExit("App backups must be disabled")
if application.get(android + "usesCleartextTraffic") != "false":
    raise SystemExit("Cleartext network traffic must be disabled")
if application.get(android + "fullBackupContent") != "false":
    raise SystemExit("Legacy full backups must be disabled")
if application.get(android + "dataExtractionRules") != "@xml/data_extraction_rules":
    raise SystemExit("App must reference the audited backup/transfer rules")

# root only covers the root domain, not files/, preferences, databases or
# device-protected equivalents. Require each applicable domain explicitly.
backup_domains = {"root", "file", "database", "sharedpref", "external",
                  "device_root", "device_file", "device_database", "device_sharedpref"}
rules = ET.parse(app / "src/main/res/xml/data_extraction_rules.xml").getroot()
for operation in ("cloud-backup", "device-transfer"):
    section = rules.find(operation)
    excluded = set() if section is None else {
        node.get("domain") for node in section.findall("exclude") if node.get("path") == "."
    }
    missing = backup_domains - excluded
    if missing:
        raise SystemExit(f"Missing {operation} backup domains: {', '.join(sorted(missing))}")
    if section.findall("include"):
        raise SystemExit(f"Unexpected {operation} backup includes")

history_store = app / "src/main/java/com/charles/livecaptionn/data/TranscriptHistoryStore.kt"
if "context.noBackupFilesDir" not in history_store.read_text(encoding="utf-8"):
    raise SystemExit("Transcript history must use noBackupFilesDir")
bad_patterns = (
    r'\bretrofit2\.',
    r'\bFirebaseApp\b',
    r'\bIntent\.ACTION_SEND\b',
    r'\bBuildConfig\.UPDATE_REPO_OWNER\b',
    r'\bHttpLoggingInterceptor\b',
)
transport = app / "src/main/java/com/charles/livecaptionn/models/ModelDownloadTransport.kt"
caption_transport = app / "src/main/java/com/charles/livecaptionn/cloud/OpenAiCaptionTransport.kt"
personal_transport = caption_transport.with_name("PersonalOpenAiTransport.kt")
personal_store = caption_transport.with_name("OpenAiApiKeyStore.kt")
caption_client = caption_transport.with_name("CloudCaptionClient.kt")
personal_endpoints = {
    '"wss://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate"',
    '"wss://api.openai.com/v1/realtime?intent=transcription"',
    '"https://api.openai.com/v1/responses"',
}
caption_endpoints = {
    '"$origin/v1/free/ticket"', '"$origin/v1/free/stream"', '"$origin/v1/free/comic"',
    '"$origin/v1/public/ticket"', '"$origin/v1/public/stream"',
}
if "OPENAI_API_KEY" in build or "CAPTION_RELAY_ORIGIN" not in build:
    raise SystemExit("Caption relay requires a public origin and no operator credential in the app build")
monetization_root = app / "src/main/java/com/charles/livecaptionn/monetization"
purchase_transport = monetization_root / "PurchaseVerifier.kt"
if not all(value in build for value in (
    "com.google.android.libraries.ads.mobile.sdk:ads-mobile-sdk:1.6.0",
    "com.google.android.ump:user-messaging-platform:4.0.0",
    "com.android.billingclient:billing-ktx:9.1.0",
    "com.google.android.play:integrity:1.6.0", "PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER",
    "GMA_ADS_ENABLED", "BILLING_VERIFIER_URL",
)):
    raise SystemExit("Expected fail-closed monetization dependencies/config missing")

network_pattern = r'\b(?:java\.net\.(?:URL|HttpURLConnection|Socket)|javax\.net\.ssl\.HttpsURLConnection)\b'
for path in (app / "src/main/java").rglob("*.kt"):
    text = path.read_text(encoding="utf-8")
    if any(marker in text for marker in ("OPENAI_API_KEY", ".readKey(", ".storeKey(", ".saveApiKey(")):
        raise SystemExit(f"Personal or operator credential access forbidden in app: {path.relative_to(root)}")
    if (path not in (personal_store, personal_transport) and "personalCredential" in text
            or path not in (personal_store, caption_client) and "savePersonalCredential" in text):
        raise SystemExit(f"Personal key escaped the credential boundary: {path.relative_to(root)}")
    if "com.google.mlkit" in text and path != caption_transport.parent.parent / "comic/ComicOcr.kt":
        raise SystemExit("Only the comic OCR component may import ML Kit")
    if path == caption_transport:
        urls = re.findall(r"\.url\s*\(([^)]*)\)", text)
        if (set(urls) != caption_endpoints or len(urls) != len(caption_endpoints)
                or re.search(r'\b(?:https?|wss?)://|api\.openai\.com', text, flags=re.IGNORECASE)):
            raise SystemExit("Caption relay must use only the pinned paths on the configured origin")
        if (any(x in text for x in ("Bitmap", "ImageReader", "MediaProjection", "android.media.Image"))
                or "proof(comicHash(body))" not in text or "comicRequest(source, texts, installation)" not in text):
            raise SystemExit("Comic relay must carry only integrity-bound OCR text")
        for policy in ("followRedirects(false)", "followSslRedirects(false)", "retryOnConnectionFailure(false)",
                       "ConnectionSpec.MODERN_TLS", "require(isRelayOrigin(origin))",
                       '"X-Play-Integrity"', '"X-Installation-Id"', '"Bearer $ticket"'):
            if policy not in text:
                raise SystemExit(f"Caption relay must enforce {policy}")
    elif path == personal_transport:
        urls = re.findall(r"\.url\s*\(([^)]*)\)", text)
        if (set(urls) != personal_endpoints or len(urls) != 3
                or len(re.findall(r'(?:https?|wss?)://|api\.openai\.com', text, flags=re.IGNORECASE)) != 6
                or any(x in text for x in ("Bitmap", "ImageReader", "MediaProjection", "android.media.Image",
                                           "CAPTION_RELAY_ORIGIN", "X-Play-Integrity", "X-Installation-Id",
                                           "OkHttpClient", "Log.", "println(", "addInterceptor("))):
            raise SystemExit("Personal transport must use only the fixed OpenAI endpoints and the shared TLS client")
        for policy in (': CaptionTransport()', 'header("Authorization", "Bearer $credential")',
                       'validateComicInput(source, texts)', 'put("store", false)', 'validPersonalCredential(credential)'):
            if policy not in text:
                raise SystemExit(f"Personal transport must enforce {policy}")
    else:
        if re.search(r'\bokhttp3\.', text):
            raise SystemExit(f"Forbidden behavior in {path.relative_to(root)}: OpenAI caption transport must stay isolated")
        if re.search(r'\bapi\.openai\.com\b', text, flags=re.IGNORECASE):
            raise SystemExit(f"OpenAI address outside caption transport: {path.relative_to(root)}")
    if path == transport:
        if not re.search(r'requestMethod\s*=\s*"GET"', text) or not re.search(r'doOutput\s*=\s*false', text):
            raise SystemExit("Model transport must use GET without a request body")
        if re.search(r'\b(?:getOutputStream|outputStream|Socket)\b|doOutput\s*=\s*true|requestMethod\s*=\s*"(?:POST|PUT|PATCH|DELETE)"', text):
            raise SystemExit("Model transport cannot upload a request body")
    elif path == purchase_transport:
        if "HttpsURLConnection" not in text or "BuildConfig.BILLING_VERIFIER_URL" not in text:
            raise SystemExit("Billing verification must use configured HTTPS endpoint")
        if any(s in text for s in ("transcriptLines", "originalText", "translatedText", "RECORD_AUDIO")):
            raise SystemExit("Billing client cannot access speech or translated content")
    elif re.search(network_pattern, text):
        raise SystemExit(f"Forbidden behavior in {path.relative_to(root)}: direct network access")
    if path.is_relative_to(monetization_root):
        if any(s in text for s in ("MediaProjection", "transcriptLines", "translatedText", "originalText", "AudioRecord")):
            raise SystemExit(f"Monetization cannot access captions or audio: {path}")
    elif any(s in text for s in ("com.google.android.libraries.ads.mobile.sdk.",
                                  "com.android.billingclient.api.", "com.google.android.ump.",
                                  "com.google.android.play.core.integrity.",
                                  "MobileAds.initialize(")):
        raise SystemExit(f"Monetization SDK must stay in isolated package: {path}")
    if "Intent.ACTION_VIEW" in text:
        policy_intent = r'Intent\(Intent\.ACTION_VIEW,\s*Uri\.parse\("https://hebi10\.github\.io/LiveTranscribe-Android/privacy-policy\.html"\)\)'
        store_intent = (
            r'Intent\(Intent\.ACTION_VIEW,\s*Uri\.parse\("market://details\?id=com\.hebi\.livetranslate"\)\)'
            r'\s*\.setPackage\("com\.android\.vending"\)'
        )
        fixed_privacy_page = path.name == "MainScreen.kt" and re.search(policy_intent, text)
        fixed_play_listing = path == app / "src/main/java/com/charles/livecaptionn/update/PlayUpdates.kt" and re.search(store_intent, text)
        if text.count("Intent.ACTION_VIEW") != 1 or not (fixed_privacy_page or fixed_play_listing):
            raise SystemExit("External browser access is limited to the fixed public privacy policy")
    for pattern in bad_patterns:
        if re.search(pattern, text):
            raise SystemExit(f"Forbidden behavior in {path.relative_to(root)}: {pattern}")
assert (root / "scripts/prepare_language_id.py").exists(), "Language ID model installer missing"
assert (root / "app/src/main/java/com/charles/livecaptionn/speech/OfflineSpokenLanguageIdentifier.kt").exists()
assert (root / "app/src/main/java/com/charles/livecaptionn/translation/TranslationModelSetup.kt").exists()
assert (root / "app/src/main/java/com/charles/livecaptionn/speech/LanguageRecommendationTracker.kt").exists()
print("OK: model GET, billing, scoped relay and personal OpenAI transports, backup exclusions checked")
print("Static source audit only: SDK internals/telemetry, merged manifest and device traffic unverified")

