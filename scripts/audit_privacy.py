#!/usr/bin/env python3
"""Source-level regression audit; does not inspect SDK internals or device traffic."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET
root = Path(__file__).resolve().parents[1]
app = root / "app"
manifest = (app / "src/main/AndroidManifest.xml").read_text(encoding="utf-8")
build = (app / "build.gradle.kts").read_text(encoding="utf-8")
allowed_declarations = (
    'implementation("com.squareup.okhttp3:okhttp:5.4.0")',
    'implementation(platform("com.google.firebase:firebase-bom:34.4.0"))',
    'implementation("com.google.firebase:firebase-auth")',
    'implementation("androidx.credentials:credentials-play-services-auth:1.3.0")',
    'implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")',
)
remaining = [line.strip() for line in build.splitlines() if not line.lstrip().startswith("//")]
for declaration in allowed_declarations:
    if remaining.count(declaration) != 1:
        raise SystemExit("Missing or duplicate approved network dependency")
    remaining.remove(declaration)
unapproved = re.sub(r"LIVE_FIREBASE_(?:APP_ID|PROJECT_ID|API_KEY)", "", "\n".join(remaining)).lower()
for item in ("firebase", "play-services-ads", "retrofit", "okhttp", "work-runtime",
             "google-services", "mlkit", "play-services", "sherpa-onnx", "llama.cpp"):
    if item in unapproved:
        raise SystemExit(f"Forbidden runtime dependency: {item}")
if '"LIVE_SERVICE_URL" to Regex("""https://' not in build:
    raise SystemExit("Live service must use a build-time HTTPS origin")
android = "{http://schemas.android.com/apk/res/android}"
tools = "{http://schemas.android.com/tools}"
manifest_xml = ET.fromstring(manifest)
# Network access is limited to the configured relay, account and billing clients.
for permission in ("INTERNET", "ACCESS_NETWORK_STATE"):
    nodes = [node for node in manifest_xml if node.tag.startswith("uses-permission")
             and node.get(android + "name") == f"android.permission.{permission}"]
    if (len(nodes) != 1 or nodes[0].tag != "uses-permission"
            or nodes[0].get(tools + "node") == "remove"
            or nodes[0].get(android + "maxSdkVersion") is not None):
        raise SystemExit(f"Online captions require one unrestricted {permission} declaration")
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
    r'\bIntent\.ACTION_SEND\b',
    r'\bBuildConfig\.UPDATE_REPO_OWNER\b',
    r'\bHttpLoggingInterceptor\b',
)
source = app / "src/main/java/com/charles/livecaptionn"
caption_transport = source / "cloud/OpenAiCaptionTransport.kt"
caption_session = source / "cloud/OpenAiCaptionSession.kt"
account_root = source / "account"
auth_client = account_root / "AccountController.kt"
wallet_transport = account_root / "WalletApi.kt"
monetization_root = source / "monetization"
purchase_transport = monetization_root / "PurchaseVerifier.kt"
if not all(value in build for value in (
    "com.google.android.libraries.ads.mobile.sdk:ads-mobile-sdk:1.6.0",
    "com.google.android.ump:user-messaging-platform:4.0.0",
    "com.android.billingclient:billing-ktx:9.1.0",
    "com.google.android.play:integrity:1.6.0", "PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER",
    "GMA_ADS_ENABLED", "BILLING_VERIFIER_URL",
)):
    raise SystemExit("Expected fail-closed monetization dependencies/config missing")

for required in (caption_transport, caption_session, auth_client, wallet_transport, purchase_transport):
    if not required.is_file():
        raise SystemExit(f"Missing approved transport: {required.relative_to(root)}")

