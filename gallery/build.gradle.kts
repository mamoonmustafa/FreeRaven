// Gallery search: photo index, image-text embeddings (ONNX Runtime), text in images (ML Kit).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.freeraven.gallery"
}

// Both ONNX Runtime artifacts contain the ai.onnxruntime classes. Unit tests must
// only see the desktop jar, whose natives load on the build machine.
configurations.matching { it.name.contains("UnitTest") }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

dependencies {
    api(project(":core:data"))
    implementation(project(":core:model"))
    implementation(libs.onnxruntime.android)
    // Text recognition with the Latin model bundled in the APK, so it works offline.
    implementation(libs.mlkit.text.recognition)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.onnxruntime.jvm)
}
