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
        versionCode = 33
        versionName = "1.2.1-beta.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["appLabel"] = "Nimbus AI"
        manifestPlaceholders["inferencePermission"] = "com.nimbus.ai.permission.USE_INFERENCE"
        buildConfigField("int", "ENDPOINT_PORT", "8765")
        buildConfigField("String", "ENDPOINT_SOCKET", "\"nimbus-runtime\"")
    }

    // Release signing comes from the environment, so the key never enters git. The release workflow
    // sets these from GitHub secrets; on this computer, set them in the shell to build a signed APK.
    val releaseKeystore = System.getenv("NIMBUS_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
    signingConfigs {
        if (releaseKeystore != null) create("release") {
            storeFile = file(releaseKeystore)
            storePassword = System.getenv("NIMBUS_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("NIMBUS_KEY_ALIAS")
            keyPassword = System.getenv("NIMBUS_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
        }
        // The dev app: `assembleDebug -Pdev`. It installs beside the release app, with its own data, models and port.
        if (providers.gradleProperty("dev").isPresent) debug {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
            manifestPlaceholders["appLabel"] = "Nimbus AI Dev"
            manifestPlaceholders["inferencePermission"] = "com.nimbus.ai.permission.USE_INFERENCE.dev"
            buildConfigField("int", "ENDPOINT_PORT", "8766")
            buildConfigField("String", "ENDPOINT_SOCKET", "\"nimbus-runtime-dev\"")
        }
    }

    // Lint in this Android Gradle Plugin crashes on this Kotlin version ("KaCallableMemberCall, but interface
    // was expected"), on every commit, so the release build skips lint's release check. Upgrading the plugin
    // brings lint back.
    lint { checkReleaseBuilds = false }

    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    // The Hexagon NPU loads its *Skel.so libraries from a real folder, so native libraries stay extracted.
    packaging.jniLibs.useLegacyPackaging = true
    // GenieX also ships Qualcomm's QNN libraries, about half of the APK. Only its QAIRT plugin uses them, and
    // Nimbus AI runs GenieX with llama.cpp (.spikes/no-qnn), so both stay out.
    packaging.jniLibs.excludes += listOf(
        "**/libQnn*.so", "**/libgeniex_plugin_qairt.so", "**/libPlatformValidatorShared.so",
        "**/libhta_hexagon*.so", "**/libcalculator.so", "**/libCalculator_skel.so"
    )
    // The Nimbus NPU engine, made by native/build.sh. Without it the app uses GenieX for the NPU.
    sourceSets["main"].jniLibs.srcDir("native/out")
    // This one is code for the NPU; Android's strip tool cannot read it.
    packaging.jniLibs.keepDebugSymbols += "**/libnimbus-htp-*.so"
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
