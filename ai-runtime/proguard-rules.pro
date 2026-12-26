# Crash reports must stay readable, and the source is public.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# The native part of LiteRT-LM calls these classes and their members by name.
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-dontwarn com.google.ai.edge.**
