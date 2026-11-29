# Keep WebView JavaScript Bridge & app classes intact under R8 optimization
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.xiaoxin.paperreader.** { *; }
-keep class android.support.v4.media.** { *; }
-dontwarn androidx.webkit.**
-dontwarn android.support.v4.media.**
