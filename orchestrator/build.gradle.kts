plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.freeraven.orchestrator"
}

dependencies {
    api(project(":core:data"))
    api(project(":core:model"))
    api(project(":inference:llm"))
    api(project(":inference:cloud"))
    api(project(":web"))
    api(project(":imagegen")) // image_generate tool, emergency stop
    implementation(project(":security")) // MCP access tokens
    implementation(libs.okhttp) // MCP client
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
