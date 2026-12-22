# super_market · A股 / 港股 / 美股 自选盯盘

Jetpack Compose 写的个人盯盘 App：只在前台轮询，无账号、无推送、无后台服务。
2.0.0 起从 Flutter 迁到 Kotlin（Flutter 版已从仓库移除，历史仍在 git log 里）。

![列表](supermarket-native/app/src/test/screenshots/list-three-tiles.png)

## 现在有什么

- **三地行情**：沪深 / 港股 / 美股，新浪主源 + 腾讯备源，按标的 failover，单源挂掉不影响整页
- **液态玻璃**：haze 2.2 采样极光底做折射带 + 边缘二次折射，API 31 以下退回自绘斜面
- **细节**：分时 / 日K 详情弹层（当日那根 K 线用实时报价补上，不再停在昨天）、订阅管理、
  陈旧报价（收盘快照）标记、停牌角标、失败可点重试、崩溃取证（dev 包）
- **省电**：只在行情窗口内轮询（3s）；午休 / 收盘后 / 夜里 / 周末**0 请求**，
  定时器直接拨到下一个开盘，回前台立刻补一轮
- **工程**：AGP 9 内置 Kotlin、Kotlin 2.5、KSP2、Hilt、R8 full mode、Baseline Profile、
  core library desugaring（minSdk 24）、16 KB 页对齐、predictive back

## 目录

```
supermarket-native/          Android App
  app/src/main/kotlin/app/supermarket/
    source/                  新浪 / 腾讯 / 东财 抓取与解析
    feed/                    轮询引擎（前后台起停、失败退避）
    glass/                   极光底 + 玻璃材质
    ui/                      列表、详情、订阅、图表
  tools/xtask/               verify_apk.py 的 Rust 移植（APK 体检）
  docs/                      SPEC / DECISIONS（每次改动为什么这么改）
server/supermarket-gateway/  Rust 行情网关（axum）
```

## 构建

需要 JDK 21（Gradle 会按 toolchain 自动拉取），Android SDK 37。

```powershell
cd supermarket-native
$env:JAVA_HOME='C:\path\to\jdk-21'
.\gradlew.bat :app:assembleRelease            # app.supermarket.compose / 2.0.1
.\gradlew.bat :app:assembleRelease -PdevChannel=true   # app.supermarket.dev（可覆盖旧 dev 版）
```

签名读 `supermarket-native/keystore.properties`（不入库，见 `.gitignore`）；没有该文件时
退回 debug 签名，仅适合本地装机，不要用来发版。

## 测试

```powershell
.\gradlew.bat :app:testDebugUnitTest              # 359 条单测 + 截图基线比对
.\gradlew.bat :app:recordRoborazziDebug           # 改了视觉、要重录基线时
```

截图基线在 `app/src/test/screenshots/`，像素 diff 不通过就是「视觉被改坏了」，
不用等真机截图才发现。

## 行情网关（可选）

App 默认直连新浪/腾讯；`server/supermarket-gateway` 是给多设备/弱网场景准备的常驻服务，
统一做 GBK 转码、单位归一（手→股、万元→元）、TTL 缓存与 stale-on-error。

```bash
cd server/supermarket-gateway
cargo run --release          # 默认 127.0.0.1:8787
```

端点：`/healthz`、`/v1/quote?codes=sz000651,hk00700,usPDD`、`/v1/kline?code=&period=&n=`、`/v1/stream?codes=`。
环境变量：`BIND`、`POLL_MS`、`QUOTE_TTL_MS`、`KLINE_TTL_MS`、`SOURCES`。

## APK 体检

```bash
cd supermarket-native/tools/xtask
cargo run -- apk-verify --apk dist/supermarket-2.0.0.apk --profile compose
```

查 dex/JNI/ABI/targetSdk/Baseline Profile/明文流量/域名白名单，判定口径与老的
`verify_apk.py` 逐条等价（Python 版已随 Flutter 一起移除）。

## 下载

见 [Releases](https://github.com/iloat20/super_market/releases)。
