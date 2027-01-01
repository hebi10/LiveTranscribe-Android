plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Only an explicit command-line request may create a debug APK with the Play package name.
val baroLicenseTest = gradle.startParameter.projectProperties["baroLicenseTest"] == "true"

// Release credentials are supplied only to an explicitly requested, trusted build.
// Never fall back to the debug key or a newly generated key for an update APK.
val releaseSigningNames = listOf(
    "ANDROID_RELEASE_KEYSTORE_PATH", "ANDROID_RELEASE_STORE_PASSWORD",
    "ANDROID_RELEASE_KEY_ALIAS", "ANDROID_RELEASE_KEY_PASSWORD", "ANDROID_RELEASE_CERT_SHA256"
)
val releaseSigningEnvironment = releaseSigningNames.associateWith {
    if (baroLicenseTest) null else providers.environmentVariable(it).orNull
}
val hasReleaseSigning = releaseSigningEnvironment.values.all { !it.isNullOrBlank() }
val requestedVersionCode = providers.gradleProperty("versionCode")
    .orElse(providers.environmentVariable("ANDROID_VERSION_CODE")).orElse("53").get()
val releaseVersionCode = requestedVersionCode.toIntOrNull()
    ?.takeIf { it in 14..2100000000 }
    ?: throw GradleException("versionCode / ANDROID_VERSION_CODE must be an integer between 14 and 2100000000")
val playCaptureAbi = providers.gradleProperty("playCaptureAbi").orNull
if (playCaptureAbi != null && (playCaptureAbi != "x86_64" ||
        gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) })) {
    throw GradleException("playCaptureAbi=x86_64 is allowed only for debug screenshot capture")
}


// Packaging is opt-in, independent of any AdMob credentials in the environment.
val includeAdsSdk = providers.gradleProperty("includeAdsSdk").orNull == "true"
val adSourceSet = if (includeAdsSdk) "withAds" else "noAds"
val testGmaAppId = "ca-app-pub-3940256099942544~3347511713"
val testBannerUnitId = "ca-app-pub-3940256099942544/9214589741"
val providedGmaAppId = providers.gradleProperty("gmaAppId")
    .orElse(providers.environmentVariable("GMA_APP_ID")).orElse("").get().trim()
val providedGmaBanner = providers.gradleProperty("gmaBannerUnitId")
    .orElse(providers.environmentVariable("GMA_BANNER_UNIT_ID")).orElse("").get().trim()
val liveGmaReady = Regex("""ca-app-pub-\d{16}~\d{10}""").matches(providedGmaAppId) &&
    Regex("""ca-app-pub-\d{16}/\d{10}""").matches(providedGmaBanner) &&
    providedGmaAppId != testGmaAppId && providedGmaBanner != testBannerUnitId && includeAdsSdk
val testAdsEnabled = providers.gradleProperty("enableTestAds").orElse("false").get() == "true" && includeAdsSdk
val verifierEndpoint = providers.gradleProperty("billingVerifierUrl")
    .orElse(providers.environmentVariable("BILLING_VERIFIER_URL")).orElse("").get().trim()
val trustedVerifierEndpoint = Regex("""https://[A-Za-z0-9][A-Za-z0-9.-]*(?:/[A-Za-z0-9/_-]*)?""")
    .matches(verifierEndpoint) && !verifierEndpoint.contains("localhost", ignoreCase = true)
// Only the public relay origin belongs in the APK. Release jobs must supply it explicitly.
val captionRelayOrigin = providers.gradleProperty("captionRelayOrigin")
    .orElse(providers.environmentVariable("CAPTION_RELAY_ORIGIN")).orElse("").get().trim()
