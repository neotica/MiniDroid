import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "id.neotica.minidroid"
    compileSdk = 36

    defaultConfig {
        applicationId = "id.neotica.minidroid"
        minSdk = 28
        targetSdk = 36
        versionCode = providers.gradleProperty("MINIDROID_VERSION_CODE").get().toInt()
        versionName = providers.gradleProperty("MINIDROID_VERSION_NAME").get()
        manifestPlaceholders["screenOrientation"] = "unspecified"
        buildConfigField("int", "GUEST_LCD_DENSITY", "160")
        buildConfigField("boolean", "GUEST_IS_CIRCULAR", "false")

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    flavorDimensions += "guest"
    productFlavors {
        create("sooner") {
            dimension = "guest"
            applicationIdSuffix = ".sooner"
            manifestPlaceholders["appLabel"] = "MiniDroid Sooner"
            manifestPlaceholders["screenOrientation"] = "portrait"
            buildConfigField("String", "GUEST_APP_TITLE", "\"MiniDroid Sooner\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"Android M3\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Sooner\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\uD83E\uDD16\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#546E7A\"")
            buildConfigField("int", "GUEST_API_LEVEL", "0")
            buildConfigField("String", "GUEST_CPU", "\"arm926\"")
            buildConfigField("int", "GUEST_RAM_MB", "128")
            buildConfigField("int", "GUEST_WIDTH", "320")
            buildConfigField("int", "GUEST_HEIGHT", "240")
            buildConfigField("int", "GUEST_ROM_VERSION", "1")
            buildConfigField("int", "GUEST_PORT_OFFSET", "90")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1\""
            )
        }

        create("base") {
            dimension = "guest"
            applicationIdSuffix = ".base"
            manifestPlaceholders["appLabel"] = "MiniDroid 1.0"
            buildConfigField("String", "GUEST_APP_TITLE", "\"MiniDroid 1.0\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"Android 1.0\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Base\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\uD83C\uDF4E\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#7CB342\"")
            buildConfigField("int", "GUEST_API_LEVEL", "1")
            buildConfigField("String", "GUEST_CPU", "\"arm926\"")
            buildConfigField("int", "GUEST_RAM_MB", "128")
            buildConfigField("int", "GUEST_WIDTH", "320")
            buildConfigField("int", "GUEST_HEIGHT", "480")
            buildConfigField("int", "GUEST_ROM_VERSION", "1")
            buildConfigField("int", "GUEST_PORT_OFFSET", "100")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1\""
            )
        }

        create("cupcake") {
            dimension = "guest"
            applicationIdSuffix = ".cupcake"
            manifestPlaceholders["appLabel"] = "MiniDroid 1.5"
            buildConfigField("String", "GUEST_APP_TITLE", "\"MiniDroid 1.5\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"Android 1.5\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Cupcake\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\uD83E\uDDC1\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#EC407A\"")
            buildConfigField("int", "GUEST_API_LEVEL", "3")
            buildConfigField("String", "GUEST_CPU", "\"arm926\"")
            buildConfigField("int", "GUEST_RAM_MB", "128")
            buildConfigField("int", "GUEST_WIDTH", "320")
            buildConfigField("int", "GUEST_HEIGHT", "480")
            buildConfigField("int", "GUEST_ROM_VERSION", "3")
            buildConfigField("int", "GUEST_PORT_OFFSET", "50")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1\""
            )
        }

        create("donut") {
            dimension = "guest"
            applicationIdSuffix = ".donut"
            manifestPlaceholders["appLabel"] = "MiniDroid 1.6"
            buildConfigField("String", "GUEST_APP_TITLE", "\"MiniDroid 1.6\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"Android 1.6\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Donut\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\uD83C\uDF69\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#FF7043\"")
            buildConfigField("int", "GUEST_API_LEVEL", "4")
            buildConfigField("String", "GUEST_CPU", "\"arm926\"")
            buildConfigField("int", "GUEST_RAM_MB", "128")
            buildConfigField("int", "GUEST_WIDTH", "320")
            buildConfigField("int", "GUEST_HEIGHT", "480")
            buildConfigField("int", "GUEST_ROM_VERSION", "5")
            buildConfigField("int", "GUEST_PORT_OFFSET", "0")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1\""
            )
        }

        create("eclair") {
            dimension = "guest"
            applicationIdSuffix = ".eclair"
            manifestPlaceholders["appLabel"] = "MiniDroid 2.1"
            buildConfigField("String", "GUEST_APP_TITLE", "\"MiniDroid 2.1\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"Android 2.1\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Eclair\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\uD83C\uDF6B\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#8D6E63\"")
            buildConfigField("int", "GUEST_API_LEVEL", "7")
            buildConfigField("String", "GUEST_CPU", "\"arm926\"")
            buildConfigField("int", "GUEST_RAM_MB", "256")
            buildConfigField("int", "GUEST_WIDTH", "320")
            buildConfigField("int", "GUEST_HEIGHT", "480")
            buildConfigField("int", "GUEST_ROM_VERSION", "3")
            buildConfigField("int", "GUEST_PORT_OFFSET", "60")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1\""
            )
        }

        create("froyo") {
            dimension = "guest"
            applicationIdSuffix = ".froyo"
            manifestPlaceholders["appLabel"] = "MiniDroid 2.2"
            buildConfigField("String", "GUEST_APP_TITLE", "\"MiniDroid 2.2\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"Android 2.2\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Froyo\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\uD83C\uDF66\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#26C6DA\"")
            buildConfigField("int", "GUEST_API_LEVEL", "8")
            buildConfigField("String", "GUEST_CPU", "\"arm926\"")
            buildConfigField("int", "GUEST_RAM_MB", "256")
            buildConfigField("int", "GUEST_WIDTH", "320")
            buildConfigField("int", "GUEST_HEIGHT", "480")
            buildConfigField("int", "GUEST_ROM_VERSION", "4")
            buildConfigField("int", "GUEST_PORT_OFFSET", "10")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1\""
            )
        }

        create("gingerbread") {
            dimension = "guest"
            applicationIdSuffix = ".gingerbread"
            manifestPlaceholders["appLabel"] = "MiniDroid 2.3"
            buildConfigField("String", "GUEST_APP_TITLE", "\"MiniDroid 2.3\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"Android 2.3\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Gingerbread\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\uD83C\uDF6A\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#D84315\"")
            buildConfigField("int", "GUEST_API_LEVEL", "10")
            buildConfigField("String", "GUEST_CPU", "\"arm926\"")
            buildConfigField("int", "GUEST_RAM_MB", "256")
            buildConfigField("int", "GUEST_WIDTH", "320")
            buildConfigField("int", "GUEST_HEIGHT", "480")
            buildConfigField("int", "GUEST_ROM_VERSION", "3")
            buildConfigField("int", "GUEST_PORT_OFFSET", "30")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1\""
            )
        }

        create("honeycomb") {
            dimension = "guest"
            applicationIdSuffix = ".honeycomb"
            manifestPlaceholders["appLabel"] = "MiniDroid 3.2"
            manifestPlaceholders["screenOrientation"] = "sensorLandscape"
            buildConfigField("String", "GUEST_APP_TITLE", "\"MiniDroid 3.2\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"Android 3.2\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Honeycomb\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\uD83C\uDF6F\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#00838F\"")
            buildConfigField("int", "GUEST_API_LEVEL", "13")
            buildConfigField("String", "GUEST_CPU", "\"arm926\"")
            buildConfigField("int", "GUEST_RAM_MB", "512")
            buildConfigField("int", "GUEST_WIDTH", "1024")
            buildConfigField("int", "GUEST_HEIGHT", "600")
            buildConfigField("int", "GUEST_ROM_VERSION", "3")
            buildConfigField("int", "GUEST_PORT_OFFSET", "20")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1\""
            )
        }

        create("ics") {
            dimension = "guest"
            applicationIdSuffix = ".ics"
            manifestPlaceholders["appLabel"] = "MiniDroid 4.0"
            buildConfigField("String", "GUEST_APP_TITLE", "\"MiniDroid 4.0\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"Android 4.0\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Ice Cream Sandwich\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\uD83C\uDF68\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#1E88E5\"")
            buildConfigField("int", "GUEST_API_LEVEL", "15")
            buildConfigField("String", "GUEST_CPU", "\"cortex-a8\"")
            buildConfigField("int", "GUEST_RAM_MB", "512")
            buildConfigField("int", "GUEST_WIDTH", "480")
            buildConfigField("int", "GUEST_HEIGHT", "800")
            buildConfigField("int", "GUEST_ROM_VERSION", "3")
            buildConfigField("int", "GUEST_PORT_OFFSET", "40")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1 qemu.gles=0\""
            )
        }

        create("wear") {
            dimension = "guest"
            applicationIdSuffix = ".wear"
            manifestPlaceholders["appLabel"] = "MiniWear"
            buildConfigField("String", "GUEST_APP_TITLE", "\"MiniWear\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"Android Wear 4.4W\"")
            buildConfigField("String", "GUEST_CODENAME", "\"KitKat Wear\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\u231A\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#00897B\"")
            buildConfigField("int", "GUEST_API_LEVEL", "20")
            buildConfigField("String", "GUEST_CPU", "\"cortex-a8\"")
            buildConfigField("int", "GUEST_RAM_MB", "512")
            buildConfigField("int", "GUEST_WIDTH", "320")
            buildConfigField("int", "GUEST_HEIGHT", "320")
            buildConfigField("int", "GUEST_LCD_DENSITY", "240")
            buildConfigField("boolean", "GUEST_IS_CIRCULAR", "true")
            buildConfigField("int", "GUEST_ROM_VERSION", "1")
            buildConfigField("int", "GUEST_PORT_OFFSET", "70")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1 qemu.gles=0\""
            )
        }

        create("wear71") {
            dimension = "guest"
            applicationIdSuffix = ".wear71"
            manifestPlaceholders["appLabel"] = "MiniWear 7.1"
            buildConfigField("String", "GUEST_APP_TITLE", "\"MiniWear 7.1\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"Wear OS 7.1\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Nougat Wear\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\u231A\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#2962FF\"")
            buildConfigField("int", "GUEST_API_LEVEL", "25")
            buildConfigField("String", "GUEST_CPU", "\"cortex-a8\"")
            buildConfigField("int", "GUEST_RAM_MB", "512")
            buildConfigField("int", "GUEST_WIDTH", "320")
            buildConfigField("int", "GUEST_HEIGHT", "320")
            buildConfigField("int", "GUEST_LCD_DENSITY", "240")
            buildConfigField("boolean", "GUEST_IS_CIRCULAR", "true")
            buildConfigField("int", "GUEST_ROM_VERSION", "1")
            buildConfigField("int", "GUEST_PORT_OFFSET", "80")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 androidboot.hardware=goldfish androidboot.selinux=permissive console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1 qemu.gles=0\""
            )
        }

        create("neoticaDonut") {
            dimension = "guest"
            applicationIdSuffix = ".neotica.donut"
            manifestPlaceholders["appLabel"] = "NeoticaOS 1.6"
            buildConfigField("String", "GUEST_APP_TITLE", "\"NeoticaOS 1.6\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"NeoticaOS 1.6\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Neotica Donut\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\u2728\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#5A65B8\"")
            buildConfigField("int", "GUEST_API_LEVEL", "4")
            buildConfigField("String", "GUEST_CPU", "\"arm926\"")
            buildConfigField("int", "GUEST_RAM_MB", "128")
            buildConfigField("int", "GUEST_WIDTH", "320")
            buildConfigField("int", "GUEST_HEIGHT", "480")
            buildConfigField("int", "GUEST_ROM_VERSION", "10")
            buildConfigField("int", "GUEST_PORT_OFFSET", "110")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1\""
            )
        }

        create("neoticaFroyo") {
            dimension = "guest"
            applicationIdSuffix = ".neotica.froyo"
            manifestPlaceholders["appLabel"] = "NeoticaOS 2.2"
            buildConfigField("String", "GUEST_APP_TITLE", "\"NeoticaOS 2.2\"")
            buildConfigField("String", "GUEST_OS_NAME", "\"NeoticaOS 2.2\"")
            buildConfigField("String", "GUEST_CODENAME", "\"Neotica Froyo\"")
            buildConfigField("String", "GUEST_EMOJI", "\"\u2728\"")
            buildConfigField("String", "GUEST_ACCENT_COLOR", "\"#5A65B8\"")
            buildConfigField("int", "GUEST_API_LEVEL", "8")
            buildConfigField("String", "GUEST_CPU", "\"arm926\"")
            buildConfigField("int", "GUEST_RAM_MB", "256")
            buildConfigField("int", "GUEST_WIDTH", "320")
            buildConfigField("int", "GUEST_HEIGHT", "480")
            buildConfigField("int", "GUEST_ROM_VERSION", "3")
            buildConfigField("int", "GUEST_PORT_OFFSET", "120")
            buildConfigField(
                "String",
                "GUEST_KERNEL_APPEND",
                "\"qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1\""
            )
        }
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
            signingConfig = if (hasPersistentKeystore) {
                signingConfigs.getByName("persistent")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // Required on Android 10+ so libqemu.so is extracted into executable nativeLibraryDir
            useLegacyPackaging = true
        }
    }

    androidResources {
        // Keep already-gzipped disk images (.z) untouched (note: AAPT2 strips/decompresses .gz)
        noCompress += listOf("z", "img")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    testImplementation("junit:junit:4.13.2")
}
