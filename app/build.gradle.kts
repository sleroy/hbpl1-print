import javax.inject.Inject

plugins {
    id("com.android.application")
}

val ndkVer = "28.2.13676358"
val minSdkVer = 26

android {
    namespace = "io.github.sleroy.hbpl1print"
    compileSdk = 36
    ndkVersion = ndkVer

    defaultConfig {
        applicationId = "io.github.sleroy.hbpl1print"
        minSdk = minSdkVer
        // 36, not 37: API 37 enforces the runtime local-network permission.
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // Release key from the environment (see README); falls back to the
        // debug key so local release builds still work.
        create("release") {
            val ks = System.getenv("HBPL1_KEYSTORE")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("HBPL1_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("HBPL1_KEY_ALIAS") ?: "hbpl1"
                keyPassword = System.getenv("HBPL1_KEY_PASSWORD") ?: storePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = if (System.getenv("HBPL1_KEYSTORE") != null)
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // The encoder is an executable named lib*.so: it must be extracted
        // to nativeLibraryDir so it can be exec()'d.
        jniLibs.useLegacyPackaging = true
    }
}

kotlin {
    jvmToolchain(17)
}

/** Cross-compiles native/foo2hbpl1.c into an executable per Android ABI. */
abstract class BuildEncoderTask : DefaultTask() {
    @get:InputFile abstract val source: RegularFileProperty
    @get:InputFile abstract val script: RegularFileProperty
    @get:Internal abstract val ndkDir: DirectoryProperty
    @get:Input abstract val ndkVersion: Property<String>
    @get:Input abstract val minSdk: Property<Int>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val exec: ExecOperations

    @TaskAction fun build() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        exec.exec {
            commandLine(script.get().asFile.path, ndkDir.get().asFile.path,
                out.path, minSdk.get().toString())
        }
    }
}

val buildEncoder = tasks.register<BuildEncoderTask>("buildEncoder") {
    source.set(rootProject.file("native/foo2hbpl1.c"))
    script.set(rootProject.file("native/build-native.sh"))
    ndkDir.set(androidComponents.sdkComponents.ndkDirectory)
    ndkVersion.set(ndkVer)
    minSdk.set(minSdkVer)
    outputDir.set(layout.buildDirectory.dir("generated/encoder/jniLibs"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildEncoder, BuildEncoderTask::outputDir)
    }
}

// Host build of the same encoder source, used by the JVM unit tests.
val hostEncoder = layout.buildDirectory.file("host/foo2hbpl1")
val buildHostEncoder = tasks.register<Exec>("buildHostEncoder") {
    description = "Builds native/foo2hbpl1.c for the host (unit tests)"
    val src = rootProject.file("native/foo2hbpl1.c")
    val out = hostEncoder.get().asFile
    inputs.file(src)
    outputs.file(out)
    doFirst { out.parentFile.mkdirs() }
    commandLine("cc", "-std=gnu17", "-O2", "-Wall", "-o", out.path, src.path)
}

tasks.withType<Test>().configureEach {
    dependsOn(buildHostEncoder)
    systemProperty("hbpl1.hostEncoder", hostEncoder.get().asFile.path)
}

dependencies {
    implementation("androidx.core:core:1.17.0")   // FileProvider for sharing the diagnostic log
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
