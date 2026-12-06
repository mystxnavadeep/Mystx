# Mystx ProGuard Rules

# Keep the accessibility service (instantiated by Android framework via reflection)
-keep class com.mystx.app.service.AssistantService { <init>(); }

# Keep enum values used in JSON serialization via CommandType.valueOf()
-keepclassmembers enum com.mystx.app.model.CommandType {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Preserve line numbers for readable crash stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Remove debug logging in release (preserve Log.w and Log.e for diagnostics)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Keep FCM messaging service (instantiated by Firebase via reflection)
-keep class com.mystx.app.service.MystxMessagingService { <init>(); }

# Keep @JavascriptInterface methods for GrapheneOS PDF Viewer WebView bridge
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
