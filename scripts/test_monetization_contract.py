"""Source-level assertions: advertising must never reach private caption/audio overlays."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/com/charles/livecaptionn"
M = APP / "monetization"


class MonetizationContractTests(unittest.TestCase):
    def read(self, name):
        return (ROOT / name).read_text(encoding="utf-8")

    def test_restricted_home_ads_and_no_recording_leak(self):
        policy = (M / "MonetizationPolicy.kt").read_text()
        self.assertIn("!recording && mainScreen", policy)
        self.assertIn("status == AdFreeStatus.INACTIVE", policy)
        home = (APP / "ui/MainScreen.kt").read_text()
        self.assertIn("HomeAdBanner(visible = true)", home)
        self.assertIn("AdPlacementPolicy.canShowHomeBanner(", home)
        self.assertIn("comic.active || imageState.running || !ui.canShowHomeOffer(startPending) || showPreparation",
                      " ".join(home.split()))
        state = (APP / "ui/MainUiState.kt").read_text()
        self.assertIn("!startPending && !runtime.running && !runtime.stopping", " ".join(state.split()))
        for f in list((APP / "overlay").glob("*.kt")) + list((APP / "speech").glob("*.kt")):
            self.assertNotIn("com.google.android.libraries.ads.mobile.sdk.", f.read_text())
            self.assertNotIn("com.android.billingclient.api.", f.read_text())

    def test_purchase_validation_blocks_unverified_entitlement(self):
        purchase = (M / "SubscriptionController.kt").read_text()
        self.assertIn("verifier.verify(purchase.purchaseToken)", purchase)
        self.assertIn("confirmed != null -> AdFreeStatus.ACTIVE", purchase)
        self.assertIn("acknowledgePurchase(params)", purchase)
        self.assertIn("acknowledgeVerifiedPurchase(params)", purchase)
        self.assertIn("retryable && attempt < 5", purchase)
        self.assertIn("!verifier.configured", purchase)
        self.assertIn("offerId == null", purchase)

    def test_stale_billing_callbacks_cannot_override_newer_checks(self):
        purchase = (M / "SubscriptionController.kt").read_text()
        self.assertIn("val requestRevision = ++refreshRevision", purchase)
        self.assertIn(
            "if (closed || requestRevision != refreshRevision) return@queryPurchasesAsync",
            purchase,
        )
        self.assertIn("val current = ++refreshRevision", purchase)
        self.assertIn("if (closed || current != refreshRevision) return@launch", purchase)
        self.assertIn("message = \"활성 광고 제거 구독이 없습니다.\"", purchase)

    def test_real_ads_require_real_ids_and_privacy_consent(self):
        gradle = self.read("app/build.gradle.kts")
        self.assertIn("liveGmaReady = Regex", gradle)
        self.assertIn("providedGmaAppId != testGmaAppId", gradle)
        self.assertIn("testAdsEnabled = providers.gradleProperty", gradle)
        self.assertIn("enableTestAds", gradle)
        consent = self.read("app/src/withAds/java/com/charles/livecaptionn/monetization/AdsConsentController.kt")
        self.assertIn("requestConsentInfoUpdate(", consent)
        self.assertIn("loadAndShowConsentFormIfRequired", consent)
        self.assertIn("canRequestAds()", consent)

    def test_no_ads_settings_keep_restore_available_and_both_checkout_paths_out_of_the_notice(self):
        home = (APP / "ui/MainScreen.kt").read_text()
        self.assertIn("AdPlacementPolicy.subscriptionTitle(BuildConfig.GMA_ADS_ENABLED)", home)
        tab = home.split("HomePage.SUBSCRIPTION -> {", 1)[1].split("HomePage.SETTINGS -> {", 1)[0]
        notice, offers = tab.split("if (!BuildConfig.GMA_ADS_ENABLED) {", 1)[1].split("} else if", 1)
        self.assertIn("기존 구독은 자동으로 취소되지 않습니다.", notice)
        for callback in ("onMonthlySubscription", "onYearlySubscription"):
            self.assertNotIn(callback, notice)
            self.assertIn(callback, offers)
        self.assertIn("onClick = onRestoreSubscription", tab)
        self.assertIn("구독 관리와 취소", tab)

    def test_packaging_ads_is_a_separate_opt_in(self):
        gradle = self.read("app/build.gradle.kts")
        self.assertIn('includeAdsSdk = providers.gradleProperty("includeAdsSdk").orNull == "true"', gradle)
        self.assertIn('if (includeAdsSdk) "withAds" else "noAds"', gradle)
        self.assertIn('java.srcDir("src/$adSourceSet/java")', gradle)
        self.assertIn('manifest.srcFile("src/$adSourceSet/AndroidManifest.xml")', gradle)
        deps = gradle.split("dependencies {", 1)[1]
        opt_in = deps.split("if (includeAdsSdk) {", 1)[1].split("}", 1)[0]
        for module in (":ads-mobile-sdk:", ":user-messaging-platform:"):
            self.assertEqual(1, deps.count(module))
            self.assertIn(module, opt_in)
        purchase = (M / "SubscriptionController.kt").read_text()
        self.assertIn("if (BuildConfig.GMA_ADS_ENABLED) loadPlans()", purchase)
        self.assertIn("if (!BuildConfig.GMA_ADS_ENABLED || closed", purchase)
        self.assertIn("billing.queryPurchasesAsync(", purchase)

    def test_service_does_not_log_purchase_token_or_user_captions(self):
        service = self.read("server/billing_verify.py")
        self.assertIn("metadata.google.internal", service)
        self.assertIn("subscriptionsv2/tokens/", service)
        self.assertIn("do_POST(self)", service)
        self.assertNotIn("print(token)", service)
        self.assertNotIn("self.log_request(", service)
        self.assertNotIn("originalText", service)
        self.assertNotIn("translatedText", service)

    def test_plan_callbacks_are_revision_checked_and_separate_from_entitlement(self):
        purchase = (M / "SubscriptionController.kt").read_text()
        self.assertIn("val revision = ++plansRevision", purchase)
        self.assertIn("revision != plansRevision || !billing.isReady", purchase)
        self.assertIn("planMessage = if (!verifier.configured)", purchase)
        self.assertIn("mutable.value.status != AdFreeStatus.INACTIVE", purchase)
        home = (APP / "ui/MainScreen.kt").read_text()
        self.assertIn("onClick = onRestoreSubscription", home)
        self.assertIn("subscription.planMessage", home)

    def test_verifier_requires_gateway_proof_and_bounds_response(self):
        service = self.read("server/billing_verify.py")
        self.assertIn('gateway_status(os.getenv("BILLING_GATEWAY_AUTH_TOKEN", "")', service)
        self.assertIn("in_flight.acquire(blocking=False)", service)
        self.assertIn('self.respond(200, {"productId": PRODUCT, "ready": True})', service)
        self.assertIn("val ready = verifier.ready()", (M / "SubscriptionController.kt").read_text())
        self.assertIn("self.request.settimeout(5)", service)
        client = (M / "PurchaseVerifier.kt").read_text()
        self.assertIn("readBoundedVerifierResponse(it)", client)
        self.assertIn('data.opt("active") as? Boolean', client)
        self.assertNotIn("BILLING_GATEWAY_AUTH_TOKEN", client)
        self.assertNotIn("reader.readText()", client)

    def test_integrity_checkout_is_fail_closed_and_isolated(self):
        client = (M / "PurchaseVerifier.kt").read_text()
        self.assertIn("!BuildConfig.DEBUG", client)
        self.assertIn("BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER > 0L", client)
        self.assertIn('integrity.tokenFor("GET", byteArrayOf()) ?: return@withContext false', client)
        self.assertIn('integrity.tokenFor("POST", body) ?: return@withContext null', client)
        self.assertIn('connection.instanceFollowRedirects = false', client)
        integrity = (M / "BillingIntegrityProof.kt").read_text()
        self.assertIn("setRequestHash(hash)", integrity)
        self.assertNotIn("BILLING_GATEWAY_AUTH_TOKEN", integrity)
        self.assertIn("PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER", self.read(".github/workflows/play-internal.yml"))
        self.assertIn("Play Integrity", self.read("docs/privacy-policy.html"))

    def test_privacy_policy_is_not_silently_auto_published(self):
        workflow = self.read(".github/workflows/privacy-pages.yml")
        self.assertIn("  workflow_dispatch:", workflow)
        self.assertNotIn("  push:", workflow.split("\npermissions:", 1)[0])
        privacy = self.read("docs/privacy-policy.html")
        self.assertIn("Google Mobile Ads SDK", privacy)
        self.assertIn("구매 토큰", privacy)


if __name__ == "__main__":
    unittest.main()
