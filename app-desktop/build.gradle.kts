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
val nativeOut = layout.buildDirectory.dir("native")
val jdkHome = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    .map { it.metadata.installationPath.asFile.absolutePath }

val cmakeConfigure by tasks.registering(Exec::class) {
    group = "native"
    inputs.file(nativeSrc.resolve("CMakeLists.txt"))
    outputs.file(nativeOut.map { it.file("CMakeCache.txt") })
    environment("JAVA_HOME", jdkHome.get())
    commandLine("cmake", "-S", nativeSrc.absolutePath, "-B", nativeOut.get().asFile.absolutePath, "-DCMAKE_BUILD_TYPE=Release")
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
