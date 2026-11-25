# AIDL / Parcelable contracts
-keep class org.bindx.core.** { *; }

# Native JNI methods and engine callbacks
-keep class org.bindx.runtime.engine.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# ONNX Runtime & LiteRT-LM JNI/reflection classes
-keep class ai.onnxruntime.** { *; }
-keep class com.google.ai.edge.litertlm.** { *; }

# Room entities & DAOs
-keep class org.bindx.runtime.data.** { *; }

# Harmless missing optional references
-dontwarn javax.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**
-dontwarn org.apache.**
-dontwarn com.google.errorprone.annotations.**
