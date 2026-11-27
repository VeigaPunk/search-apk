plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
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
        versionCode = 5
        versionName = "0.3.1"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        create("fixture") {
            initWith(getByName("debug"))
            matchingFallbacks += "debug"
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            // Same applicationId as debug on purpose: installing the fixture APK
            // replaces the debug install instead of adding a second app.
            buildConfigField("String", "FIXTURE_BASE_URL", "\"http://10.0.2.2:$fixturePort\"")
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

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*",
                "/META-INF/*.kotlin_module",
                "/META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            )
        }
    }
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
    implementation(libs.markdown.renderer.coil3)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.turbine)
    testImplementation(libs.org.json)
}
