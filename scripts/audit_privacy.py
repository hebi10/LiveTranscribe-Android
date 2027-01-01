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
# Only the pinned authentication client stack is allowed. Reject extra versions
# and every unrelated SDK (including analytics, crash reports and client databases).
for dependency in (
    'implementation(platform("com.google.firebase:firebase-bom:34.19.0"))',
    'implementation("com.google.firebase:firebase-auth")',
    'implementation("androidx.credentials:credentials:1.5.0")',
    'implementation("androidx.credentials:credentials-play-services-auth:1.5.0")',
    'implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")',
    'implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")',
    'apply(plugin = "com.google.gms.google-services")',
):
    if build.count(dependency) != 1:
        raise SystemExit("Expected one reviewed authentication dependency per component")
    build_without_caption_websocket = re.sub(r"(?m)^[ \t]*" + re.escape(dependency) + r"[ \t]*$", "",
                                            build_without_caption_websocket, count=1)
blocked_dependencies = (
    "androidx.credentials", "libraries.identity.googleid",
    "firebase", "play-services-ads", "retrofit", "okhttp",
    "work-runtime", "google-services", "mlkit", "play-services", "sherpa-onnx", "llama.cpp"
)
for item in blocked_dependencies:
    if item in build_without_caption_websocket.lower():
        raise SystemExit(f"Forbidden runtime dependency: {item}")
android = "{http://schemas.android.com/apk/res/android}"
tools = "{http://schemas.android.com/tools}"
manifest_xml = ET.fromstring(manifest)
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
    r'\bFirebaseApp\b',
    r'\bIntent\.ACTION_SEND\b',
    r'\bBuildConfig\.UPDATE_REPO_OWNER\b',
    r'\bHttpLoggingInterceptor\b',
)
caption_transport = app / "src/main/java/com/charles/livecaptionn/cloud/OpenAiCaptionTransport.kt"
caption_endpoints = {'"$origin/v1/free/ticket"', '"$origin/v1/free/stream"', '"$origin/v1/free/comic"'}
if "OPENAI_API_KEY" in build or "CAPTION_RELAY_ORIGIN" not in build:
    raise SystemExit("Caption relay requires a public origin and no operator credential in the app build")
monetization_package = Path("com/charles/livecaptionn/monetization")
monetization_root = app / "src/main/java" / monetization_package
purchase_transport = monetization_root / "PurchaseVerifier.kt"
if not all(value in build for value in (
    "com.google.android.libraries.ads.mobile.sdk:ads-mobile-sdk:1.6.0",
    "com.google.android.ump:user-messaging-platform:4.0.0",
    "com.android.billingclient:billing-ktx:9.1.0",
    "com.google.android.play:integrity:1.6.0", "PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER",
    "GMA_ADS_ENABLED", "BILLING_VERIFIER_URL",
)):
    raise SystemExit("Expected fail-closed monetization dependencies/config missing")

ad_sdk = ("com.google.android.libraries.ads.mobile.sdk.", "com.google.android.ump.",
          "com.google.android.gms.ads.", "MobileAds.initialize(")
ad_id_paths = re.compile(
    r"AdvertisingIdClient|getAdvertisingIdInfo|IAdvertisingIdService|AD_ID_SERVICE|"
    r"ads[./]identifier|adservices[./]adid|androidx[./]ads[./]identifier|"
    r"com\.google\.android\.gms\.permission\.AD_ID|ACCESS_ADSERVICES_AD_ID", re.I)
if "com.google.android.gms.ads.APPLICATION_ID" in manifest:
    raise SystemExit("AdMob metadata belongs only in withAds")
no_ads_manifest = ET.parse(app / "src/noAds/AndroidManifest.xml").getroot()
for permission in ("com.google.android.gms.permission.AD_ID", "android.permission.ACCESS_ADSERVICES_AD_ID"):
    nodes = [node for node in no_ads_manifest.findall("uses-permission")
             if node.get(android + "name") == permission]
    if len(nodes) != 1 or nodes[0].get(tools + "node") != "remove":
        raise SystemExit(f"noAds must remove {permission}")

