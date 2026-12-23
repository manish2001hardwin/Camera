plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.aethercam.cameracore"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":device-profile"))
    api(project(":render-gl"))
    api(project(":engine-rs"))
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
}
