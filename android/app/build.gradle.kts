plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing is read from environment variables (set by the GitHub release workflow).
val keystorePath: String? = System.getenv("KEYSTORE_FILE")

android {
    namespace = "com.vaishnav.astrostack"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.vaishnav.astrostack"
        minSdk = 29
        targetSdk = 36
        // Play needs a higher versionCode for every upload; the release workflow passes its run number.
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = "1.1"
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storeType = "pkcs12"
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystorePath != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
