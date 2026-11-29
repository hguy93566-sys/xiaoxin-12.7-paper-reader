# Keep WebView JavaScript Bridge, Sherpa-ONNX JNI & app classes intact under R8 optimization
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.xiaoxin.paperreader.** { *; }
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class android.support.v4.media.** { *; }
-dontwarn androidx.webkit.**
-dontwarn android.support.v4.media.**
-dontwarn com.k2fsa.sherpa.onnx.**
