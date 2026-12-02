# R8 rules for Súper Calendario Español

# index.html calls AndroidBridge methods by name through the WebView JavaScript interface:
# keep them and the @JavascriptInterface annotation that WebView checks at runtime.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,*Annotation*
-keepclassmembers class com.festivosespana.app.MainActivity$AndroidBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep line numbers for readable crash reports in Play Console, hide original source file names
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
