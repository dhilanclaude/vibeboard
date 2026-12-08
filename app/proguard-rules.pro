# Keep native methods
-keepclassmembers class * {
    native <methods>;
}

# Keep classes that are used as a parameter type of methods that are also marked as keep
# to preserve changing those methods' signature.
-keep class helium314.keyboard.latin.dictionary.Dictionary
-keep class helium314.keyboard.latin.NgramContext
-keep class helium314.keyboard.latin.makedict.ProbabilityInfo

# after upgrading to gradle 8, stack traces contain "unknown source"
-keepattributes SourceFile,LineNumberTable
-dontobfuscate

# the research build (build type research) installs its recorder by reflection
-keep class dev.vibeboard.research.rec.Boot { public static void boot(android.content.Context); }

# release builds drop verbose, debug and info log calls (Log.w and Log.e stay; the in-app log and crash reports read those). Nothing may depend on the arguments of these calls.
# Diagnostic lines that device tests read go through dev.vibeboard.engine.DiagLog (Log.println), which these rules do not match.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
-assumenosideeffects class helium314.keyboard.latin.utils.Log {
    public static void v(...);
    public static void d(...);
    public static void i(...);
}
