# Minimum protection to test R8
-keepattributes Signature,Exceptions,*Annotation*,InnerClasses,EnclosingMethod

# Keep LibXposed API & Service
-keep class io.github.libxposed.** { *; }
-dontwarn io.github.libxposed.**

# Keep PixelTweaks core, features, app components, and BuildConfig
-keep class io.github.hohojia886.pixeltweaks.core.** { *; }
-keep class io.github.hohojia886.pixeltweaks.features.** { *; }
-keep class io.github.hohojia886.pixeltweaks.app.** { *; }
-keep class io.github.hohojia886.pixeltweaks.BuildConfig { *; }

# Keep native methods
-keepclasseswithmembernames class * {
    native <methods>;
}

# Material Design & AndroidX Compose
-dontwarn com.google.android.material.**
-dontwarn androidx.**
