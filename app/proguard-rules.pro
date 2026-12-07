# Wakelark — release shrinker rules (OkHttp SSE, ONNX, TFLite, Markwon)

-keepattributes Signature
-keepattributes *Annotation*
-keepattributes EnclosingMethod
-keepattributes InnerClasses

# OkHttp (SSE)
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Kotlin coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# ONNX Runtime Android
-keep class ai.onnxruntime.** { *; }

# TensorFlow Lite
-keep class org.tensorflow.lite.** { *; }
-keep class org.tensorflow.lite.support.** { *; }
# TFLite support references AutoValue at compile time; not on device classpath
-dontwarn com.google.auto.value.**

# Encrypted SharedPreferences / security-crypto
-keep class androidx.security.crypto.** { *; }

# JNI / native
-keepclasseswithmembernames class * {
    native <methods>;
}

# OpenCV: native code calls back into these classes by name
-keep class org.opencv.** { *; }
