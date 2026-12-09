plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.freeraven"
    // Same NDK as :inference:llm; packaging uses it to strip debug info from the .so files.
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "app.freeraven"
        versionCode = 20
        versionName = "0.9.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    buildFeatures { compose = true }

    packaging {
        // Extract .so files at install: ggml loads its CPU-variant backends
        // with dlopen() from nativeLibraryDir, which is empty otherwise.
        jniLibs.useLegacyPackaging = true
        // :inference:llm and :inference:speech both ship the NDK's C++ runtime
        // (same NDK version), so keep one copy.
        jniLibs.pickFirsts += "**/libc++_shared.so"
        // ARMv9 SVE2/SME CPU builds of ggml crashed on the Snapdragon 8 Gen 3 and are slower on
        // phone cores; FreeRaven loads armv8.6 (or older) explicitly, so these are never used.
        jniLibs.excludes += "**/libggml-cpu-android_armv9*.so"
    }
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:data"))
    implementation(project(":inference:llm"))
    implementation(project(":inference:cloud"))
    implementation(project(":core:model"))
    implementation(project(":orchestrator"))
    implementation(project(":capabilities"))
    implementation(project(":gallery"))
    implementation(project(":shell"))
    implementation(project(":voice"))
    implementation(project(":security"))
    implementation(project(":freebird"))
    implementation(project(":inference:speech"))
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.viewmodel.compose)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
}
