plugins {
    id("com.android.library")
}

android {
    namespace = "app.dramadeck.core"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        minSdk = 21
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // FileProvider, to hand downloaded updates to Android's installer.
    api("androidx.core:core:1.13.1")
}
