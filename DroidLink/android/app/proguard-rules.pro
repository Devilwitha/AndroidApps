# Started by Shizuku in the shell process by class name, called through AIDL.
-keep class com.bollshii.droidlink.InputUserService { *; }
-keep class com.bollshii.droidlink.IInputService { *; }
-keep class com.bollshii.droidlink.IInputService$* { *; }

# Remote access: libadb-android loads Conscrypt by class name and SPAKE2 through JNI.
-keep class io.github.muntashirakon.** { *; }
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**
-dontwarn com.android.org.conscrypt.**
-dontwarn org.apache.harmony.xnet.provider.jsse.**
-dontwarn org.bouncycastle.**
-dontwarn android.sun.security.**
