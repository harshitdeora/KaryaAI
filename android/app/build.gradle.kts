import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.compose)
    alias(libs.plugins.serialization)
}

// Optional, in the git-ignored local.properties. Both can also be changed inside the app.
val local = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}

// The model that searches photos on the phone. It is too big for the repo (205 MB), so the first build downloads it once,
// from a fixed version, and checks that it is the right file. SigLIP by Google, Apache 2.0, converted by Xenova.
val photoModel = rootProject.layout.projectDirectory.dir("photo-model").asFile
val downloadPhotoModel = tasks.register("downloadPhotoModel") {
    val folder = photoModel
    val source = "https://huggingface.co/Xenova/siglip-base-patch16-224/resolve/4649052661e53c7000355844105f8a1792088239"
    val files = mapOf(
        "onnx/vision_model_int8.onnx" to "6d00762fcb4aef9bdee1b886fcccc7df466f9eae321e180f97d88e24fa13ac72",
        "onnx/text_model_int8.onnx" to "9cb5102160e2a2b90c0a999ed6c2b4090865c9d5aa08f09cd10993ad9b38bd5f",
        "tokenizer.json" to "4a17c975210be5ab4c36b47d8dae4eefb866dbfb1e676e394aad85dc30a3ae08",
    )
    outputs.dir(folder)
    outputs.cacheIf { false }
    doLast {
        for ((path, wanted) in files) {
            val file = folder.resolve(path.substringAfterLast('/'))
            if (file.exists()) continue
            logger.lifecycle("Downloading ${file.name} for photo search")
            val part = folder.resolve("${file.name}.part")
            val digest = MessageDigest.getInstance("SHA-256")
            URI("$source/$path").toURL().openStream().use { input ->
                part.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                    }
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == wanted) { "${file.name} is not the expected file. Delete android/photo-model and build again." }
            check(part.renameTo(file)) { "could not save ${file.name}" }
        }
    }
}
tasks.named("preBuild") { dependsOn(downloadPhotoModel) }

android {
    namespace = "app.karyaai"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.karyaai"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        buildConfigField("String", "SERVER", "\"${local.getProperty("karya.server", "http://127.0.0.1:8000")}\"")
        buildConfigField("String", "TOKEN", "\"${local.getProperty("karya.token", "")}\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Installed directly, not from a store, so the debug key is enough for now.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // One app file per kind of processor. The library that runs the model is large.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    sourceSets.named("main") { assets.directories.add(photoModel.path) }

    androidResources {
        noCompress += "onnx" // so that the app can read it in place
        localeFilters += listOf("en", "hi", "bn", "gu", "kn", "ml", "mr", "or", "pa", "ta", "te", "hi-rXM", "mr-rXM", "gu-rXM", "pa-rXM") // XM: as a man
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(libs.savedstate)
    implementation(libs.coroutines)
    implementation(libs.serialization)
    implementation(libs.okhttp)
    implementation(libs.onnxruntime)
    implementation(libs.mlkit.text)
    implementation(libs.mlkit.code)
    testImplementation(libs.junit)
}
