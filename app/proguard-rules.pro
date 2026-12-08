# Release shrinking (0.19.1.6). Native code and libraries that look classes up by name keep their names.
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
-keep class com.markin.hebrewlive.** { *; }
-keep class com.k2fsa.** { *; }
# ONNX Runtime's JNI builds its Java objects by name (OnnxTensor, OrtException, ...): R8 must not drop them (0.23.1).
-keep class ai.onnxruntime.** { *; }
-keep class org.conscrypt.** { *; }
-keep class io.github.muntashirakon.adb.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }
-dontwarn **
-dontobfuscate
