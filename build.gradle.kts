plugins {
    id("com.android.application") version "9.5.0" apply false
    id("com.android.library") version "9.5.0" apply false
    // AGP 9 compiles Kotlin itself; this pins the Kotlin version (GeckoView ships Kotlin 2.4 metadata).
    id("org.jetbrains.kotlin.android") version "2.4.20" apply false
}

// One version for both apps: a release always ships a matching TV and phone app.
extra["appVersion"] = "1.1.2"
extra["buildNumber"] = 4
