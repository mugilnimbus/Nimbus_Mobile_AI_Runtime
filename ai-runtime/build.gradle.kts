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
        minSdk = 35
        targetSdk = 35
        versionCode = 35
        versionName = "2.0.0-beta.1"
        // No phone with Android 15 needs another processor type, and the models run only on this one.
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["appLabel"] = "Nimbus AI"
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
            // Leaves out unused code, mostly icons. Names stay, so a crash report can be read: proguard-rules.pro.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // The dev app: `assembleDebug -Pdev`. It installs beside the release app, with its own data and models.
        // `assembleRelease -Pdev` is the same app with the shrunk code of a release.
        if (providers.gradleProperty("dev").isPresent) configureEach {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
            manifestPlaceholders["appLabel"] = "Nimbus AI Dev"
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // Lint in this Android Gradle Plugin crashes on this Kotlin version ("KaCallableMemberCall, but interface
    // was expected"), on every commit, so the release build skips lint's release check. Upgrading the plugin
    // brings lint back.
    lint { checkReleaseBuilds = false }

    buildFeatures { compose = true; buildConfig = true; aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    // Compressed native libraries make the download much smaller.
    packaging.jniLibs.useLegacyPackaging = true
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// It helps only with renamed code, and its tool cannot read the Java 25 class files of LiteRT-LM.
composeCompiler { includeComposeMappingFile = false }

dependencies {
    implementation(project(":ai-contract"))
    implementation(project(":sdk"))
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
    // LiteRT-LM 0.16.1's published bytecode calls the SendChannel default-method
    // bridge emitted by coroutines 1.11.0. Its POM still declares 1.9.0, which
    // crashes at the end of every generation with NoSuchMethodError.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
