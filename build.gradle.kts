// AGP 9 has built-in Kotlin. Declaring the Compose compiler at this version
// also moves the Kotlin Gradle plugin to the same version.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.ksp) apply false
}
