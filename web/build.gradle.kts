plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.freeraven.web"
}

dependencies {
    implementation(project(":core:model")) // shared OkHttpClient
    implementation(project(":core:data")) // DataStore<Preferences>
    implementation(project(":security")) // SecretStore
    implementation(project(":inference:cloud")) // EndpointPolicy

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    // HTML parsing for the built-in search and the page reader.
    implementation(libs.jsoup)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
