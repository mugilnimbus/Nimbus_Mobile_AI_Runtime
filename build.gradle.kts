plugins {
    id("com.android.application") version "8.7.3" apply false
    id("com.android.library") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.3.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.0" apply false
}

group = "com.nimbus.mobile"
version = "1.0.0"

allprojects {
    dependencyLocking { lockAllConfigurations() }
}
