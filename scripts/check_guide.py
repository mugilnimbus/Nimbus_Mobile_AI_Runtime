"""Builds a new project from the code of docs/INTEGRATION.md and the SDK archive, as a developer would.

    ./gradlew sdkZip && uv run --no-project python scripts/check_guide.py && ./gradlew -p var/guide :app:testDebugUnitTest :app:assembleDebug
"""
import pathlib, re, shutil, subprocess
root=pathlib.Path("var/guide"); shutil.rmtree(root, ignore_errors=True); root.mkdir(parents=True)
text=pathlib.Path("docs/INTEGRATION.md").read_text()
blocks=re.findall(r"<!-- file: (\S+) -->\n( *)```kotlin\n(.*?)\n *```",text,re.S)
for name,indent,body in blocks:
    f=root/name; f.parent.mkdir(parents=True,exist_ok=True); f.write_text("\n".join(l[len(indent):] for l in body.split("\n"))+"\n")
s=root/"settings.gradle.kts"; s.write_text('pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }\n'+s.read_text()+'rootProject.name = "Guide"\ninclude(":app")\n')
(root/"build.gradle.kts").write_text('buildscript { repositories { google() }; dependencies { classpath("com.android.tools:r8:9.5.39") } }\nplugins {\n    id("com.android.application") version "8.7.3" apply false\n    id("org.jetbrains.kotlin.android") version "2.2.0" apply false\n}\n')
b=root/"app/build.gradle.kts"; b.write_text('''plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.example.guide"; compileSdk = 35
    defaultConfig { applicationId = "com.example.guide"; minSdk = 27; targetSdk = 35; versionCode = 1; versionName = "1" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
'''+b.read_text()+'dependencies { testImplementation("junit:junit:4.13.2") }\n')
(root/"app/src/main/AndroidManifest.xml").write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:theme="@android:style/Theme.Material"><activity android:name=".FirstActivity" android:exported="true"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity></application></manifest>\n')
(root/"gradle.properties").write_text("android.useAndroidX=true\norg.gradle.jvmargs=-Xmx2g\n")
subprocess.run(["unzip","-q",*map(str,pathlib.Path("build/sdk").glob("*.zip")),"-d",str(root/"nimbus-sdk")],check=True)
print([b[0] for b in blocks])
