import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

// Release signing comes from the environment only. Without it the build is unsigned.
val keystorePath: String? = System.getenv("AETHER_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }

android {
    namespace = "com.aethercam.camera"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "com.aethercam.camera"
        minSdk = 29
        targetSdk = 36
        versionCode = System.getenv("AETHER_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = "1.0.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("AETHER_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("AETHER_KEY_ALIAS")
                keyPassword = System.getenv("AETHER_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures { compose = true }

    sourceSets {
        getByName("main") { assets.srcDir(rootProject.file("assets")) }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":camera"))
    implementation(project(":coach"))
    implementation(project(":device-profile"))
    implementation(project(":gallery"))
    implementation(project(":render-gl"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.camera.compose)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
}

// A release without its model, or with a different one, must not build.
val verifyModels by tasks.registering {
    val manifest = rootProject.file("tools/models.tsv")
    val folder = rootProject.file("assets/models")
    doLast {
        manifest.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
            val (name, expected) = line.split("\t")
            val file = folder.resolve(name)
            check(file.isFile) { "Missing model $name. Run tools/fetch_models.sh first." }
            val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            val actual = digest.joinToString("") { "%02x".format(it) }
            check(actual == expected) { "Model $name does not match its pinned SHA-256." }
        }
    }
}
// AGP creates preBuild after this script runs, so match it lazily.
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(verifyModels) }
