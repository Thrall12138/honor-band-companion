# Preserve source file & line numbers in stack traces without leaking full paths
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Vendor material-color-utilities references compileOnly ErrorProne annotations
-dontwarn com.google.errorprone.annotations.**

# Room database, KSP-generated *_Impl classes, @Entity models, and @RawQuery projections
-keep class * extends androidx.room.RoomDatabase
-keep class **.*_Impl { *; }
-keep @androidx.room.Entity class com.thrall.band.data.** { *; }
-keep class com.thrall.band.data.DailyMinuteTotals { *; }

# Keep app enums intact for Compose rememberSaveable Bundle serialization and persisted .name keys
-keep class com.thrall.band.** extends java.lang.Enum {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
