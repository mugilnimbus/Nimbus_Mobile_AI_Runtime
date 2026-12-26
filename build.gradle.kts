// LiteRT-LM 0.20 and later ship Java 25 class files; the R8 inside AGP 8.7 cannot read them.
buildscript {
    repositories { google() }
    dependencies { classpath("com.android.tools:r8:9.5.39") }
}

plugins {
    id("com.android.application") version "8.7.3" apply false
    id("com.android.library") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.3.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.0" apply false
}

/** The version of the contract, the SDK and its test double. It is the version of Nimbus AI that they came with. */
val sdkVersion = Regex("versionName = \"([^\"]+)\"").find(file("ai-runtime/build.gradle.kts").readText())!!.groupValues[1]
val published = mapOf("ai-contract" to "nimbus-ai-contract", "sdk" to "nimbus-ai-sdk", "sdk-testing" to "nimbus-ai-sdk-testing")
val sdkRepository = layout.buildDirectory.dir("sdk/maven")

// The three libraries for client apps go into one folder that works as a Maven repository.
subprojects.filter { it.name in published }.forEach { module ->
    module.group = "com.nimbus.mobile"
    module.version = sdkVersion
    module.pluginManager.withPlugin("com.android.library") {
        module.pluginManager.apply("maven-publish")
        module.extensions.configure<com.android.build.gradle.LibraryExtension> {
            publishing { singleVariant("release") { withSourcesJar() } }
        }
        module.extensions.configure<PublishingExtension> {
            repositories { maven { name = "Sdk"; url = uri(sdkRepository) } }
            publications.register<MavenPublication>("release") {
                artifactId = published.getValue(module.name)
                pom {
                    name = artifactId
                    url = "https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime"
                    licenses { license { name = "Apache-2.0"; url = "https://www.apache.org/licenses/LICENSE-2.0" } }
                }
                module.afterEvaluate { from(components["release"]) }
            }
        }
    }
}

val clearSdk = tasks.register<Delete>("clearSdk") { delete(layout.buildDirectory.dir("sdk")) }
subprojects.filter { it.name in published }.forEach { module -> module.tasks.withType<PublishToMavenRepository>().configureEach { mustRunAfter(clearSdk) } }

/** `./gradlew sdkZip`: the archive for client apps, in build/sdk/. */
tasks.register<Zip>("sdkZip") {
    dependsOn(clearSdk, published.keys.map { ":$it:publishReleasePublicationToSdkRepository" })
    archiveFileName = "nimbus-ai-sdk-$sdkVersion.zip"
    destinationDirectory = layout.buildDirectory.dir("sdk")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(sdkRepository) { into("maven") }
    from("ai-contract/src/main/aidl") { into("aidl") }
    from("docs") { include("API.md", "INTEGRATION.md"); into("docs") }
    from("LICENSE")
}

allprojects {
    dependencyLocking { lockAllConfigurations() }
}
