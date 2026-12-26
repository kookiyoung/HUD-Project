plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.casper.s9hud"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.casper.s9hud"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // Zero AndroidX / Material bloat for minimum memory footprint and fastest startup.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