require(captionRelayOrigin.isEmpty() ||
    Regex("""https://(?:[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\.)+[a-zA-Z]{2,63}""").matches(captionRelayOrigin)) {
    "captionRelayOrigin must be an HTTPS origin with a DNS name, without a path or credentials"
}
// A regular build never initializes account credentials or sells time.
val timeMetering = providers.gradleProperty("timeMeteringEnabled").orNull == "true"
val timeSales = providers.gradleProperty("timeSalesEnabled").orNull == "true"
require(!timeSales || timeMetering) { "Time sales require metering" }
if (baroLicenseTest) {
    val options = gradle.startParameter.projectProperties
    require(gradle.startParameter.taskNames == listOf(":app:assembleBillingTest")) {
        "License testing only supports the standalone :app:assembleBillingTest APK task"
    }
    require(!providers.environmentVariable("CI").orNull.toBoolean() &&
        !providers.environmentVariable("GITHUB_ACTIONS").orNull.toBoolean()) {
        "The license test APK is for local testing only"
    }
    require(!includeAdsSdk && playCaptureAbi == null) { "License testing requires no ads and both supported ABIs" }
    require(timeMetering && options["timeMeteringEnabled"] == "true") { "License testing requires explicit metering" }
    require(!timeSales || options["timeSalesEnabled"] == "true") { "Time sales require an explicit opt-in" }
    val billingTestOrigin = Regex("""https://baro-wallet-qa-[a-z0-9][a-z0-9-]*(?:\.[a-z0-9][a-z0-9-]*)*\.run\.app""")
    require(options["captionRelayOrigin"] == captionRelayOrigin &&
        captionRelayOrigin.length <= 261 && billingTestOrigin.matches(captionRelayOrigin)) {
        "License testing requires an explicit HTTPS baro-wallet-qa Cloud Run origin"
    }
    val qaConfig = file("src/billingTest").resolve(com.google.gms.googleservices.GoogleServicesTask.JSON_FILE_NAME)
    require(qaConfig.isFile) { "The billingTest variant requires its own Google sign-in configuration" }
}
if (timeMetering) {
    require(captionRelayOrigin.isNotEmpty()) { "Metering requires an explicit account relay origin" }
    apply(plugin = "com.google.gms.google-services")
}
val subscriptionId = "remove_ads"
// Public project number, not a credential. Missing or invalid configuration disables checkout.
val integrityProjectNumber = providers.gradleProperty("playIntegrityCloudProjectNumber")
    .orElse(providers.environmentVariable("PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER")).orElse("0")
    .get().trim().toLongOrNull()?.takeIf { it > 0L } ?: 0L

// The operator relay is the only caption and comic translation route.
val relayConfigured = captionRelayOrigin.isNotEmpty() && captionRelayOrigin.length <= 261
if (providers.gradleProperty("requireCaptionRelay").orNull == "true") {
    require(relayConfigured) { "Online translation requires CAPTION_RELAY_ORIGIN" }
}