network_pattern = r'\b(?:java\.net\.(?:URL|HttpURLConnection|Socket)|javax\.net\.ssl\.HttpsURLConnection)\b'
for path in (app / "src").rglob("*"):
    source, *parts = path.relative_to(app / "src").parts
    if source in ("test", "androidTest") or path.suffix not in (".kt", ".java"):
        continue
    text = path.read_text(encoding="utf-8")
    in_monetization = len(parts) > 1 and Path(*parts[1:]).is_relative_to(monetization_package)
    if ad_id_paths.search(text) or (source != "withAds" and any(s in text for s in ad_sdk)):
        raise SystemExit(f"Unexpected advertising ID access or SDK outside withAds: {path.relative_to(root)}")
    if any(marker in text for marker in ("OPENAI_API_KEY", ".readKey(", ".storeKey(", ".saveApiKey(",
                                          "personalCredential", "savePersonalCredential", "PersonalOpenAiTransport",
                                          "OpenAiApiKeyStore")):
        raise SystemExit(f"Personal or operator credential access forbidden in app: {path.relative_to(root)}")
    if any(marker in text for marker in ("OfflineModelStore", "OfflineModelPack", "LocalQwenSttClient",
                                          "ModelDownloadTransport", "OfflineSpeechPipeline", "NativeTranslationBridge",
                                          "huggingface.co", "sherpa.onnx")):
        raise SystemExit(f"Local translation engine or model download forbidden: {path.relative_to(root)}")
    if not in_monetization and any(marker in text for marker in (
            "BillingIntegrityProof", "PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER", "X-Play-Integrity", "relayTokenFor")):
        raise SystemExit("Caption relay must not require billing or Play verification")
    if "com.google.mlkit" in text and path != caption_transport.parent.parent / "comic/ComicOcr.kt":
        raise SystemExit("Only the comic OCR component may import ML Kit")
    if path == caption_transport:
        urls = re.findall(r"\.url\s*\(([^)]*)\)", text)
        if (set(urls) != caption_endpoints or len(urls) != 3
                or re.search(r'\b(?:https?|wss?)://|api\.openai\.com', text, flags=re.IGNORECASE)):
            raise SystemExit("Caption relay must use only the three pinned paths on the configured origin")
        if (any(x in text for x in ("Bitmap", "ImageReader", "MediaProjection", "android.media.Image"))
                or "comicRequest(source, texts, installation)" not in text):
            raise SystemExit("Comic relay must carry only OCR text and session metadata")
        for policy in ("followRedirects(false)", "followSslRedirects(false)", "retryOnConnectionFailure(false)",
                       "ConnectionSpec.MODERN_TLS", "require(isRelayOrigin(origin))",
                       'ticketPayload(task, language, installation)', '"X-Installation-Id"', '"Bearer $ticket"'):
            if policy not in text:
                raise SystemExit(f"Caption relay must enforce {policy}")
    else:
        if re.search(r'\bokhttp3\.', text):
            raise SystemExit(f"Forbidden behavior in {path.relative_to(root)}: OpenAI caption transport must stay isolated")
        if re.search(r'\bapi\.openai\.com\b', text, flags=re.IGNORECASE):
            raise SystemExit(f"OpenAI address outside caption transport: {path.relative_to(root)}")
    if path == monetization_root / "WalletApi.kt":
        if (not all(value in text for value in (
                "BuildConfig.CAPTION_RELAY_ORIGIN", "!isRelayOrigin(origin)", "HttpsURLConnection",
                "instanceFollowRedirects = false", 'requestMethod = "POST"', '"Bearer $bearer"'))
                or re.findall(r'\bURL\((.*?)\)', text) != ['"$origin/v1/account/${request.op}"']
                or re.search(r'(?i)https?://|Log\.|printStackTrace', text)):
            raise SystemExit("Account requests must use the configured HTTPS relay without redirects or logging")
    elif path == purchase_transport:
        if "HttpsURLConnection" not in text or "BuildConfig.BILLING_VERIFIER_URL" not in text:
            raise SystemExit("Billing verification must use configured HTTPS endpoint")
        if any(s in text for s in ("transcriptLines", "originalText", "translatedText", "RECORD_AUDIO")):
            raise SystemExit("Billing client cannot access speech or translated content")
    elif re.search(network_pattern, text):
        raise SystemExit(f"Forbidden behavior in {path.relative_to(root)}: direct network access")
    if any(s in text for s in ("com.google.firebase.", "androidx.credentials.", "libraries.identity.googleid.")):
        if not in_monetization or any(
            line.startswith("import com.google.firebase.") and not line.startswith("import com.google.firebase.auth.")
            for line in text.splitlines()
        ):
            raise SystemExit("Account SDKs are restricted to authentication in the isolated account package")
    if in_monetization:
        if any(s in text for s in ("MediaProjection", "transcriptLines", "translatedText", "originalText", "AudioRecord")):
            raise SystemExit(f"Monetization cannot access captions or audio: {path}")
    elif any(s in text for s in (*ad_sdk, "com.android.billingclient.api.",
                                  "com.google.android.play.core.integrity.")):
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
print("OK: relay-only translation, billing isolation, no model downloads, backup exclusions checked")
print("Static source audit only: SDK internals/telemetry, merged manifest and device traffic unverified")

