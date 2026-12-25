import java.net.URI
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.androidx.baselineprofile)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val configuredBaseUrl: String? = if (project.hasProperty("HEALTHOS_BASE_URL")) {
    project.property("HEALTHOS_BASE_URL")?.toString()?.trim()?.takeIf { it.isNotEmpty() }
} else {
    localProps.getProperty("HEALTHOS_BASE_URL")?.trim()?.takeIf { it.isNotEmpty() }
        ?: System.getenv("HEALTHOS_BASE_URL")?.trim()?.takeIf { it.isNotEmpty() }
}
val healthOsBaseUrl: String = (configuredBaseUrl ?: "http://10.0.2.2:8000/")
    .let { if (it.endsWith("/")) it else "$it/" }

// Web client id from Google Cloud Console; public, not a secret. Empty hides the Google sign-in button.
val googleWebClientId: String = listOf(
    project.findProperty("GOOGLE_WEB_CLIENT_ID")?.toString(),
    localProps.getProperty("GOOGLE_WEB_CLIENT_ID"),
    System.getenv("GOOGLE_WEB_CLIENT_ID"),
).firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

// Release signing comes from local.properties or, on CI, environment variables of the same names. The keystore and its
// passwords never live in the repository; without all four values the release build stays unsigned. A key left blank in
// local.properties (as copied from the example file) counts as missing, so the environment variable still applies.
fun signingValue(name: String): String? =
    localProps.getProperty(name)?.takeIf { it.isNotBlank() } ?: System.getenv(name)
val releaseStoreFile = signingValue("RELEASE_STORE_FILE")
val releaseStorePassword = signingValue("RELEASE_STORE_PASSWORD")
val releaseKeyAlias = signingValue("RELEASE_KEY_ALIAS")
val releaseKeyPassword = signingValue("RELEASE_KEY_PASSWORD")
val hasReleaseSigning = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
    .all { !it.isNullOrBlank() }

android {
    namespace = "vn.uit.healthos"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "vn.uit.healthos"
        minSdk = 29
        targetSdk = 36
        versionCode = 3
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "HEALTHOS_BASE_URL", "\"$healthOsBaseUrl\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
        manifestPlaceholders["usesCleartextTraffic"] = "false"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            manifestPlaceholders["usesCleartextTraffic"] = "true"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
        }
        // Release-like build for measuring real performance on a device: not debuggable (Compose runs without debug
        // checks and ART optimises the code), signed with the debug key so it installs over a debug build, and
        // cleartext allowed so it can reach a local backend.
        create("benchmark") {
            initWith(getByName("release"))
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isDebuggable = false
            manifestPlaceholders["usesCleartextTraffic"] = "true"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

baselineProfile {
    // Generated rules land in src/main/generated/baselineProfiles and ship with every release-like variant.
    mergeIntoMain = true
    // Generation needs a device, so it only runs when asked for (generateBaselineProfile), never on a normal build.
    automaticGenerationDuringBuild = false
}

// The baseline profile plugin derives nonMinifiedRelease (profile generation) and benchmarkRelease (Macrobenchmark)
// from release, which has no signing config. They have to install on a device and reach the local backend like the
// "benchmark" build type, so they get the debug key and cleartext traffic.
androidComponents {
    onVariants(selector().all()) { variant ->
        val buildType = variant.buildType.orEmpty()
        if (buildType.startsWith("nonMinified") || buildType.startsWith("benchmark")) {
            variant.signingConfig.setConfig(android.signingConfigs.getByName("debug"))
            variant.manifestPlaceholders.put("usesCleartextTraffic", "true")
        }
        // Release already includes src/release/java by default; attach it to other non-debug variants
        // (benchmark, nonMinifiedRelease, benchmarkRelease) so DevGraphStub compiles without duplicates.
        if (buildType != "debug" && buildType != "release") {
            variant.sources.java?.addStaticSourceDirectory("src/release/java")
        }
    }
}

val verifyReleaseBaseUrl = tasks.register("verifyReleaseBaseUrl") {
    group = "verification"
    description = "Checks that HEALTHOS_BASE_URL is configured with https:// for release builds."
    val rawUrl = configuredBaseUrl
    doLast {
        val url = rawUrl?.trim()
        val parsed = url?.let { runCatching { URI(it) }.getOrNull() }
        val validHttps = !url.isNullOrEmpty() &&
            parsed != null &&
            parsed.scheme.equals("https", ignoreCase = true) &&
            !parsed.host.isNullOrBlank()
        if (!validHttps) {
            throw GradleException(
                "Release builds require HEALTHOS_BASE_URL to be set to a valid https:// URL " +
                    "(in local.properties, as an environment variable, or via -PHEALTHOS_BASE_URL).",
            )
        }
    }
}

tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(verifyReleaseBaseUrl)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.health.connect)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.tink.android)

    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.vico.compose.m3)
    implementation(libs.kyant.backdrop)
    implementation(libs.kyant.shapes)
    implementation(libs.play.services.location)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.turbine)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
