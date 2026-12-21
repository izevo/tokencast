plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.tokencast"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.tokencast"
        minSdk = 28
        targetSdk = 34
        versionCode = 11
        versionName = "0.7.1"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Debug key for now so the APK installs anywhere; swap for a real key before publishing.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // The server binary ships as lib*.so so Android extracts it somewhere executable.
    packaging { jniLibs { useLegacyPackaging = true } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // QR scanner for pairing with CastCode (bundles zxing core and its own camera view, no Play Services needed)
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // The scanner calls androidx.core at runtime but does not pull it in itself.
    implementation("androidx.core:core:1.12.0")
}
