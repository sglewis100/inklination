# MuPDF's native code looks its classes up by name.
-keep class com.artifex.mupdf.fitz.** { *; }
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
