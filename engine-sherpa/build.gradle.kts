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
    // Single pinned, checksum-verified release AAR (v1.13.8), fetched into
    // libs/ by scripts/fetch-sherpa.ps1 — run it once after cloning.
    // NEVER add regular onnxruntime-android: Sherpa's AAR already ships
    // libonnxruntime.so; a second copy collides. See README.md in this module.
    implementation(files("libs/sherpa-onnx-1.13.8.aar"))
    implementation(libs.kotlinx.coroutines.android)
}

val sherpaAar = layout.projectDirectory.file("libs/sherpa-onnx-1.13.8.aar")
val verifySherpaAar = tasks.register("verifySherpaAar") {
    description = "Fail loudly when the pinned Sherpa AAR is missing (run scripts/fetch-sherpa.ps1)."
    doLast {
        val f = sherpaAar.asFile
        check(f.exists()) {
            "Pinned Sherpa AAR missing at libs/sherpa-onnx-1.13.8.aar — run scripts/fetch-sherpa.ps1 first."
        }
        check(f.length() == 50129134L) {
            "Sherpa AAR size mismatch — re-run scripts/fetch-sherpa.ps1 (pinned v1.13.8, 50129134 bytes)."
        }
    }
}
tasks.named("preBuild") { dependsOn(verifySherpaAar) }
