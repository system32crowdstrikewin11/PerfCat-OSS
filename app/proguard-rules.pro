# PerfCat R8 rules (AGP 8.7.3 full mode)

# Shizuku loads PerfCatShizukuService via reflection in the remote UserService process
# and invokes its (Context) or no-arg constructor.
-keep class com.perfcat.app.root.PerfCatShizukuService {
    public <init>(...);
    *;
}

# Keep Shizuku Binder/AIDL/Provider classes and suppress hidden-API stub warnings.
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# Keep PrivilegeMode enum names intact for UI badges and diagnostic probe text.
-keep enum com.perfcat.app.root.PrivilegeMode { *; }

# Keep compact line numbers for crash traces without leaking local file paths.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Strip verbose/debug Log calls in release builds (keep Log.w and Log.e).
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}