android {
    namespace = "com.charles.livecaptionn"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hebi.livetranslate"
        minSdk = 29
        targetSdk = 36
        versionCode = releaseVersionCode
        versionName = "1.3.1"
        // Retain the bundled ML Kit OCR library for phones and x86_64 emulators.
        ndk { abiFilters += playCaptureAbi?.let { setOf(it) } ?: setOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
        buildConfigField("boolean", "TIME_METERING_ENABLED", timeMetering.toString())
        buildConfigField("boolean", "TIME_SALES_ENABLED", timeSales.toString())
        buildConfigField("long", "PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER", "${integrityProjectNumber}L")
        buildConfigField("String", "CAPTION_RELAY_ORIGIN", "\"" + captionRelayOrigin + "\"")
        buildConfigField("String", "REMOVE_ADS_SUBSCRIPTION_ID", "\"" + subscriptionId + "\"")
        buildConfigField("String", "BILLING_VERIFIER_URL",
            "\"" + (if (trustedVerifierEndpoint) verifierEndpoint else "") + "\"")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("existingRelease") {
                storeFile = file(releaseSigningEnvironment.getValue("ANDROID_RELEASE_KEYSTORE_PATH")!!)
                storePassword = releaseSigningEnvironment.getValue("ANDROID_RELEASE_STORE_PASSWORD")
                keyAlias = releaseSigningEnvironment.getValue("ANDROID_RELEASE_KEY_ALIAS")
                keyPassword = releaseSigningEnvironment.getValue("ANDROID_RELEASE_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        debug {
            // Ordinary emulator installs do not inherit the protected Play release environment.
            val debugOrigin = captionRelayOrigin.ifBlank { "https://livetranscribe-relay-fotgxnegfq-du.a.run.app" }
            buildConfigField("String", "CAPTION_RELAY_ORIGIN", "\"" + debugOrigin + "\"")
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-test-only"
            buildConfigField("boolean", "GMA_ADS_ENABLED", testAdsEnabled.toString())
            if (includeAdsSdk) {
                manifestPlaceholders["gmaApplicationId"] = testGmaAppId
                buildConfigField("String", "GMA_APP_ID", "\"" + testGmaAppId + "\"")
                buildConfigField("String", "GMA_BANNER_UNIT_ID", "\"" + testBannerUnitId + "\"")
            }
        }
        if (baroLicenseTest) {
            create("billingTest") {
                initWith(getByName("debug"))
                check(isDebuggable && signingConfig?.name == "debug") { "License tests must use debug signing" }
                applicationIdSuffix = null
                versionNameSuffix = "-billing-test"
                matchingFallbacks += "debug"
                buildConfigField("boolean", "GMA_ADS_ENABLED", "false")
                buildConfigField("long", "PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER", "0L")
                buildConfigField("String", "BILLING_VERIFIER_URL", "\"\"")
            }
        }
        release {
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("existingRelease")
            buildConfigField("boolean", "GMA_ADS_ENABLED", liveGmaReady.toString())
            if (includeAdsSdk) {
                val appId = if (liveGmaReady) providedGmaAppId else testGmaAppId
                manifestPlaceholders["gmaApplicationId"] = appId
                buildConfigField("String", "GMA_APP_ID", "\"" + appId + "\"")
                buildConfigField("String", "GMA_BANNER_UNIT_ID",
                    "\"" + (if (liveGmaReady) providedGmaBanner else "") + "\"")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    sourceSets {
        if (timeMetering) getByName("main").res.srcDir("src/metered/res")
        getByName("main").java.srcDir("src/$adSourceSet/java")
        if (baroLicenseTest) {
            getByName("billingTest").manifest.srcFile("src/noAds/AndroidManifest.xml")
        }
        // Keep the existing debug/release task names and the common app manifest.
        listOf("debug", "release").forEach { type ->
            getByName(type).manifest.srcFile("src/$adSourceSet/AndroidManifest.xml")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs { useLegacyPackaging = false }
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
    androidResources {
        ignoreAssetsPatterns += listOf(
            "!.svn", "!.git", "!.ds_store", "!*.scc", ".*", "<dir>_*",
            "!CVS", "!thumbs.db", "!picasa.ini", "!*~",
            // Exclude stale generated files in checkouts that built older versions.
            "<dir>models", "<dir>language-id", "<dir>speech"
        )
    }
}

val verifyReleaseSigning by tasks.registering(Exec::class) {
    doFirst {
        if (playCaptureAbi != null) throw GradleException("Release builds cannot use playCaptureAbi")
        if (!relayConfigured) throw GradleException("Release builds require CAPTION_RELAY_ORIGIN")
        val missing = releaseSigningNames.filter { releaseSigningEnvironment[it].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            throw GradleException("Release signing requires the existing release signer: ${missing.joinToString()}")
        }
        commandLine(
            "python3", rootProject.file("scripts/release_signing.py").absolutePath,
            "verify-keystore", "--keystore", releaseSigningEnvironment.getValue("ANDROID_RELEASE_KEYSTORE_PATH")!!
        )
    }
}
tasks.configureEach {
    if (name == "preReleaseBuild") dependsOn(verifyReleaseSigning)
}

dependencies {
    implementation("com.google.android.play:app-update:2.1.0")
    val composeBom = platform("androidx.compose:compose-bom:2025.04.01")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.fragment:fragment:1.9.1")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:5.4.0")
    // Bundled recognizers for comic mode only. No OCR model download during capture.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    if (includeAdsSdk) {
        implementation("com.google.android.libraries.ads.mobile.sdk:ads-mobile-sdk:1.6.0")
        implementation("com.google.android.ump:user-messaging-platform:4.0.0")
    }
    implementation("com.android.billingclient:billing-ktx:9.1.0")
    implementation(platform("com.google.firebase:firebase-bom:34.19.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation("com.google.android.play:integrity:1.6.0")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

