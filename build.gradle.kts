import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import java.util.Properties

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    // Declaring a Kotlin plugin here also pins the Kotlin version that AGP's
    // built-in Kotlin support uses (AGP 9 aligns to it).
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.room) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// Build outputs can be moved off the source tree (for example out of OneDrive,
// which otherwise syncs tens of thousands of build files and can hit Windows
// path limits in the native build). Set `freeraven.buildRoot=<dir>` in
// local.properties to enable it.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val buildRoot: String? = localProps.getProperty("freeraven.buildRoot")

val sdkCompile = libs.versions.compileSdk.get().toInt()
val sdkCompileMinor = libs.versions.compileSdkMinor.get().toInt()
val sdkTarget = libs.versions.targetSdk.get().toInt()
val sdkMin = libs.versions.minSdk.get().toInt()

subprojects {
    if (buildRoot != null) {
        layout.buildDirectory.set(file("$buildRoot/${path.removePrefix(":").replace(':', '/')}"))
    }

    // Shared Android settings, so each module only declares what is specific to it.
    plugins.withId("com.android.library") {
        extensions.configure<LibraryExtension> {
            compileSdk = sdkCompile
            compileSdkMinor = sdkCompileMinor
            defaultConfig { minSdk = sdkMin }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
        }
    }
    plugins.withId("com.android.application") {
        extensions.configure<ApplicationExtension> {
            compileSdk = sdkCompile
            compileSdkMinor = sdkCompileMinor
            defaultConfig {
                minSdk = sdkMin
                targetSdk = sdkTarget
            }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
        }
    }
}
