import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val configuredCompileSdk = (findProperty("compileSdkVersion") as String?)?.toIntOrNull() ?: 36
val isAndroidHost = System.getProperty("os.version", "").contains("android", ignoreCase = true) ||
    System.getenv("TERMUX_VERSION") != null ||
    System.getenv("PREFIX")?.contains("com.termux") == true
// Release signing is optional: it is enabled when keystore.properties exists
// (locally) or when CI writes it from repository secrets.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        FileInputStream(keystorePropsFile).use { load(it) }
    }
}
val hasReleaseSigning = keystorePropsFile.exists() &&
    listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
        .all { !keystoreProps.getProperty(it).isNullOrBlank() }

android {
    namespace = "com.perfcat.app"
    compileSdk = configuredCompileSdk
    buildToolsVersion = (findProperty("buildToolsVersion") as String?) ?: "36.0.0"
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.perfcat.app"
        minSdk = 24
        targetSdk = 36
        versionCode = 68
        versionName = "7.5.12"
        if (isAndroidHost) {
            // Termux local single-ABI build (cannot conflict with splits.abi below)
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        } else {
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DANDROID_STL=none")
                }
            }
        }
    }

    if (!isAndroidHost) {
        // Produce separate per-architecture APKs only (no universal fat APK)
        splits {
            abi {
                isEnable = true
                reset()
                include("arm64-v8a", "armeabi-v7a", "x86_64")
                isUniversalApk = false
            }
        }
        externalNativeBuild {
            cmake {
                path = file("src/main/c/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile")!!)
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasReleaseSigning) signingConfigs.getByName("release") else null
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/*.kotlin_module",
                "/META-INF/*.version",
                "/kotlin/**",
                "/DebugProbesKt.bin"
            )
        }
    }

    compileOptions {
        // Java 11 bytecode keeps the build free of core-library desugaring.
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        isCoreLibraryDesugaringEnabled = false
    }

    kotlinOptions {
        jvmTarget = "11"
    }

    lint {
        // The Miuix UI library declares minSdk 26 (it only touches API 31+
        // graphics behind runtime checks), so NewApi warnings are expected on
        // our Android 7 (API 24) floor and must not fail release builds.
        disable += "NewApi"
        abortOnError = false
    }

    buildFeatures {
        compose = true
        prefab = true
    }
}

// Compile the app with a real JDK 11 toolchain (Gradle/AGP itself still runs
// on JDK 17+, which AGP 8.x requires). Gradle finds JDK 11 through the
// `JDK11` environment variable, `org.gradle.java.installations.paths`, or its
// normal auto-detection.
//
// Android/Termux hosts cannot use Gradle toolchains because Gradle's native
// `SystemInfo` service is unavailable there; on those hosts we keep the
// Java 11 source/target settings above, which still emit Java 11 bytecode.

if (!isAndroidHost) {
    kotlin {
        jvmToolchain(11)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // On-device Wireless ADB SPAKE2 + TLS 1.3 pairing (identical BoringSSL prefab stack to Shizuku)
    implementation("io.github.vvb2060.ndk:boringssl:20250114")
    implementation("org.lsposed.libcxx:libcxx:27.0.12077973")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("top.yukonga.miuix.kmp:miuix:0.3.0")
}
