# R8/ProGuard правила для release-сборки Winlator CMOD.
# Проект активно использует reflection, JNI и сериализацию — поэтому
# классы приложения сохраняются целиком, а правила ниже закрывают библиотеки.

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions,AnnotationDefault,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations

# --- Приложение (reflection: Shortcut/Container/ContentProfile, JNI, Compose) ---
-keep class com.winlator.cmod.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# --- MMKV (JNI) ---
-keep class com.tencent.mmkv.** { *; }

# --- Gson ---
-keep class com.google.gson.** { *; }
-keep class * extends com.google.gson.reflect.TypeToken { *; }
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-dontwarn com.google.gson.**

# --- Retrofit / OkHttp / Okio ---
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-dontwarn retrofit2.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# --- Room ---
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-keep class androidx.room.** { *; }
-dontwarn androidx.room.**

# --- kotlinx.serialization ---
-keep,includedescriptorclasses class com.winlator.cmod.**$$serializer { *; }
-keepclassmembers class com.winlator.cmod.** {
    *** Companion;
}
-keepclasseswithmembers class com.winlator.cmod.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class kotlinx.serialization.** { *; }
-dontwarn kotlinx.serialization.**

# --- BouncyCastle / Conscrypt / OpenJSSE (JCA providers) ---
-keep class org.bouncycastle.** { *; }
-keep class org.conscrypt.** { *; }
-keep class org.openjsse.** { *; }
-dontwarn javax.naming.**
-dontwarn javax.annotation.**
-dontwarn java.awt.**
-dontwarn sun.misc.**
-dontwarn org.slf4j.**

# --- JavaSteam / protobuf ---
-keep class in.dragonbra.** { *; }
-keep class com.google.protobuf.** { *; }
-dontwarn in.dragonbra.**
-dontwarn com.google.protobuf.**

# --- Glide / Coil ---
-keep class com.bumptech.glide.** { *; }
-dontwarn com.bumptech.glide.**
-keep class coil.** { *; }
-dontwarn coil.**

# --- zstd-jni: JNI читает поля srcPos/dstPos через GetFieldID ---
-keep class com.github.luben.zstd.** { *; }
-keepclassmembers class com.github.luben.zstd.** { *; }

# --- ViewTree owners: Compose resolves them via ViewTreeLifecycleOwner.get ---
-keep class androidx.lifecycle.ViewTreeLifecycleOwner { *; }
-keep class androidx.lifecycle.ViewTreeViewModelStoreOwner { *; }
-keep class androidx.savedstate.ViewTreeSavedStateRegistryOwner { *; }

# --- Прочее ---
-dontwarn org.apache.commons.**
-dontwarn org.tukaani.**
-dontwarn com.github.luben.**
-dontwarn junixsocket.**
-dontwarn com.kohlschutter.**
