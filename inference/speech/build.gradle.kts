// Phase 5 speech module: whisper.cpp (static, one JNI library), Silero VAD (ONNX Runtime), Android TTS.
import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.freeraven.inference.speech"
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DANDROID_STL=c++_shared",
                )
                // Only the JNI library (and the static whisper/ggml it links).
                targets += "freeraven_speech"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }

    // Keep the native build tree outside OneDrive (see root build.gradle.kts).
    val localProps = Properties().apply {
        val f = rootProject.file("local.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    localProps.getProperty("freeraven.buildRoot")?.let { root ->
        externalNativeBuild.cmake.buildStagingDirectory = file("$root/cxx/speech")
    }
}

// Both ONNX Runtime artifacts contain the ai.onnxruntime classes. Unit tests must
// only see the desktop jar, whose natives load on the build machine.
configurations.matching { it.name.contains("UnitTest") }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

dependencies {
    implementation(project(":core:data")) // AppLog
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    api(libs.kotlinx.coroutines.android)
    // ONNX Runtime for Silero VAD; the desktop build runs the VAD unit test on the JVM.
    implementation(libs.onnxruntime.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.onnxruntime.jvm)
}
