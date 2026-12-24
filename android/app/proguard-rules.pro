# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.ikykalok.notype.**$$serializer { *; }
-keepclassmembers class com.ikykalok.notype.** {
    *** Companion;
}
-keepclasseswithmembers class com.ikykalok.notype.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepattributes Exceptions, InnerClasses, Signature, Deprecated, SourceFile, LineNumberTable, *Annotation*, EnclosingMethod

# OkHttp & Coroutines & Optional TLS Platforms
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn kotlin.jvm.internal.**
-dontwarn sun.misc.Unsafe
-dontwarn com.google.errorprone.annotations.**
-dontwarn kotlinx.coroutines.debug.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Room Database Entities, DAOs, and Generated Implementations
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class * extends com.ikykalok.notype.data.NotypeDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.ikykalok.notype.data.**_Impl { *; }
-dontwarn androidx.room.paging.**

# Android Application, Activities, IME, Overlay, Accessibility, Quick Tile
-keep class com.ikykalok.notype.NotypeApp { *; }
-keep class com.ikykalok.notype.MainActivity { *; }
-keep class com.ikykalok.notype.service.** { *; }

# Native whisper.cpp JNI bindings (prevent R8 stripping methods invoked from C++)
-keep class com.ikykalok.notype.offline.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
-keepclasseswithmembers class com.ikykalok.notype.offline.WhisperCppLib {
    native <methods>;
}

# Security Crypto / Tink
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite { *; }
-keep class com.google.crypto.tink.** { *; }
-keep class androidx.security.crypto.** { *; }
-dontwarn com.google.crypto.tink.**
