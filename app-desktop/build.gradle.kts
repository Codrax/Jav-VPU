import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":core"))
    implementation(project(":debug-ui"))
    implementation(compose.desktop.currentOs)
    implementation(libs.coroutines.swing)
    runtimeOnly("org.slf4j:slf4j-nop:2.0.17")
}

// ---- libjavwhisper for this machine (whisper.cpp + JNI wrapper, CMake + host compiler) -----------------
val nativeSrc = rootProject.file("native")
val brainGgml = rootProject.file("../Jav-Brain/native/llama.cpp/ggml")
val nativeOut = layout.buildDirectory.dir("native")
val jdkHome = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    .map { it.metadata.installationPath.asFile.absolutePath }

val cmakeConfigure by tasks.registering(Exec::class) {
    group = "native"
    inputs.file(nativeSrc.resolve("CMakeLists.txt"))
    inputs.property("cpuOnly", providers.gradleProperty("jav.cpu").orElse("false"))
    outputs.file(nativeOut.map { it.file("CMakeCache.txt") })
    environment("JAVA_HOME", jdkHome.get())
    // GPU (Vulkan) when the headers and the shader compiler are installed; -Pjav.cpu=true forces a CPU-only build.
    val vulkan = providers.gradleProperty("jav.cpu").orNull != "true" &&
        (File("/usr/include/vulkan/vulkan.h").isFile || System.getenv("VULKAN_SDK") != null) &&
        System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, "glslc").canExecute() || File(it, "glslc.exe").isFile }
    commandLine("cmake", "-S", nativeSrc.absolutePath, "-B", nativeOut.get().asFile.absolutePath, "-DCMAKE_BUILD_TYPE=Release", "-DJAV_VULKAN=${if (vulkan) "ON" else "OFF"}",
        // whisper.cpp's own ggml wants SPIRV-Headers for Vulkan; the brain's llama.cpp ggml doesn't, and it's the one
        // the phone build already uses (JAV_GGML_DIR).
        *(if (vulkan && brainGgml.resolve("CMakeLists.txt").isFile) arrayOf("-DJAV_GGML_DIR=${brainGgml.absolutePath}") else emptyArray()))
}

val buildNative by tasks.registering(Exec::class) {
    group = "native"
    description = "Builds libjavwhisper for the desktop JVM"
    dependsOn(cmakeConfigure)
    inputs.dir(nativeSrc.resolve("jni"))
    inputs.file(nativeSrc.resolve("CMakeLists.txt"))
    outputs.dir(nativeOut)
    val jobs = Runtime.getRuntime().availableProcessors()
    commandLine("cmake", "--build", nativeOut.get().asFile.absolutePath, "--target", "javwhisper", "-j", "$jobs")
}

val libPath = nativeOut.map { it.asFile.absolutePath }

compose.desktop {
    application {
        mainClass = "jav.vpu.desktop.MainKt"
        args += listOf("--models", rootProject.file("models").absolutePath)
        jvmArgs += listOf("-Djava.library.path=${libPath.get()}")
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Msi)
            packageName = "jav-vpu"
            packageVersion = "0.1.0"
        }
    }
}

tasks.matching { it.name == "run" }.configureEach { dependsOn(buildNative) }

// Same as `run`, but with the realtime debug window.
tasks.register<JavaExec>("runDebug") {
    group = "application"
    description = "Run the VPU with the debug UI"
    dependsOn("jar", buildNative)
    mainClass.set("jav.vpu.desktop.MainKt")
    classpath = sourceSets["main"].runtimeClasspath
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    jvmArgs("-Djava.library.path=${libPath.get()}")
    args("--models", rootProject.file("models").absolutePath, "--debug-ui")
    workingDir = rootProject.projectDir
}

// Prints the runtime classpath, for running with plain `java` (scripts, tests). Also builds the native lib.
tasks.register("printClasspath") {
    val cp = sourceSets["main"].runtimeClasspath
    val jar = tasks.named<Jar>("jar").flatMap { it.archiveFile }
    dependsOn("jar", buildNative)
    doLast { println((listOf(jar.get().asFile) + cp.files).joinToString(":")) }
}
