plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.freeraven.security"
}

dependencies {
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
}
