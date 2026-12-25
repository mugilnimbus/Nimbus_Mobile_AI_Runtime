plugins { id("com.android.application") }

android {
    namespace = "com.nimbus.ai.spike.npu"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.nimbus.ai.spike.npu"
        minSdk = 34
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
    }
    // The NPU loads libggml-htp-v79.so from a real folder.
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/libggml-htp-*.so" } }
    // Built by native/build.sh; not in git.
    sourceSets["main"].jniLibs.srcDir("../../../var/npu-engine/jniLibs")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
