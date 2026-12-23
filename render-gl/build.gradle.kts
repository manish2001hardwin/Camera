plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.aethercam.render"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(libs.camera.core)
    testImplementation(libs.junit)
}
