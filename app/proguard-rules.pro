# The Xposed loader and the hook are found by name and by reflection.
-keep class com.nicolous.wadelete.** { *; }
# DexKit is called from native code.
-keep class org.luckypray.dexkit.** { *; }
-keep class com.google.flatbuffers.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-dontwarn de.robv.android.xposed.**
-dontwarn org.luckypray.**
