# Keep Media3 / OkHttp essentials clean under R8
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Keep our simple data models if inspected
-keep class com.stremflix.tvlite.model.** { *; }

# Keep libtorrent4j JNI / SWIG bindings intact under R8
-keep class org.libtorrent4j.** { *; }
-dontwarn org.libtorrent4j.**

