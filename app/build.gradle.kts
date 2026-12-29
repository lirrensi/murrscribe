plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// CI release signing (see .github/workflows/release.yml): when all four
// env vars are present (maintainer keystore secret, or a CI-generated
// ephemeral keystore), the release build is signed with them. Local builds
// without the env vars keep the default unsigned release behaviour.
val ciKeystorePath = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
val ciKeystorePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
val ciKeyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
val ciKeyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
val hasReleaseSigning = ciKeystorePath != null && ciKeystorePassword != null &&
    ciKeyAlias != null && ciKeyPassword != null

android {
    namespace = "com.murrscribe"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.murrscribe"
        minSdk = 28
        targetSdk = 35
        // Forward-only vs the Java prototype (versionCode 21) it replaces.
        versionCode = 22
        versionName = "0.1.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(ciKeystorePath!!)
                storePassword = ciKeystorePassword
                keyAlias = ciKeyAlias
                keyPassword = ciKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
    implementation(libs.material)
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
