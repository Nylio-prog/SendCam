import java.net.URI
import java.util.zip.ZipInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.nylio.sendcam"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.nylio.sendcam"
        minSdk = 29
        targetSdk = 35
        versionCode = 13
        versionName = "0.13.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += "arm64-v8a" }
    }
    buildTypes {
        debug { applicationIdSuffix = ".dev" } // its own app and storage, so tests never touch real sessions
        release {
            // Personal app: signed with the local debug key.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.maxParallelForks = 2 }
    }
    androidResources { noCompress += listOf("task", "onnx") }
}

// The models are not in git. They are downloaded once, before the first build.
val downloadPoseModel by tasks.registering {
    val model = layout.projectDirectory.file("src/main/assets/pose_landmarker_full.task").asFile
    val url = "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task"
    onlyIf { !model.exists() }
    doLast {
        model.parentFile.mkdirs()
        URI(url).toURL().openStream().use { input -> model.outputStream().use { input.copyTo(it) } }
    }
}
val downloadRtmPose by tasks.registering {
    val model = layout.projectDirectory.file("src/main/assets/rtmpose_m_feet.onnx").asFile
    val url = "https://download.openmmlab.com/mmpose/v1/projects/rtmposev1/onnx_sdk/rtmpose-m_simcc-body7_pt-body7-halpe26_700e-256x192-4d3e73dd_20230605.zip"
    onlyIf { !model.exists() }
    doLast {
        model.parentFile.mkdirs()
        ZipInputStream(URI(url).toURL().openStream()).use { zip ->
            generateSequence { zip.nextEntry }.first { it.name.endsWith(".onnx") }
            model.outputStream().use { zip.copyTo(it) }
        }
    }
}
tasks.named("preBuild") { dependsOn(downloadPoseModel, downloadRtmPose) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-transformer:1.5.1")
    implementation("androidx.media3:media3-effect:1.5.1")
    implementation("com.google.mediapipe:tasks-vision:0.10.20")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0") // the same for the PC
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1") // runs storage and screens on the PC
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0") // older ones fail on Android 17
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
