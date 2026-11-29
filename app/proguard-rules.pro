# Keep WebView JavaScript Bridge & app classes intact under R8 optimization
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.xiaoxin.paperreader.** { *; }
-dontwarn androidx.webkit.**
