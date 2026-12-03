plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("maven-publish")
}

group = "com.nimbus.mobile"
version = "1.0.0"

android {
    namespace = "com.nimbus.ai.contract"
    compileSdk = 35

    defaultConfig { minSdk = 26 }
    buildFeatures { aidl = true }
    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                artifactId = "nimbus-ai-contract"
            }
        }
        repositories {
            maven {
                name = "NimbusContract"
                url = uri(
                    providers.gradleProperty("nimbusContractRepository").orNull
                        ?: System.getenv("NIMBUS_CONTRACT_REPOSITORY")
                        ?: file("../../.packages").absolutePath
                )
                require(url.scheme == "file") { "NimbusContract must be a local folder; no registry credentials are needed." }
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
