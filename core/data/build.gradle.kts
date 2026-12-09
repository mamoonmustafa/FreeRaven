plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.room)
}

android {
    namespace = "app.freeraven.core.data"
    testOptions { unitTests.isIncludeAndroidResources = true }
    // MigrationTestHelper reads the exported schemas as test assets.
    sourceSets.getByName("test").assets.srcDir("$projectDir/schemas")
}

room {
    // Exported schemas are the baseline for future migrations. Commit them.
    schemaDirectory("$projectDir/schemas")
}

// Robolectric normally downloads its Android runtime jar (~150 MB) itself and
// times out on slow connections. Let Gradle fetch and cache it instead, and run
// Robolectric offline against that copy. The version must match what this
// Robolectric release expects for the SDK in @Config (sdk = 35).
val robolectricRuntime: Configuration by configurations.creating
val prepareRobolectric = tasks.register<Copy>("prepareRobolectricRuntime") {
    from(robolectricRuntime)
    into(layout.buildDirectory.dir("robolectric-runtime"))
}
tasks.withType<Test>().configureEach {
    dependsOn(prepareRobolectric)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric-runtime").get().asFile.absolutePath)
}

dependencies {
    robolectricRuntime("org.robolectric:android-all-instrumented:${libs.versions.robolectricAndroidAll.get()}")

    api(libs.room.runtime)
    api(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    api(libs.androidx.datastore.preferences)
    api(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.room.testing)
}
