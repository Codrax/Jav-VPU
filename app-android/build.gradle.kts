plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "jav.vpu.android"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        // Same ID for debug and release: same app, debug just adds the debug UI.
        applicationId = "com.codrutsoft.jav.vpu"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static") } }
    }

    // libjavwhisper: whisper.cpp + JNI wrapper, same CMake project as the desktop build.
    externalNativeBuild { cmake { path = rootProject.file("native/CMakeLists.txt") } }

    buildTypes {
        debug {
            resValue("string", "app_name", "Jav VPU (debug)")
            // whisper.cpp is unusably slow unoptimized; the CMake args above force Release for debug too.
        }
        release {
            isMinifyEnabled = false
            resValue("string", "app_name", "Jav VPU")
            // TODO: real signing config. Debug key for now so the APK installs.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures { resValues = true }

    // Only the default Whisper model is packaged (models/ may hold others for testing), uncompressed;
    // it is copied to app storage on first start.
    sourceSets.getByName("main").assets.directories.add(layout.buildDirectory.dir("modelAssets").get().asFile.absolutePath)
    androidResources { noCompress += "bin" }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources.excludes += listOf("META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties", "META-INF/*.kotlin_module")
    }
}

kotlin { jvmToolchain(21) }

/** Must match VpuConfig.model. */
val bundledModel = "whisper/ggml-base.en.bin"
val stageModel by tasks.registering(Copy::class) {
    from(rootProject.file("models/$bundledModel"))
    into(layout.buildDirectory.dir("modelAssets/whisper"))
}
tasks.named("preBuild") { dependsOn(stageModel) }

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core)
    implementation(libs.coroutines.android)
    // Release builds ship without Compose or the debug UI.
    debugImplementation(project(":debug-ui"))
    debugImplementation(libs.androidx.activity.compose)
    releaseCompileOnly(libs.compose.runtime)
}
