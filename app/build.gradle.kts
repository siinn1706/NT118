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
// Debug and benchmark builds fall back to the emulator's view of the laptop; a release build must name its server.
val configuredBaseUrl: String? = localProps.getProperty("HEALTHOS_BASE_URL")?.trim()?.takeIf { it.isNotEmpty() }
val healthOsBaseUrl: String = (configuredBaseUrl ?: "http://10.0.2.2:8000/")
    .let { if (it.endsWith("/")) it else "$it/" }

// Release signing comes from local.properties or, on CI, environment variables of the same names. The keystore and its
// passwords never live in the repository; without all four values the release build stays unsigned.
// A key left empty in local.properties counts as missing, so it does not hide the environment variable.
fun signingValue(name: String): String? =
    localProps.getProperty(name)?.takeIf { it.isNotBlank() } ?: System.getenv(name)?.takeIf { it.isNotBlank() }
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
        versionCode = 2
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "HEALTHOS_BASE_URL", "\"$healthOsBaseUrl\"")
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
    }
}

// A release build without HEALTHOS_BASE_URL would ship pointing at http://10.0.2.2:8000/, which no phone can reach.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    val baseUrlMissing = configuredBaseUrl == null
    doFirst {
        if (baseUrlMissing) {
            throw GradleException(
                "HEALTHOS_BASE_URL is not set. Add it to local.properties (see local.properties.example) " +
                    "before building a release.",
            )
        }
    }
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
    implementation(libs.tink.android)

    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.biometric)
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
