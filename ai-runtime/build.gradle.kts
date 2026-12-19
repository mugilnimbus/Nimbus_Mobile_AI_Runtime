plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.nimbus.ai.runtime"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.nimbus.ai.runtime"
        minSdk = 27
        targetSdk = 35
        versionCode = 27
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    // The Hexagon NPU loads its *Skel.so libraries from a real folder, so native libraries stay extracted.
    packaging.jniLibs.useLegacyPackaging = true
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":ai-contract"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")
    // Qualcomm GenieX: llama.cpp with Hexagon NPU kernels, for Gemma 4 text on Snapdragon (.spikes/genie).
    implementation("com.qualcomm.qti:geniex-android:0.13.0")
    // LiteRT-LM 0.16.1's published bytecode calls the SendChannel default-method
    // bridge emitted by coroutines 1.11.0. Its POM still declares 1.9.0, which
    // crashes at the end of every generation with NoSuchMethodError.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
