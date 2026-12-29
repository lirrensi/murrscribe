plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.murrscribe"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.murrscribe"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-skeleton"
        ndk { abiFilters += "arm64-v8a" }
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
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.kotlinx.coroutines.android)

    // More modules, on purpose — separation first (owner decision).
    implementation(project(":core"))
    implementation(project(":audio"))
    implementation(project(":engine-tinyasr"))
    implementation(project(":engine-sherpa"))
    implementation(project(":engine-remote"))
    implementation(project(":engine-fake"))
    implementation(project(":text-rules"))
    implementation(project(":model-manager"))
    implementation(project(":feature-floating"))
}
