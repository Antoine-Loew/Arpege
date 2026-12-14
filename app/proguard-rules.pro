# --- NewPipeExtractor : utilise de la réflexion (Rhino pour le JavaScript de YouTube, protobuf…) ---
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**
-dontwarn org.mozilla.javascript.engine.**
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }
-keep class com.grack.nanojson.** { *; }
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
-dontwarn org.jsoup.**
-dontwarn com.google.re2j.**

# --- OkHttp ---
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Garder des traces de plantage lisibles dans le rapport de diagnostic
-keepattributes SourceFile,LineNumberTable
