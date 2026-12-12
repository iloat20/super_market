# xtask

构建校验工具。`verify_apk.py` 的 Rust 移植，让 CI 不必装 Python。

```bash
cargo xtask apk-verify                       # Flutter 包（默认，逐条等价于 verify_apk.py）
cargo xtask apk-verify --profile compose --apk path/to/app-release.apk
cargo xtask apk-verify --aapt2 C:/tools/android-sdk/build-tools/36.0.0/aapt2.exe
```

退出码：`0` 全过，`1` 有失败（CI 直接看退出码，不用 grep 文案）。

## 为什么有两个 profile

`verify_apk.py` 是给 **Flutter** 包写的：查 `libapp.so` 里的 Dart 数据源域名、查
`FlutterJNI` / `FlutterActivity` 有没有被 R8 剥掉、`classes.dex` 超过 1.5MB 就判 R8 没开。
这些判据放到 **Kotlin/Compose** 包上**全部不成立**（没有 `libapp.so`、没有 Flutter 类，
Compose 运行时本身就有 2MB dex），照抄只会得到一堆假失败。

| 检查 | `flutter`（等价 Python） | `compose` |
| --- | --- | --- |
| 单架构 arm64-v8a | ✓ | ✓ |
| targetSdk 37 | ✓ | ✓ |
| R8（dex 体积） | `classes.dex` < 1500 KB | 全部 `classes*.dex` 合计 < 6 MB |
| ADPF `PerformanceHintManager` | ✓ | 不查（Kotlin 版没有这条链路） |
| `assets/dexopt/baseline.prof` | ✓ | ✓ |
| `combined baseline-prof.txt` 仍含 FlutterActivity | ✓ | 不查 |
| Kotlin 编译器元数据（`kotlin/`、`DebugProbesKt.bin`） | ✓ | ✓ |
| 明文策略（清单挂了 + `cleartextTrafficPermitted=false`） | ✓ | ✓ |
| `FlutterJNI` / `FlutterActivity` 在 dex 里 | ✓ | 不查 |
| `libapp.so` 里 11 条数据源域名 | ✓ | 换成 dex 里的 6 条域名 |
| arm64 原生库存在 | 隐含 | ✓ |

## 与 Python 版的对齐

- 判定顺序、阈值、失败文案逐条照抄，包括「读不到 aapt2 时降级为警告」这种反直觉行为。
- aapt2 查找顺序：`--aapt2` → `PATH` → `android/local.properties` 的 `sdk.dir` →
  `ANDROID_HOME` / `ANDROID_SDK_ROOT`，`build-tools` 取版本字符串最大的那套。
- 明文策略仍然靠「先按字符串池定位候选 res xml，再用 `aapt2 dump xmltree` 读取值」，
  因为 AGP 会把 `res/xml/network_security_config.xml` 缩短成 `res/8G.xml`。
- 唯一有意的差异：Python 只读 `classes.dex`（Compose 包的关键类在 `classes2.dex`），
  Rust 在 `compose` profile 里把 `classesN.dex` 全读进来。

## 测试

```bash
cargo test
```

8 条：全绿包、32 位 + 大 dex、缺 aapt2 降级、iTick 残留、Kotlin 元数据、compose 不要求
`libapp.so`、compose 缺域名、真实 aapt2 输出（targetSdk / cleartext）。用 `zip` 现场造 APK，
aapt2 用 shell stub 顶替（不需要真 SDK）；最后一条把 Windows 上 `aapt2 dump` 的真输出固化成断言。

## 真实包上的结果（`supermarket-2.0.0-dev.apk`，2026-12-12）

```
架构   : ✓ ["arm64-v8a"]
R8     : ✓ classes.dex 2939 KB（未开 R8 通常 > 6 MB）
Profile: ✓ baseline.prof 7836 B
冗余   : ✗ 编译器元数据 55 KB（9 项）
数据源 : ✓ 6/6 域名 + iTick 已树摇
原生   : ✓ arm64-v8a 原生库 1 个
```

`kotlin/*.kotlin_builtins` + `DebugProbesKt.bin` 共 55 KB 仍在包里 —— 这是 Kotlin 版的
真实回退点（Flutter 版已在 `packaging.resources.excludes` 里剔掉）。`app/build.gradle.kts`
第 100 行的 `packaging.resources.excludes` 目前只排了 `META-INF` 的许可证。修法：

```kotlin
packaging {
    resources {
        excludes += setOf(
            "kotlin/**",
            "DebugProbesKt.bin",
            "kotlin-tooling-metadata.json",
        )
    }
}
```

## 落地到 CI

```bash
cargo run --quiet --manifest-path tools/xtask/Cargo.toml -- apk-verify --profile compose \
  --apk app/build/outputs/apk/release/app-release.apk
```

CI 镜像里带 Rust 就不需要 Python；本地跑要一次性装 Rust（`rustup`）。没有 Rust 的机器
仍然可以继续用 `python tool/verify_apk.py`，两边的判定口径现在是同一份。