network_pattern = r'\b(?:java\.net\.(?:URL|HttpURLConnection|Socket)|javax\.net\.ssl\.HttpsURLConnection)\b'
for path in (app / "src/main/java").rglob("*.kt"):
    text = path.read_text(encoding="utf-8")
    if re.search(r'\bapi\.openai\.com\b', text, flags=re.IGNORECASE):
        raise SystemExit(f"Direct OpenAI address in {path.relative_to(root)}")
    if path == caption_transport:
        if (not all(s in text for s in (
                'BuildConfig.LIVE_SERVICE_URL', 'origin.startsWith("https://")',
                '.url("wss://" + origin.removePrefix("https://") + "/v1/live")',
                '.header("Authorization", "Bearer $ticket")', 'ConnectionSpec.MODERN_TLS',
                'followRedirects(false)', 'followSslRedirects(false)', 'retryOnConnectionFailure(false)'))
                or text.count(".url(") != 1 or text.count(".newWebSocket(") != 1
                or re.search(r'\b(?:https?|wss?)://[^"\s]', text)):
            raise SystemExit("Caption transport must use only the fixed authenticated relay")
    elif path == caption_session:
        allowed = {"Response", "WebSocket", "WebSocketListener"}
        if (not set(re.findall(r'\bokhttp3\.([\w.*]+)', text)) <= allowed
                or "OkHttpClient" in text or "newWebSocket(" in text or "://" in text):
            raise SystemExit("Caption session may only listen to the relay transport")
    elif re.search(r'\bokhttp3\.', text):
        raise SystemExit(f"Forbidden behavior in {path.relative_to(root)}: relay must stay isolated")

    if path == auth_client:
        allowed = {"FirebaseOptions", "FirebaseApp", "auth.FirebaseAuth", "auth.GoogleAuthProvider"}
        if not set(re.findall(r'\bcom\.google\.firebase\.([\w.*]+)', text)) <= allowed:
            raise SystemExit("Only Firebase Authentication is permitted")
    elif re.search(r'\b(?:com\.google\.firebase|FirebaseApp|FirebaseAuth)\b', text):
        raise SystemExit("Firebase must stay in the isolated account controller")

    if path == wallet_transport:
        if (not all(s in text for s in (
                'URL(BuildConfig.LIVE_SERVICE_URL + path)', 'HttpsURLConnection',
                'connection.instanceFollowRedirects = false', 'proof.walletToken(path, body)',
                'X-LiveTranscribe-Integrity', 'Bearer $token', '!BuildConfig.DEBUG'))
                or text.count("openConnection(") != 1 or "://" in text
                or set(re.findall(r'"/v1/([^"]+)"', text)) != {
                    "wallet", "prepare", "credit", "ticket", "delete-account"}):
            raise SystemExit("Wallet requests must use the approved authenticated HTTPS routes")
    elif path == purchase_transport:
        if "HttpsURLConnection" not in text or "BuildConfig.BILLING_VERIFIER_URL" not in text:
            raise SystemExit("Billing verification must use configured HTTPS endpoint")
    elif re.search(network_pattern, text):
        raise SystemExit(f"Forbidden behavior in {path.relative_to(root)}: direct network access")

    if path.is_relative_to(monetization_root) or path.is_relative_to(account_root):
        if any(s in text for s in ("MediaProjection", "transcriptLines", "translatedText", "originalText",
                                     "AudioRecord", "RECORD_AUDIO", "TranscriptHistoryStore", "offerPcm(")):
            raise SystemExit(f"Account and monetization clients cannot access captions or audio: {path}")
    if path.parent in (monetization_root, account_root, source / "cloud"):
        if re.search(r'\b(?:Log\.\w+|print|println|printStackTrace)\s*\(', text):
            raise SystemExit(f"Sensitive data logging is forbidden: {path}")
    if not path.is_relative_to(monetization_root) and any(s in text for s in ("com.google.android.libraries.ads.mobile.sdk.",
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
for obsolete in ("models/ModelDownloadTransport.kt", "speech/OfflineSpokenLanguageIdentifier.kt",
                 "translation/TranslationModelSetup.kt"):
    if (source / obsolete).exists():
        raise SystemExit(f"Local AI processing is not permitted: {obsolete}")
print("OK: isolated authenticated relay, Firebase Auth, wallet and billing; backup exclusions checked")
print("Static source audit only: SDK internals/telemetry, merged manifest and device traffic unverified")

