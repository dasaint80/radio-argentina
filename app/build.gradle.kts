plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing comes from environment variables (CI secrets or a local shell).
// Without them the release build is signed with the debug key so a build still produces an APK.
val keystoreFile = System.getenv("ANDROID_KEYSTORE_FILE")?.let { file(it) }
val hasReleaseKey = keystoreFile?.exists() == true && !System.getenv("ANDROID_KEYSTORE_PASSWORD").isNullOrEmpty()
// build-release.sh sets this so a published APK can never fall back to the debug key by accident.
if (System.getenv("REQUIRE_RELEASE_KEY") == "1" && !hasReleaseKey) {
    throw GradleException("Release key required but ANDROID_KEYSTORE_FILE / ANDROID_KEYSTORE_PASSWORD are missing or wrong.")
}

android {
    namespace = "com.radioargentina.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.radioargentina.app"
        minSdk = 26
        targetSdk = 35
        // Raise both for every published APK (versionCode must always go up).
        versionCode = 3
        versionName = "0.2.0"
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = keystoreFile
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "radioargentina"
                keyPassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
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
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.0")
    implementation("androidx.media3:media3-session:1.5.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.9.0")
}
