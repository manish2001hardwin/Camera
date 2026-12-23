plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.aethercam.coach"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(libs.camera.core)
    implementation(libs.mediapipe.tasks.vision)
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
