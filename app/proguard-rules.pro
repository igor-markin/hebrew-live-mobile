# Release shrinking (0.19.1.6). Native code and libraries that look classes up by name keep their names.
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
-keep class com.markin.hebrewlive.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn **
-dontobfuscate
