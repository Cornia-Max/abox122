import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The voice models are not stored in git. They are fetched from a pinned revision and checked by SHA-256.
val modelBase = "https://huggingface.co/kiarina/MeanVC2-ONNX/resolve/2db97430c6e315a819daa30e255e14615205a3d1/"
val modelSums = mapOf(
    "fbank.onnx" to "ecbe193170abe98a8c0ba9299e8fe21b418145aca924e351c667b9257c3e28c8",
    "asr.int8.onnx" to "553869e3159af4497582072e66f09c16032a3b98ac2bad5c195b7443627616be",
    "dit.int8.onnx" to "52ac682ed1790b196333d1dbf99fa2806b6c52076c85e438c9dede968572675a",
    "vocos.int8.onnx" to "a0dbd4c83708f6e787ceebf1c1b0833398dbdea6af770887d27b19119bba2e16",
    "gtm.onnx" to "f03ff1e9da3c373445f7518fa36fc99980fe4326447235fa89ea1923f57ee224",
)
val fetchModels by tasks.registering {
    val dir = layout.projectDirectory.dir("src/main/assets/models").asFile
    outputs.dir(dir)
    doLast {
        fun sum(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        dir.mkdirs()
        modelSums.forEach { (name, sha) ->
            val f = File(dir, name)
            if (!f.exists() || sum(f) != sha) {
                logger.lifecycle("Fetching $name")
                URI(modelBase + name).toURL().openStream().use { i -> f.outputStream().use { i.copyTo(it) } }
                check(sum(f) == sha) { "Checksum mismatch for $name" }
            }
        }
    }
}
tasks.named("preBuild") { dependsOn(fetchModels) }

// The code in src/guest is copied into other apps, so it is compiled on its own and travels as one small dex file.
abstract class GuestDex @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles abstract val classes: ConfigurableFileCollection
    @get:InputFile abstract val d8: RegularFileProperty
    @get:InputFile abstract val platform: RegularFileProperty
    @get:OutputDirectory abstract val out: DirectoryProperty
    @TaskAction fun run() {
        val dir = out.get().asFile
        exec.javaexec { classpath(d8); mainClass.set("com.android.tools.r8.D8"); args("--release", "--min-api", "26", "--lib", platform.get().asFile.path, "--output", dir.path); args(classes.asFileTree.filter { it.extension == "class" }.map { it.path }) }
        File(dir, "classes.dex").renameTo(File(dir, "guest.dex"))
    }
}
val sdk = androidComponents.sdkComponents.sdkDirectory
val guestClasses by tasks.registering(JavaCompile::class) {
    source("src/guest/java"); classpath = files(sdk.map { it.file("platforms/android-36/android.jar") })
    destinationDirectory = layout.buildDirectory.dir("guest/classes"); sourceCompatibility = "17"; targetCompatibility = "17"
}
val guestDex by tasks.registering(GuestDex::class) {
    classes.from(guestClasses.flatMap { it.destinationDirectory })
    d8 = sdk.map { it.file("build-tools/36.0.0/lib/d8.jar") }; platform = sdk.map { it.file("platforms/android-36/android.jar") }
}
androidComponents { onVariants { it.sources.assets?.addGeneratedSourceDirectory(guestDex, GuestDex::out) } }

android {
    namespace = "app.undertone"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.undertone.voice"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "1.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        create("release") {
            val ks = rootProject.file("undertone.keystore")
            if (ks.exists()) { storeFile = ks; storePassword = "undertone"; keyAlias = "undertone"; keyPassword = "undertone" }
        }
    }
    buildTypes {
        debug { ndk { abiFilters += listOf("arm64-v8a", "x86_64") } }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            ndk { abiFilters += providers.gradleProperty("abi").getOrElse("arm64-v8a") } // -Pabi=x86_64 to try the release build on an emulator
            if (rootProject.file("undertone.keystore").exists()) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging { jniLibs { useLegacyPackaging = true }; resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
    testOptions { unitTests { isReturnDefaultValues = true; isIncludeAndroidResources = true } }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2025.12.01")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("com.android.tools.smali:smali-dexlib2:3.0.9") // rewrites the classes that read the microphone
    implementation("com.android.tools.build:apksig:8.13.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    testImplementation("org.json:json:20240303")
    // Draws the real screens on a desktop, for docs/screens and layout checks.
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.52.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.52.0")
    testImplementation(bom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
