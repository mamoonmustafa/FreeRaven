// Image generation with Jeveration (arXiv 2611.24738): one backbone pass on llama.cpp (:inference:llm), then the
// image head, CLIP text tower and TA-TiTok decoder on ONNX Runtime. The pipeline math is plain Kotlin so it is
// unit-tested on the PC against reference values.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.freeraven.imagegen"
}

// Both ONNX Runtime artifacts contain the ai.onnxruntime classes. Unit tests must
// only see the desktop jar, whose natives load on the build machine.
configurations.matching { it.name.contains("UnitTest") }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

dependencies {
    api(project(":inference:llm"))
    api(project(":core:data"))
    implementation(project(":core:model"))
    implementation(libs.onnxruntime.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.onnxruntime.jvm)
}
