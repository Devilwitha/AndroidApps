# LibretroDroid calls into Kotlin/Java from native code (JNI) by class and member names: keep them.
-keep class com.swordfish.libretrodroid.** { *; }
-dontwarn com.swordfish.libretrodroid.**
