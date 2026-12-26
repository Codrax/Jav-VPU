// The module's Android host (engine owner, platform pieces): used by this repo's app and bundled by the Javy app.
plugins {
    alias(libs.plugins.android.library)
}
// Phone NPU (Snapdragon Hexagon), the same setup as Jav-Brain's android-host: built when the Hexagon SDK is installed
// (HEXAGON_SDK_ROOT, or ~/.local/share/hexagon/6.7.0.0). Without it the app builds CPU-only. ggml comes from the
// brain's llama.cpp (../Jav-Brain) so Javy ships one libggml-htp-v73.so for both.
val hexagonSdk = (System.getenv("HEXAGON_SDK_ROOT") ?: (System.getProperty("user.home") + "/.local/share/hexagon/6.7.0.0")).let(::File)
val hexagonTools = File(hexagonSdk, "tools/HEXAGON_Tools/21.0.04")
val brainGgml = rootProject.file("../Jav-Brain/native/llama.cpp/ggml")
val htpOut = layout.buildDirectory.dir("htp/arm64-v8a").get().asFile
/** The CMake on the PATH ("4.5.2"), if any. */
val systemCmakeVersion: String? = runCatching {
    val out = providers.exec { commandLine("cmake", "--version"); isIgnoreExitValue = true }.standardOutput.asText.get()
    Regex("""cmake version (\d+\.\d+\.\d+)""").find(out)?.groupValues?.get(1)
}.getOrNull()
val npuArgs = if (File(hexagonTools, "Tools/bin/hexagon-clang").isFile && File(brainGgml, "CMakeLists.txt").isFile) listOf(
    "-DJAV_NPU=ON", "-DHEXAGON_SDK_ROOT=${hexagonSdk.absolutePath}", "-DHEXAGON_TOOLS_ROOT=${hexagonTools.absolutePath}",
    "-DJAV_HTP_OUT=${htpOut.absolutePath}", "-DJAV_GGML_DIR=${brainGgml.absolutePath}",
) else emptyList()

android {
    namespace = "jav.vpu.host"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        minSdk = 26
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static") + npuArgs } }
    }
    // NDK 29: what ggml's Hexagon (NPU) build is validated against (same as the brain).
    ndkVersion = "29.0.14206865"
    // The NPU half, copied out of the CMake build. The app must extract native libraries (useLegacyPackaging):
    // FastRPC opens libggml-htp-v73.so by path.
    sourceSets.getByName("main").jniLibs.directories.add(htpOut.parentFile.absolutePath)
    // libjavwhisper: whisper.cpp + JNI wrapper, same CMake project as the desktop build.
    externalNativeBuild { cmake {
        path = rootProject.file("native/CMakeLists.txt")
        if (npuArgs.isNotEmpty()) systemCmakeVersion?.let { version = it }
    } }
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

/** Must match DEFAULT_MODEL (English alone) and MULTILINGUAL_MODEL (any other spoken language) in VpuConfig.kt. */
val bundledModels = listOf("whisper/ggml-base.en-q8_0.bin", "whisper/ggml-base-q8_0.bin")
val stageModel by tasks.registering(Copy::class) {
    from(bundledModels.map { rootProject.file("models/$it") })
    into(layout.buildDirectory.dir("modelAssets/whisper"))
}
tasks.named("preBuild") { dependsOn(stageModel) }

// The NPU library is produced by the CMake build: merge it only after the native build ran.
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(tasks.matching { it.name.startsWith("buildCMake") })
}
