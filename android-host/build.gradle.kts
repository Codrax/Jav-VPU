// The module's Android host (engine owner, platform pieces): used by this repo's app and bundled by the Javy app.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "jav.vpu.host"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        minSdk = 26
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static") } }
    }
    // libjavwhisper: whisper.cpp + JNI wrapper, same CMake project as the desktop build.
    externalNativeBuild { cmake { path = rootProject.file("native/CMakeLists.txt") } }
    // Only the default Whisper model is packaged (models/ may hold others for testing); copied to app storage on first start.
    sourceSets.getByName("main").assets.directories.add(layout.buildDirectory.dir("modelAssets").get().asFile.absolutePath)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin { jvmToolchain(21) }

dependencies {
    api(project(":core"))
    implementation(libs.androidx.core)
    implementation(libs.coroutines.android)
}

/** Must match VpuConfig.model. */
val bundledModel = "whisper/ggml-base.en.bin"
val stageModel by tasks.registering(Copy::class) {
    from(rootProject.file("models/$bundledModel"))
    into(layout.buildDirectory.dir("modelAssets/whisper"))
}
tasks.named("preBuild") { dependsOn(stageModel) }
