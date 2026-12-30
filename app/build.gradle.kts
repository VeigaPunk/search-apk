import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing is optional. Without keystore.properties (a fresh clone, CI, F-Droid's build
// server) assembleRelease still works and produces an unsigned APK.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use(::load)
}

// Port of tools/fixture-server that the fixture build talks to: -PfixturePort=8899.
val fixturePort = providers.gradleProperty("fixturePort").orElse("8787").get().toInt()

android {
    namespace = "com.searchapk.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.searchapk.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 10
        versionName = "0.7.1"
    }

    signingConfigs {
        if (keystoreProperties.getProperty("storeFile") != null) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                // v2 covers Android 8; v3 adds key-rotation support on Android 9 and newer.
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            // Code shrinking only: F-Droid advises against the resource shrinker for reproducible builds.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            // AGP would embed the checkout's HEAD commit in META-INF/version-control-info.textproto.
            // The release is built before its own commit exists, so that hash would never match the tag.
            vcsInfo { include = false }
        }
        create("fixture") {
            // The release build plus the fixture interceptor (src/fixture), so a fixture run
            // exercises the shrunk code that ships. Debug-signed and same applicationId: it
            // replaces a debug install, but a release-signed install has to be uninstalled first.
            initWith(getByName("release"))
            matchingFallbacks += "release"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("String", "FIXTURE_BASE_URL", "\"http://10.0.2.2:$fixturePort\"")
        }
    }

    // standard is the GitHub release and Google Play build. fdroid is the same app without Google's
    // non-free ML Kit language identification, for F-Droid's main repository: the answer language
    // then comes from the thread or the device. Both keep applicationId, versionCode and signing.
    flavorDimensions += "distribution"
    productFlavors {
        create("standard") {
            dimension = "distribution"
            isDefault = true
            proguardFile("proguard-standard.pro")
        }
        create("fdroid") {
            dimension = "distribution"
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

    dependenciesInfo {
        // The encrypted dependency-metadata signing block is readable only by Google; F-Droid rejects APKs that carry it.
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        jniLibs {
            // One APK carries four ABIs, and ML Kit's library is about 1 MB in each. Stored compressed they
            // take less than half the room, and the installer unpacks only the device's own ABI.
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*",
                "/META-INF/*.kotlin_module",
                "/META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                // Library version markers, kotlin-reflect's metadata and the coroutine debugger's agent: nothing reads them here.
                "/META-INF/*.version",
                "/kotlin/**.kotlin_builtins",
                "/DebugProbesKt.bin",
            )
        }
    }
}

// The live MCP tests run only with EXA_LIVE=1. As a task input, a result recorded without it
// (up-to-date or from the build cache) is not replayed when it is set.
tasks.withType<Test>().configureEach {
    inputs.property("exaLive", providers.environmentVariable("EXA_LIVE").orElse(""))
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.datastore.preferences)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    implementation(libs.markdown.renderer.m3)

    // Non-free (Google's ML Kit Terms of Service), so the fdroid flavor leaves it out.
    "standardImplementation"(libs.mlkit.language.id)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.turbine)
    testImplementation(libs.org.json)
}
