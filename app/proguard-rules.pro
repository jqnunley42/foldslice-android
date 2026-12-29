# FoldSlice Release R8 / ProGuard Configuration

# Strip verbose, debug, and info Android Log calls from release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.foldslice.**$$serializer { *; }
-keepclassmembers class com.foldslice.** {
    *** Companion;
}
-keepclasseswithmembers class com.foldslice.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Jetpack Compose Runtime / UI
-keepattributes Signature, RuntimeVisibleAnnotations, AnnotationDefault
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}

# WorkManager Workers (instantiated reflectively by WorkManager)
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Google Tink Android (AEAD / AndroidKeysetManager)
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# Jetpack Glance AppWidget
-keep class androidx.glance.** { *; }
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver { *; }
-keep class * extends androidx.glance.appwidget.GlanceAppWidget { *; }
-keep class * implements androidx.glance.appwidget.action.ActionCallback {
    public <init>();
    *;
}

# Sandboxed OpenSCAD WebView JavaScript bridge
-keepclassmembers class com.foldslice.cadscript.** {
    @android.webkit.JavascriptInterface <methods>;
}
