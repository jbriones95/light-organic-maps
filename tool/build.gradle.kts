import java.io.File
import org.gradle.api.GradleException

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.light.sdk)
}

val releaseKeystorePath = System.getenv("LIGHTMAPS_KEYSTORE_FILE").orEmpty()
val releaseKeystorePassword = System.getenv("LIGHTMAPS_KEYSTORE_PASSWORD").orEmpty()
val releaseKeyAlias = System.getenv("LIGHTMAPS_KEY_ALIAS").orEmpty()
val releaseKeyPassword = System.getenv("LIGHTMAPS_KEY_PASSWORD").orEmpty()
val releaseSigningConfigured = releaseKeystorePath.isNotBlank() &&
    File(releaseKeystorePath).isFile &&
    releaseKeystorePassword.isNotBlank() &&
    releaseKeyAlias.isNotBlank() &&
    releaseKeyPassword.isNotBlank()
val requireReleaseSigning =
    providers.gradleProperty("lightMaps.requireReleaseSigning").orNull == "true"
if (requireReleaseSigning && !releaseSigningConfigured) {
    throw GradleException(
        "Release signing is required but not configured. Set LIGHTMAPS_KEYSTORE_FILE, " +
            "LIGHTMAPS_KEYSTORE_PASSWORD, LIGHTMAPS_KEY_ALIAS and LIGHTMAPS_KEY_PASSWORD " +
            "(the release workflow supplies them from GitHub Actions secrets).",
    )
}

android {
    compileSdk = rootProject.ext["compileSdk"] as Int

    signingConfigs {
        create("lightsdkDev") {
            storeFile = file("../sdk/keys/lightsdk-dev.jks")
            storePassword = "android"
            keyAlias = "lightsdk-dev"
            keyPassword = "android"
            enableV3Signing = true
            enableV4Signing = true
        }
        if (releaseSigningConfigured) {
            create("releaseProduction") {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    defaultConfig {
        minSdk = rootProject.ext["minSdk"] as Int
        targetSdk = rootProject.ext["targetSdk"] as Int

        manifestPlaceholders["sdkVersion"] = property("sdkVersion") as String
    }

    buildTypes {
        debug { signingConfig = signingConfigs.getByName("lightsdkDev") }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName(
                if (releaseSigningConfigured) "releaseProduction" else "lightsdkDev",
            )
        }
    }

    packaging {
        // Light Phone III is arm64-v8a; the x86_64 slice is kept for the desktop
        // emulator. Drop the 32-bit and x86 slices pulled in by SDK dependencies.
        jniLibs {
            excludes += listOf("lib/x86/**", "lib/armeabi-v7a/**")
        }
    }

    lint {
        warningsAsErrors = false
        error += "RestrictedApi"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(rootProject.ext["jvmTarget"] as String)
        targetCompatibility = JavaVersion.toVersion(rootProject.ext["jvmTarget"] as String)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(
            org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget(
                rootProject.ext["jvmTarget"] as String
            )
        )
    }
}

dependencies {
    implementation(project(":sdk:client"))
    implementation(project(":maps-backend"))
    implementation(project(":om:sdk"))
    implementation(project(":om:world"))
    testImplementation(libs.kotlin.test)
    ksp(libs.androidx.room.compiler)
}
