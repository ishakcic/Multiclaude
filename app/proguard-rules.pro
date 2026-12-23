# Preserve JavascriptInterface methods exposed to dashboard WebView
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.multiclaude.MainActivity$DashboardBridge {
    public *;
}

# Preserve AndroidX WebKit / ProfileStore classes used reflectively
-keep class androidx.webkit.** { *; }
-dontwarn androidx.webkit.**
