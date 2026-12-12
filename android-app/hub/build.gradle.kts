plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "id.neotica.minidroid.hub"
    compileSdk = 36

    defaultConfig {
        applicationId = "id.neotica.minidroid.hub"
        minSdk = 28
        targetSdk = 34
        versionCode = 24
        versionName = "0.2.14"
    }

    buildFeatures {
        buildConfig = true
    }

    val keystorePath = System.getenv("MINIDROID_KEYSTORE_PATH")
    val hasPersistentKeystore = !keystorePath.isNullOrBlank() && file(keystorePath).exists()

    signingConfigs {
        if (hasPersistentKeystore) {
            create("persistent") {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("MINIDROID_KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("MINIDROID_KEY_ALIAS") ?: ""
                keyPassword = System.getenv("MINIDROID_KEY_PASSWORD") ?: ""
            }
        }
    }

    buildTypes {
        debug {
            if (hasPersistentKeystore) {
                signingConfig = signingConfigs.getByName("persistent")
            }
        }
        release {
            isMinifyEnabled = false
            if (hasPersistentKeystore) {
                signingConfig = signingConfigs.getByName("persistent")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
}
