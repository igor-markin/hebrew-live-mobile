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
        versionCode = 160
        versionName = "0.53.7-pixel"
        // the phone is arm64
        ndk { abiFilters += listOf("arm64-v8a") }
        manifestPlaceholders["appLabel"] = "Tirgum"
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
            test.outputs.upToDateWhen { false }
        }
    }

    lint {
        checkReleaseBuilds = false
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    // Call audio through Shizuku (Shizuku Next on the phone): the shell user may record a call.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // T-737: the WebSocket to the Tirgum core on the Mac
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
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
