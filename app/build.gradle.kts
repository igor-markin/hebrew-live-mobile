plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.markin.hebrewlive"
    compileSdk = 36

    buildFeatures {
        aidl = true
        buildConfig = true
        compose = true
    }

    defaultConfig {
        applicationId = "com.markin.hebrewlive"
        minSdk = 33
        targetSdk = 36
        versionCode = 145
        versionName = "0.45.1-pixel"
        // the adb client's spake2 library: the phone is arm64
        ndk { abiFilters += listOf("arm64-v8a") }
        manifestPlaceholders["appLabel"] = "Hebrew Live"
        // T-737: the Mac's address on the tailnet (wss://<mac>.<tailnet>.ts.net:8770/ws), from -PmacUrl=…
        // kept out of the repository, editable on the screen
        buildConfigField("String", "MAC_URL", "\"" + ((project.findProperty("macUrl") as String?) ?: "") + "\"")
    }

    buildTypes {
        release {
            // R8 shrinking without renaming (0.19.1.6)
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Trial build for one phone: signed with the debug key so adb can install it.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric draws the Compose screens on the JVM (ScreensTest: -Pscreens.out=<dir> saves them as PNG).
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            listOf("screens.out", "robolectric.dependency.repo.url").forEach { key ->
                project.findProperty(key)?.let { test.systemProperty(key, it) }
            }
            // conscrypt-android has no host library: Robolectric must not try to install it.
            test.systemProperty("robolectric.conscryptMode", "OFF")
            test.outputs.upToDateWhen { false }
        }
    }

    lint {
        checkReleaseBuilds = false
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
        // BouncyCastle's Picnic tables (1.2 MB): the app signs only the adb key's RSA certificate (adb/Adb.kt).
        resources { excludes += "org/bouncycastle/pqc/crypto/picnic/**" }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    // Call audio without Shizuku: the app's own adb client over Wireless debugging (shell/ and adb/).
    // libadb-android is dual GPL-3.0-or-later OR Apache-2.0: we take Apache-2.0. It brings spake2-android (LGPL-3.0,
    // a separate .so) and BouncyCastle (MIT).
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    // The bundled Conscrypt: pairing needs TLS 1.3 with exportKeyingMaterial, which the platform's hides.
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    // T-737: the WebSocket to the Tirgum core on the Mac
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // The adb key's self-signed certificate (bcprov is already a runtime dependency of libadb-android).
    compileOnly("org.bouncycastle:bcprov-jdk15to18:1.81")
    // The screen: Jetpack Compose with Material 3.
    implementation(platform("androidx.compose:compose-bom:2025.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.12.4")
    testImplementation("junit:junit:4.13.2")
    // The real org.json for JVM tests (Android's is a stub there).
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation(platform("androidx.compose:compose-bom:2025.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
