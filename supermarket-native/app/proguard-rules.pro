# R8 全量模式下的最小 keep。
# 业务代码全走 Kotlin，无需 keep 规则；只 keep 序列化与调试符号。

# kotlinx.serialization 的 @Serializable 生成类
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**

# 崩溃堆栈可读
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# OkHttp 平台注意
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# JNI 边界：native 方法的**名字与所属类名**必须原样保留，
# 否则 R8 改名后 `Java_app_supermarket_core_SinaNative_parseSina` 找不到符号，
# 表现是「静默退回 Kotlin 实现」——功能正常但原生层白装，最难查的一类问题。
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
