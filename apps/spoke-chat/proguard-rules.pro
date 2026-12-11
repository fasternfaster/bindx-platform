# AIDL / Parcelable contracts
-keep class org.bindx.core.** { *; }

# Native JNI methods
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Harmless missing JVM/desktop references from document/JS/math dependencies
-dontwarn org.w3c.**
-dontwarn javax.**
-dontwarn java.awt.**
-dontwarn java.beans.**
-dontwarn org.slf4j.**
-dontwarn org.apache.**
-dontwarn com.tom_roush.**
-dontwarn io.roastedroot.**
-dontwarn org.zwobble.**
-dontwarn com.ezylang.**
-dontwarn net.dankito.**
-dontwarn org.jsoup.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn java.lang.System$Logger**
-dontwarn run.endive.annotations.**

# EvalEx reads @InfixOperator, @PrefixOperator, @PostfixOperator, and @FunctionParameter
# annotations via reflection when building ExpressionConfiguration.defaultConfiguration().
-keepattributes *Annotation*
-keep class com.ezylang.evalex.** { *; }
