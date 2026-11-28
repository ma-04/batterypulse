# Keep Shizuku UserService, provider, and AIDL interfaces
-keep class io.github.batterypulse.shizuku.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }

# Keep WebView @JavascriptInterface bridge methods and annotations
-keepattributes JavascriptInterface
-keep class io.github.batterypulse.MainActivity$JsBridge { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
