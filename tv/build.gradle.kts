import java.util.Properties

plugins {
    id("com.android.application")
}

val appVersion = rootProject.extra["appVersion"] as String
val buildNumber = rootProject.extra["buildNumber"] as Int

// "modern": current GeckoView, Android 8+ (Fire OS 7/8).
// "legacy": GeckoView 144, the last release supporting Android 5–7 (Fire OS 5/6, e.g. Fire TV Stick 4K 1st gen).
val geckoviewModern = "159.0.20261102144711"
val geckoviewLegacy = "144.0.20251027123126"

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "app.dramadeck.tv"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "app.dramadeck.tv"
        targetSdk = 36
        versionName = appVersion
    }

    buildFeatures {
        resValues = true
    }

    flavorDimensions += "engine"
    productFlavors {
        create("modern") {
            dimension = "engine"
            minSdk = 26
            // +1000 so a device that later moves to a newer Fire OS can upgrade from legacy to modern.
            versionCode = 1000 + buildNumber
            resValue("string", "update_asset_prefix", "DramaDeck-TV-")
        }
        create("legacy") {
            dimension = "engine"
            minSdk = 21
            versionCode = buildNumber
            versionNameSuffix = "-legacy"
            resValue("string", "update_asset_prefix", "DramaDeck-TV-legacy-")
        }
    }

    // One APK per ABI: Fire TV sticks may run a 32-bit userland on 64-bit CPUs.
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a")
            // -Pemu adds an x86_64 APK for testing on the Android emulator.
            if (project.hasProperty("emu")) include("x86_64")
            isUniversalApk = false
        }
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Same key as release, so a debug build can be installed over a release one while testing.
            signingConfig = signingConfigs.findByName("release")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    // Compressed native libraries: roughly halves the download for Fire TV sticks.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    // Episodes play in Android's own video player (hardware decoding, smooth on low-memory sticks);
    // Gecko only opens the site's episode page to find the video.
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    // QR code for the phone web app.
    implementation("com.google.zxing:core:3.5.3")
    "modernImplementation"("org.mozilla.geckoview:geckoview:$geckoviewModern")
    "legacyImplementation"("org.mozilla.geckoview:geckoview:$geckoviewLegacy")
}

// Release APKs for GitHub, with the fixed names the in-app updater looks for:
// DramaDeck-TV-<abi>.apk (modern) and DramaDeck-TV-legacy-armeabi-v7a.apk.
tasks.register<Copy>("dist") {
    dependsOn("assembleModernRelease", "assembleLegacyRelease")
    from(layout.buildDirectory.dir("outputs/apk/modern/release")) {
        include("*-release.apk")
        rename(Regex("tv-modern-(.+)-release\\.apk").toPattern(), "DramaDeck-TV-$1.apk")
    }
    from(layout.buildDirectory.dir("outputs/apk/legacy/release")) {
        include("*-armeabi-v7a-release.apk")
        rename(Regex("tv-legacy-(.+)-release\\.apk").toPattern(), "DramaDeck-TV-legacy-$1.apk")
    }
    into(rootProject.file("dist"))
}
