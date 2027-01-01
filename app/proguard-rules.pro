# Minimum protection to test R8
-keepattributes Signature,Exceptions,*Annotation*,InnerClasses,EnclosingMethod

# Keep LibXposed API & Service
-keep class io.github.libxposed.** { *; }
-dontwarn io.github.libxposed.**

# Keep libxposed module entry point declared in META-INF/xposed/java_init.list
-keep class io.github.hohojia886.pixeltweaks.core.xposed.XposedEntry {
    public <init>();
    public void onModuleLoaded(...);
    public void onSystemServerStarting(...);
    public void onPackageReady(...);
}

# Keep native methods
-keepclasseswithmembernames class * {
    native <methods>;
}

# AndroidX Compose
-dontwarn androidx.**
