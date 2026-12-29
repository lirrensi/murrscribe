plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.murrscribe.engine.sherpa"
    compileSdk = 35

    defaultConfig {
        minSdk = 28
        ndk { abiFilters += "arm64-v8a" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

dependencies {
    api(project(":core"))
    // SHERPA AAR SPIKE PENDING: a single pinned, checksum-verified release AAR
    // will be fetched into libs/ by an explicit scripts/fetch-sherpa.ps1
    // (HumType pattern) and added here as implementation(files("libs/...aar")).
    // NEVER add regular onnxruntime-android: Sherpa's AAR already ships
    // libonnxruntime.so; a second copy collides. See README.md in this module.
}
