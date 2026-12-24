plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.organicmaps.sdk.maps.world"
    compileSdk = rootProject.ext["compileSdk"] as Int

    defaultConfig {
        minSdk = rootProject.ext["minSdk"] as Int
    }

    androidResources {
        noCompress += listOf("mwm")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
