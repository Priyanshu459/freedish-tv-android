# Keep Kotlinx Serialization models & generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.freedishtv.android.domain.model.**$$serializer { *; }
-keep class com.freedishtv.android.domain.model.** { *; }
-keepclassmembers class com.freedishtv.android.domain.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.freedishtv.android.domain.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Media3 ExoPlayer, HLS & OkHttpDataSource reflection targets
-keep class androidx.media3.exoplayer.hls.** { *; }
-keep class androidx.media3.datasource.okhttp.** { *; }
-keepclassmembers class * implements androidx.media3.common.Player$Listener { *; }

# OkHttp & Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
