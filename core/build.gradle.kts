plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)

    jvm()

    android {
        namespace = "jav.vpu.core"
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 26
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.coroutines.core)
            api(libs.serialization.json)
            implementation(libs.ktor.server.core)
            implementation(libs.ktor.server.cio)
            implementation(libs.ktor.server.websockets)
            implementation(libs.ktor.server.content.negotiation)
            implementation(libs.ktor.serialization.json)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.cio)
            implementation(libs.ktor.client.websockets)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
        // The JNI binding (libjavwhisper) has the same Java signature on desktop and Android,
        // so it lives in one folder compiled into both targets.
        jvmMain { kotlin.srcDir("src/whisperShared/kotlin") }
        getByName("androidMain") { kotlin.srcDir("src/whisperShared/kotlin") }
    }
}
