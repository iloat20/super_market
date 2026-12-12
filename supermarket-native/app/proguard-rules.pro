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
