# DhakaFlix TV R8 rules. The app is small; the big risk is JNI/reflection in
# the bundled players and parsers, so those packages are kept whole.

# Media3/ExoPlayer reflection (track selection, renderers, JNI) - ported
# from MovieLinkTV's proguard rules when LibVLC was replaced
-keep class androidx.media3.** { *; }
-keep interface androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Jsoup parsing (portal HTML/JSON) and Coil image loading (posters)
-keep class org.jsoup.** { *; }
-dontwarn org.jsoup.**
-keep class coil.** { *; }
-keep class coil.request.** { *; }
-dontwarn coil.**

# OkHttp / Coroutines (network stack)
-keep class okhttp3.** { *; }
-keep class kotlinx.coroutines.** { *; }
-dontwarn okhttp3.**
-dontwarn kotlinx.coroutines.**

# Optional platform TLS providers OkHttp probes for on old devices
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Annotations/signature needed by the keeps above
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
