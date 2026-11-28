plugins {
    id("com.android.application") version "8.5.2"
    id("org.jetbrains.kotlin.android") version "1.9.24"
}
android {
    namespace = "com.example.fcam"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.example.fcam"
        minSdk = 29
        targetSdk = 34
        versionCode = 3
        versionName = "3.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    val v = "1.3.4"
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.camera:camera-core:$v")
    implementation("androidx.camera:camera-camera2:$v")
    implementation("androidx.camera:camera-lifecycle:$v")
    implementation("androidx.camera:camera-view:$v")
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
}
