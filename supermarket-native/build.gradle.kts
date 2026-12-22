// 根构建脚本。
//
// ⚠️ AGP 9 内置 Kotlin：`org.jetbrains.kotlin.android` 插件**不再应用**
// （与新 DSL 不兼容，见 kotl.in/gradle/agp-built-in-kotlin）。
// 想要 Kotlin 2.5.0 而不是 AGP 默认的 2.2.10，必须用 buildscript classpath 钉版本。
buildscript {
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
        classpath("com.google.devtools.ksp:symbol-processing-gradle-plugin:2.3.16")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.roborazzi) apply false
}
