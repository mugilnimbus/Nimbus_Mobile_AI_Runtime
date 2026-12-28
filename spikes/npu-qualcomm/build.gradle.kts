// LiteRT-LM 0.20 and later ship Java 25 class files; the R8 inside AGP 8.7 cannot read them.
buildscript {
    repositories { google() }
    dependencies { classpath("com.android.tools:r8:9.5.39") }
}
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.3.0" apply false
}
