import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    // ⚠️ 不应用 org.jetbrains.kotlin.android —— AGP 9 内置 Kotlin。
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    // W27：roborazzi 重新挂上。1.51 时代的「TestedExtension 缺失」是插件读 AGP 旧
    // DSL 的路径，1.81 已按 AGP 9 的新 Variant API 改写；基线在
    // `app/src/test/screenshots/`，录制 `:app:recordRoborazziDebug`。
    alias(libs.plugins.roborazzi)
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "app.supermarket"
    // Compose 1.13.1 要 ≥ 37.1；kyant0:backdrop 2.0.2 的 AAR metadata 硬要 37.2。
    // （Android 17 起 SDK 有 minor 版本，Compose 系被迫跟到 37.2。）
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        // ⚠️ applicationId 从 `app.supermarket` 改成 `app.supermarket.compose`（2026-12-12）。
        // 旧 Flutter 包用 `app.supermarket` 装过，那把签名私钥随 Flutter 工程一起没了：
        // release keystore 与 debug keystore 都试过，安装器一律报「签名冲突」。
        // 同包名 + 不同证书 = 永远装不上（除非用户手动卸载），换 appId 是唯一没有副作用的解法。
        val devChannel = (project.findProperty("devChannel") as String?)?.toBoolean() == true
        // dev 通道保持 `app.supermarket.dev`（手机上装的就是这版，同一把证书可覆盖升级）；
        // 只有正式包换成新包名，避开旧 Flutter 包 `app.supermarket` 的签名冲突。
        applicationId = if (devChannel) "app.supermarket.dev" else "app.supermarket.compose"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        // 与 Flutter 线保持单调：1.0.8 是 36，本版从 37 起；
        // 2.0.1（W35 详情页修复 + W36 休市停轮询）→ 38
        // 2.0.4（§46 详情图铺满整栏 + 横杠下拉关闭）→ 41
        // 2.0.5（§47 分时横轴固定一整天）→ 42
        // 2.0.6（§48 订阅管理拖动排序）→ 43
        // 2.0.7（§49 时段角标右缘对齐卡片右边）→ 44
        // 2.0.8（§50 交易中角标改红色）→ 45
        versionCode = 45
        versionName = if (devChannel) "2.0.8-dev" else "2.0.8"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 与 Flutter 版口径一致：只出 arm64-v8a。
        // 走 ndk.abiFilters 而不是 android.injected.build.abi —— 后者会让 AGP
        // 给清单打 android:testOnly="true"，国产 ROM 直接拒装（"安装包是测试版本"）。
        ndk { abiFilters += "arm64-v8a" }
        // 资源只保留中英（`resourceConfigurations` 在 AGP 9 已弃用）
    }

    androidResources {
        localeFilters += listOf("zh", "en")
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = file(keystoreProps["storeFile"] as String)
                storePassword = keystoreProps["storePassword"] as String
                keyAlias = keystoreProps["keyAlias"] as String
                keyPassword = keystoreProps["keyPassword"] as String
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        // minSdk 24，但代码里用了 java.time（kotlinx-datetime 的 JVM 实现）和 java.nio.file
        // （JsonFileStore 的原子写）。这两块都是 API 26 才进系统库，不脱糖的话
        // Android 7.x 上第一次取时间/落盘就 NoClassDefFoundError。
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    // AGP 9 的 d8/r8 按 21 校准。本机跑 Gradle 的是 JDK 17，
    // toolchain 会自动下载 21 —— Kotlin 与 Java（Hilt 的 javac）都要指到它。
    java {
        toolchain {
            languageVersion = JavaLanguageVersion.of(21)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // 2026-12-12 实测（tools/xtask `apk-verify --profile compose`）：Kotlin 的编译期
        // 元数据被当资源打进 APK —— 8 个 `*.kotlin_builtins` + `kotlin-tooling-metadata.json`
        // + `DebugProbesKt.bin`，共 55KB，运行期一次都不读（工程不用 kotlin-reflect）。
        resources.excludes += "/kotlin/**"
        resources.excludes += "/kotlin-tooling-metadata.json"
        resources.excludes += "DebugProbesKt.bin"
        // Android 17 / 16 KB 页：.so 不再压进 APK 让安装器解压，改成未压缩 + 16 KB 对齐直读。
        // AGP 9 的 MergeNativeLibs 会自动做 p_align=0x4000 的 zip 对齐；老写法（true）
        // 每次冷启都要解压到 /lib，且 16 KB 设备上多一层兼容风险。
        jniLibs.useLegacyPackaging = false
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

// AGP 9 内置 Kotlin 的工具链配置：编译目标 JDK 21（d8/r8 按 21 校准）。
// 本机跑 Gradle 的是 JDK 17，toolchain 会按需下载 21。
kotlin {
    jvmToolchain(21)
}

dependencies {
    // —— Compose（BOM 统一版本）——
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.core.ktx)

    // —— 网络 / 序列化 / 时区 ——
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.datetime)

    // —— DI ——
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    // —— 液态玻璃（W23）：haze + haze-glass，Apache-2.0 ——
    // 采样背景层后按「折射带 + 边缘二次折射」合成；RenderEffect 要 API 31，
    // 低版本在 GlassSurface 里退回 W19 的自绘斜面。
    // W23 起卡片走这条；Kyant backdrop 只在降级/基线路径里还留着（W21 的 lens）。
    implementation(libs.haze)
    implementation(libs.haze.glass)
    implementation("io.github.kyant0:backdrop:2.0.2")

    // —— API 26 以下跑 java.time / java.nio.file 的脱糖库 ——
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    // —— 测试 ——
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    // W27：截图回归。用 library（不走 plugin 的 task 也能跑），基线落在 src/test/screenshots。
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.rule)
}

// ⚠️ Hilt 2.61 的 kotlin-metadata-jvm 最高支持 Kotlin 2.4.0 元数据，
// 而我们钉了 KGP 2.5.0（2026-12-02 发布，才 8 天）。Hilt 注解处理器会报
// "Provided Metadata instance has version 2.5.0, while maximum supported is 2.4.0"。
// 强制把 metadata 库抬到 2.5.0 解决 —— 这是生态滞后的常规对策。
// 若将来 Hilt 官方支持 2.5，删掉这段。
configurations.all {
    resolutionStrategy {
        force("org.jetbrains.kotlin:kotlin-metadata-jvm:2.5.0")
    }
}
