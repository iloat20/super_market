pluginManagement {
    repositories {
        // 国内镜像优先：直连 mavenCentral 的 RTT 常到 2~3 秒。
        // 与 Flutter 工程保持同一套源，减少一次网络适应。
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// 让 Gradle toolchain 能自动下载 JDK 21（本机只有 17）。
// AGP 9 的 d8/r8 按 21 校准，编译目标必须是 21。
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
        google()
        mavenCentral()
    }
}

rootProject.name = "supermarket-native"

// W0 探针阶段：单模块起手（计划 §2.1 允许的「极简方案」）。
// W1 起按需拆 :core:glass / :core:data / :feature:* —— 边界先靠包结构划。
include(":app")
