# Only used if minify is turned on for release builds.

# Anthropic Java SDK: Jackson databind + Kotlin module use reflection on model classes.
-keep class com.anthropic.** { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,KotlinMetadata
-keep class kotlin.Metadata { *; }
-keep class kotlin.reflect.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**
-dontwarn com.github.victools.**
-dontwarn io.swagger.**
-dontwarn io.opentelemetry.**
-dontwarn com.standardwebhooks.**
-dontwarn java.beans.**
-dontwarn javax.annotation.**
-dontwarn org.slf4j.**
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# sherpa-onnx: JNI reads these config classes' fields by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }
