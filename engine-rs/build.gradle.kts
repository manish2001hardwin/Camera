import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.aethercam.engine"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    ndkVersion = libs.versions.ndk.get()
    defaultConfig {
        minSdk = 29
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.json)
}

/** Builds the Rust library for every ABI with cargo-ndk. */
abstract class CargoNdkTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal abstract val workspace: DirectoryProperty
    @get:Internal abstract val ndkDir: DirectoryProperty
    @get:Input abstract val abis: ListProperty<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val execOperations: ExecOperations

    @TaskAction
    fun build() {
        val command = buildList {
            add("cargo")
            add("ndk")
            abis.get().forEach { add("-t"); add(it) }
            add("-P"); add("29")
            add("-o"); add(outputDir.get().asFile.absolutePath)
            add("build"); add("--release"); add("--locked")
            add("-p"); add("aether-jni")
        }
        execOperations.exec {
            workingDir = workspace.get().asFile
            environment("ANDROID_NDK_HOME", ndkDir.get().asFile.absolutePath)
            commandLine(command)
        }
    }
}

androidComponents {
    onVariants { variant ->
        val suffix = variant.name.replaceFirstChar { it.uppercase() }
        val cargo = tasks.register<CargoNdkTask>("cargoNdk$suffix") {
            sources.from(fileTree("rust") { exclude("target/**") })
            workspace.set(layout.projectDirectory.dir("rust"))
            ndkDir.set(androidComponents.sdkComponents.ndkDirectory)
            abis.set(listOf("arm64-v8a", "armeabi-v7a", "x86_64"))
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(cargo, CargoNdkTask::outputDir)
    }
}
