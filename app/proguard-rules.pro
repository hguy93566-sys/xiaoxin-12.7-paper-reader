# Keep WebView JavaScript Bridge methods intact
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.xiaoxin.paperreader.** { *; }
