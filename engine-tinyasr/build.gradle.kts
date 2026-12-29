plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.murrscribe.engine.tinyasr"
    compileSdk = 35

    defaultConfig {
        minSdk = 28
        // Prebuilt libtinyasr.so lives in src/main/jniLibs/arm64-v8a.
        // Rebuild: scripts/build_tinyasr.ps1 (pinned Telegram tinyasr commit).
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
    implementation(libs.kotlinx.coroutines.android)
}
