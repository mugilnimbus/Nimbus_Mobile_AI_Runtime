plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.nimbus.ai.bench"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.nimbus.ai.bench"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        manifestPlaceholders["runtimePackage"] = "com.nimbus.ai.runtime"
        manifestPlaceholders["inferencePermission"] = "com.nimbus.ai.permission.USE_INFERENCE"
        manifestPlaceholders["appLabel"] = "Nimbus Bench"
        buildConfigField("String", "RUNTIME", "\"com.nimbus.ai.runtime\"")
    }
    buildFeatures { buildConfig = true }
    // `-Pdev`: the test client of Nimbus AI Dev. It installs beside the normal bench app.
    if (providers.gradleProperty("dev").isPresent) buildTypes {
        debug {
            applicationIdSuffix = ".dev"
            manifestPlaceholders["runtimePackage"] = "com.nimbus.ai.runtime.dev"
            manifestPlaceholders["inferencePermission"] = "com.nimbus.ai.permission.USE_INFERENCE.dev"
            manifestPlaceholders["appLabel"] = "Nimbus Bench Dev"
            buildConfigField("String", "RUNTIME", "\"com.nimbus.ai.runtime.dev\"")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":ai-contract"))
}
