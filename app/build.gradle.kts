plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// bergamot-translator checkout used for the native translator (scripts/fetch-deps.sh pins the commit).
val bergamotSrc = rootProject.file("third_party/bergamot-translator").absolutePath
// -Pvocabulary=/path/vocabulary.json: the desktop app's word list, built into the APK. It holds family names,
// so it is never in the repository; without it the app runs with an empty list.
val vocabularyFile = (project.findProperty("vocabulary") as String?)?.let { file(it) }
val vocabularyDir = layout.buildDirectory.dir("generated/vocabulary")

android {
    namespace = "com.markin.hebrewlive"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    buildFeatures {
        aidl = true
        buildConfig = true
        compose = true
    }

    defaultConfig {
        applicationId = "com.markin.hebrewlive"
        minSdk = 33
        targetSdk = 36
        versionCode = 82
        versionName = "0.23.0-pixel"
        ndk { abiFilters += listOf("arm64-v8a") }
        manifestPlaceholders["appLabel"] = "Hebrew Live"
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DBERGAMOT_SRC=$bergamotSrc",
                )
                cppFlags += "-O3"
            }
        }
    }

    buildTypes {
        release {
            // R8 shrinking without renaming (0.19.1.6): the APK was 122 MB, 28 MB of it unshrunk code.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Trial build for one phone: signed with the debug key so adb can install it.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets["main"].assets.srcDir(vocabularyDir)

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric draws the Compose screens on the JVM (ScreensTest: -Pscreens.out=<dir> saves them as PNG).
        unitTests.isIncludeAndroidResources = true
        // Host replay of a recorded call (ReplayTest): -Preplay.events=… -Preplay.model=… -Preplay.lib=<dir of a host build>.
        unitTests.all { test ->
            listOf("replay.events", "replay.model", "replay.vocabulary", "replay.out", "replay.settings", "screens.out",
                "robolectric.dependency.repo.url").forEach { key ->
                project.findProperty(key)?.let { test.systemProperty(key, it) }
            }
            project.findProperty("replay.lib")?.let { test.systemProperty("java.library.path", it) }
            // conscrypt-android has no host library: Robolectric must not try to install it.
            test.systemProperty("robolectric.conscryptMode", "OFF")
            test.outputs.upToDateWhen { false }
        }
    }

    androidResources {
        // Keep the recognizer files uncompressed so sherpa-onnx can read them from assets quickly.
        noCompress += listOf("onnx", "txt")
    }

    lint {
        checkReleaseBuilds = false
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // sherpa-onnx's C++ API: nothing loads it (the Kotlin API is the jni library, ForeignAsr opens the C API).
            excludes += "**/libsherpa-onnx-cxx-api.so"
            // ONNX Runtime comes twice: inside sherpa-onnx (1.28.2) and with onnxruntime-android (1.28.0, for BlueTTS).
            // One copy serves both: each asks it for the C API of version 28 or lower.
            pickFirsts += "**/libonnxruntime.so"
        }
        // BouncyCastle's Picnic tables (1.2 MB): the app signs only the adb key's RSA certificate (adb/Adb.kt).
        resources { excludes += "org/bouncycastle/pqc/crypto/picnic/**" }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

val copyVocabulary = tasks.register<Copy>("copyVocabulary") {
    into(vocabularyDir)
    if (vocabularyFile != null) {
        from(vocabularyFile) { rename { "vocabulary.json" } }
    }
}
tasks.named("preBuild") { dependsOn(copyVocabulary) }

dependencies {
    implementation(files("libs/sherpa-onnx-2.0.3.aar"))
    // BlueTTS and its G2P (0.23): their ONNX graphs through ONNX Runtime's Java API; the native library is sherpa's
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.28.0")
    // Call audio without Shizuku: the app's own adb client over Wireless debugging (shell/ and adb/).
    // libadb-android is dual GPL-3.0-or-later OR Apache-2.0: we take Apache-2.0. It brings spake2-android (LGPL-3.0,
    // a separate .so) and BouncyCastle (MIT).
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    // The bundled Conscrypt: pairing needs TLS 1.3 with exportKeyingMaterial, which the platform's hides.
    implementation("org.conscrypt:conscrypt-android:2.5.3")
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
