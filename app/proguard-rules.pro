# NewPipeExtractor / Rhino rules
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**
-dontwarn org.jsoup.**
-dontwarn org.schabi.newpipe.extractor.**
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**

# Keep Kotlinx Serialization generated serializers and serializable models used across network/routes
-keepattributes *Annotation*,InnerClasses
-if @kotlinx.serialization.Serializable class com.mood.app.**
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-keepclassmembers class com.mood.app.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep BuildConfig fields read by runtime diagnostics/config
-keep class com.mood.app.BuildConfig { *; }

# Keep Jetpack Glance widget, receiver, entry point, and action callbacks instantiated via reflection
-keep class com.mood.app.feature.widget.MoodPlaybackWidget { *; }
-keep class com.mood.app.feature.widget.MoodPlaybackWidgetReceiver { *; }
-keep class com.mood.app.feature.widget.MoodWidgetEntryPoint { *; }
-keep class * implements androidx.glance.appwidget.action.ActionCallback {
    public <init>();
}

# Strip verbose/debug/info logs from minified release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
