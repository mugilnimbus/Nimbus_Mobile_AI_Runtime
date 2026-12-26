plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// A small client app. It shows how to use the SDK, and the phone tests drive it.
val dev = providers.gradleProperty("dev").isPresent

android {
    namespace = "com.nimbus.ai.sample"
    compileSdk = 35

    defaultConfig {
        // -PsecondSample makes the same app under another name, to test two client apps together.
        applicationId = "com.nimbus.ai.sample" + if (providers.gradleProperty("secondSample").isPresent) "2" else ""
        minSdk = 35
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("boolean", "USE_DEV", "$dev")
        // For a sample with another key than Nimbus AI Dev: the certificate of Nimbus AI Dev.
        buildConfigField("String", "DEV_CERTIFICATE", "\"${providers.gradleProperty("devCertificate").getOrElse("")}\"")
    }
    buildFeatures { buildConfig = true }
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
    implementation(project(":sdk"))
}
