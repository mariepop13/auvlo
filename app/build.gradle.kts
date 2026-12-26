import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins { id("com.android.application") }

val localImageEmulator = providers.gradleProperty("localImageEmulator").map { it == "true" }.orElse(false)
val localImageNative = layout.buildDirectory.dir("generated/localImageNative")
val liteRtCArchive = providers.environmentVariable("AUVLO_LITERT_C_ARCHIVE").orElse(
    "${System.getProperty("user.home")}/.cache/auvlo-litert-c/0.21.0/litert_lm_c_api-1.2.0.zip"
)

android {
    namespace = "io.github.mariepop13.auvlo"
    compileSdk = 37
    // F-Droid requires the APK signature block to omit Play dependency metadata.
    dependenciesInfo { includeInApk = false }
    // Package native libraries unchanged so builds match with or without the NDK.
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
    defaultConfig {
        applicationId = "io.github.mariepop13.auvlo"
        minSdk = 33
        targetSdk = 37
        versionCode = 29
        versionName = "1.0.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets.named("main") {
        java.directories.add("../kernel/service/src")
        kotlin.directories.add("../kernel/service/src")
        assets.directories.add("../kernel/runtime")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            applicationIdSuffix = ".debug"
            if (localImageEmulator.get()) {
                ndk { abiFilters += "x86_64" }
            }
        }
        create("memoryPreview") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".memorypreview"
            isDebuggable = true
            matchingFallbacks += "debug"
        }
    }
}

dependencies {
    implementation("androidx.activity:activity:1.13.0")
    implementation("androidx.browser:browser:1.10.0")
    implementation("io.github.dokar3:quickjs-kt-android:1.0.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}


abstract class BuildLocalImageBridge @Inject constructor(
    private val commands: ExecOperations,
    private val files: FileSystemOperations,
) : DefaultTask() {
    @get:InputFile abstract val archive: RegularFileProperty
    @get:InputFile abstract val script: RegularFileProperty
    @get:InputFile abstract val source: RegularFileProperty
    @get:Input abstract val emulator: Property<Boolean>
    @get:Internal abstract val sdk: DirectoryProperty
    @get:OutputDirectory abstract val jniOutput: DirectoryProperty
    @get:OutputDirectory abstract val assetsOutput: DirectoryProperty

    @TaskAction
    fun buildBridge() {
        files.delete { delete(jniOutput, assetsOutput) }
        commands.exec {
            commandLine("bash", script.get().asFile.absolutePath, archive.get().asFile.absolutePath,
                sdk.get().asFile.absolutePath, source.get().asFile.absolutePath,
                jniOutput.get().asFile.parentFile.absolutePath, emulator.get().toString())
        }
    }
}

val buildLocalImageBridge = tasks.register<BuildLocalImageBridge>("buildLocalImageBridge") {
    script.set(rootProject.layout.projectDirectory.file("scripts/prepare-local-image-runtime.sh"))
    source.set(layout.projectDirectory.file("src/debug/cpp/local_image_native.cpp"))
    archive.set(layout.file(liteRtCArchive.map(::file)))
    sdk.set(androidComponents.sdkComponents.sdkDirectory)
    emulator.set(localImageEmulator)
    jniOutput.set(localImageNative.map { it.dir("jni") })
    assetsOutput.set(localImageNative.map { it.dir("assets") })
}

androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildLocalImageBridge, BuildLocalImageBridge::jniOutput)
    variant.sources.assets?.addGeneratedSourceDirectory(buildLocalImageBridge, BuildLocalImageBridge::assetsOutput)
}
