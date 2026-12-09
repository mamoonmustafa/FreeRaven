// Voice: push-to-talk, reading replies aloud, later the call screen and wake word.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.freeraven.voice"
}

dependencies {
    api(project(":inference:speech"))
    implementation(project(":core:model"))
    implementation(project(":core:data"))
    api(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
