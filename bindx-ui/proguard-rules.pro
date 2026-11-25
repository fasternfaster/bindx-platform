# AIDL / Parcelable contracts
-keep class org.bindx.core.** { *; }

# Native JNI methods
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Room entities & DAOs
-keep class org.bindx.manager.data.db.** { *; }

# Harmless missing references from OkHttp / Commons Compress transitive dependencies
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.**
-dontwarn com.github.luben.**
-dontwarn org.brotli.**
-dontwarn javax.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**
-dontwarn com.google.errorprone.annotations.**
