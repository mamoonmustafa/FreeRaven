// Shizuku: system toggles and app management as the shell user, after approval.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.freeraven.shell"
    buildFeatures { aidl = true }
    defaultConfig { consumerProguardFiles("consumer-rules.pro") }
}

dependencies {
    implementation(libs.shizuku.api)
    // Declared too: the provider only depends on the API at runtime scope.
    implementation(libs.shizuku.provider)
    implementation(libs.androidx.core.ktx)
    implementation(project(":core:data")) // AppLog
    api(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
}
