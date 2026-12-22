# Keep Media3 / OkHttp essentials clean under R8
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Keep our simple data models if inspected
-keep class com.stremflix.tvlite.model.** { *; }
