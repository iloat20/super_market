# DECISIONS.md · 选型与约定

> 记录「为什么这么写」，防止中途被「要不用 XXX 试试」打断。
> 迁移总计划见 Flutter 仓库 `docs/KOTLIN-MIGRATION-PLAN.md`。
> 制定日 2026-12-10 · 状态：W7 玻璃落地（2026-12-11）

---

## 0. 本仓库的定位

| 项 | 决定 |
| --- | --- |
| 仓库 | `supermarket-native/`，与 Flutter 版 `super_market-main/` **并列**，不动后者 |
| 推进方式 | **单轨**：不维护 Flutter 双版本；Flutter 代码只作参考规格（协议/测试/视觉基线） |
| 本阶段（W0） | 只做**玻璃边缘光学探针**，不写业务代码 |
| 删 Flutter 的时点 | Kotlin 版功能清单全绿 + 真机日用 5 个交易日 |

---

## 1. 工具链（一律最新稳定，2026-12-10）

| 项 | 版本 | 出处 |
| --- | --- | --- |
| Kotlin | **2.5.0** | 2026-12-02 发布 |
| Gradle | **9.9.3** | 与 Flutter 版同代 |
| AGP | **9.5.3** | Accrescent 0.30.0 同代验证 |
| KSP | **2.3.15** | 随 AGP 9 线 |
| Compose BOM | **2026.12.00** | 核心 1.13.1 |
| Material 3 | **1.5.0** | Expressive 已稳定 |
| Hilt / Dagger | **2.61** | 编译期校验 |
| kotlinx-serialization | **1.13.0** | JSON 信封 |
| Lifecycle | **2.11.1** | |
| minSdk / targetSdk | **24 / 37** | 与 Flutter 版一致 |
| ABI | 仅 `arm64-v8a` | 体积最小 |
| JDK | Gradle 跑 17（本机），**toolchain 编译到 21** | AGP 9 的 d8/r8 按 21 校准 |

---

## 2. 架构与代码约定

### 2.1 结构
- **W0 单模块** `:app`，按包分层（`app.supermarket.glass` 等）。
  W1 起按需拆 `:core:glass` / `:core:data` / `:feature:*`（计划 §2.1 的多模块方案）。
- **依赖方向**：`feature → core:data/designsystem/common → core:network/model`。
  禁止 feature 互依、禁止 core 依赖 feature。

### 2.2 优雅约定（Kotlin 2.5 地道写法）
- **value class** 包标识（`StockKey`），**sealed interface** 表状态，**data object** 哨兵
- name-based destructuring（2.5 默认）、unused-return checker（2.5 默认开）
- **扩展函数**收口格式化；**作用域函数**克制（`apply` 只配构建器）
- **不可变优先**：全 val data class，变更用 `copy()`
- **纯函数下沉**：解析/换算/交易日历无副作用，JVM 可单测
- **协程纪律**：`viewModelScope` 只挂 UI；网络 IO `Dispatchers.IO`；不自造 `GlobalScope`
- **Compose**：`@Immutable` 稳定类；状态提升；`computedStateOf` 高频派生；
  LazyColumn 必须 `key`；不滥用 `LaunchedEffect`
- **测试**：假实现优先于 mock；表驱动协议测试；Turbine 测 Flow

**明确不用**（省得来回争）：
- context parameters / full value classes（实验，等稳定）
- 自造 DSL/框架、reflection、过度泛型抽象
- Room（数据量太小）、Retrofit（文本协议用不上）、KMP（只有一端）

---

## 3. 玻璃：W0 的核心裁决

**现状的「液态玻璃」= 透明卡身 + 自绘八道边缘光学**，不需要 shader：
- Flutter 版 `kSolidBackground = true`（实色底）→ v22 已证**UV 折射在实色底上不可见**
- `bodyMode = clear`、`frost/blur = 0` → 观感全靠 `glass_rim.dart` 的纯 Canvas 描边

**所以 Compose Canvas 就是正解**，AGSL 只是未来要换极光背景时的加分项。

### 3.1 红线（从 `docs/glass-surface-history.md` 直接搬）
`lightIntensity = 0` · `rimLight < 1.0` 且光轴左上 3π/4 · `thickness < 56` ·
`bodyShade = 0` · 白光四项与质感四项成组改 · 涨跌色对比度 ≥4.5:1（基线 L≈0.79）

### 3.2 八道描边的物理配方
① 暗 meniscus（背光侧，两档递减）· ② 冷色散 · ③ 暖色散（错开 2px 成对）·
④ 暗发丝边（最外圈暗，不跟光走）· ⑤ 亮芯（受光面）· ⑥ 亮芯柔尾 ·
⑦ 内侧反光（「厚度」来源）· ⑧ 底部反光（右下角）

**不用模糊**：Flutter 版刻意不 `MaskFilter.blur`（离屏代价）；柔和感靠多档低 alpha 叠。

### 3.3 W0 验收
与 Flutter 版并排真机截图（OPPO PLJ110 / 390×844）：
边缘光学（暗发丝/亮芯/色散/反光）**肉眼不可辨** → G0 过；否则叫停或接受简化。

### 3.4 W7：玻璃面的唯一入口
- **所有玻璃面只走 `glass/GlassSurface.kt`**：`clip → 底膜 → Modifier.glassRim → 内容`
  两层结构，玻璃是背景层。禁止再手写「背景 + 一圈 Border」。
- 圆角只用 `GlassRadius.Card(28)` / `GlassRadius.Sheet(30)`；底膜只用
  `GlassMembrane.CARD(0.76)` / `SHEET(0.93)`，颜色必须是 `GlassPalette.background`。
- 底膜**单色走 `fill: Color`、渐变走 `fill: Brush` 重载**（W11 补）。渐变只给
  Flutter 原本就带 tint 渐变的面板用（出错提示条 `#E6FFE1E1 → #B3FFC9C9`），
  不许拿渐变去「改良」普通卡片——76%/93% 单色膜是对照 Flutter 的定值。
- 详情弹层：`ModalBottomSheet` 容器透明 + 直角 + 无 Material 把手，玻璃是里面
  那张 30 圆角卡；否则容器只圆上两角，整圈边缘光学会被切掉。
- 落地清单 / 基线 / 走查项见 `docs/W7-GLASS.md`。

---

## 4. 协议事实（不许丢，不许「重新设计」）

这是护城河，写死在 `:core:source-*`，其它处不得出现字面量：

| 源 | 端点 | 关键约束 |
| --- | --- | --- |
| 新浪批量 | `hq.sinajs.cn/list=` | **必须 `Referer: https://finance.sina.com.cn`** 否则 403 |
| 腾讯批量 | `qt.gtimg.cn/q=` | `~` 分隔，**下标硬编码**，`29` 是空位不能跳过 |
| 东财美股 | `push2.eastmoney.com/api/qt/ulist.np/get` | 美股补位 |
| 东财搜索 | `searchapi.eastmoney.com/api/suggest/get` | |

- **GBK 用 ISO-8859-1 逐字节透传**（与 Dart `latin1` 1:1），不用 `charset("GBK")`
- 解析签名收 `ByteArray` 不收 `String`；单行脏数据跳过不炸整批
- 单位换算集中一处：腾讯 A 股 手×100、万元×1e4
- 3s 轮询不许更快（服务端缓存）；订阅上限 30；REST 10s；512KB 截断

---

## 5. 阶段进度

| 阶段 | 状态 | 备注 |
| --- | --- | --- |
| **W0 玻璃探针** | **代码完成，待真机截图** | 工程骨架 + GlassRim 移植 + 探针页；`assembleDebug` 通过 |
| W1–2 数据层 | **代码完成** | 源适配 / 轮询引擎 / 存档 / 目录 / K 线加载器（单测覆盖） |
| W3–4 列表 UI | **代码完成**（搜索/订阅管理在 W8 补齐；全量目录在 W9 补齐；页头太极+秒表+角标在 W10 补齐） | 列表卡 + 时段/异常角标 + 无障碍 |
| W5–6 详情/K 线 | **代码完成，待真机** | 详情弹层 + K 线（分时/日线，失败不崩）；G3 走查未做 |
| W7–8 玻璃攻坚 | **W7 代码完成**：列表/详情全部玻璃面 + JVM 基线 4 张；**W8 订阅管理弹层（含搜索）完成**；真机走查待做 | `docs/W7-GLASS.md`、`docs/W8-WATCHLIST.md` |
| W9–10 加固收口 | **W9 第一轮完成**：字号缩放（价格缩放不截断）、对比度护栏、语义合并、启动预热目录；**W10 页头完成**：太极（订阅管理入口）+ 秒表 + 并集时段角标，撤掉 `TopAppBar` 与探针入口；秒表三档降级（原样 / 缩到 0.78× / 角标换行）。263 单测全绿 | `docs/W9-CATALOG.md`、`docs/W9-HARDENING.md`、`docs/W10-HEADER.md` |
| W11–12 真机日用 | **W11 告警条完成**：`FeedStatus.lastError` 接进列表（错误/覆盖缺口 + 重试），红玻璃条 20dp / 0.8 光学 / 渐变 tint（`GlassSurface` 新增 `fill: Brush` 重载）；**W12 静态部分完成**：页头 36 格（6 字号 × 6 时段）+ 列表卡 25 格（5 数据 × 5 字号）矩阵，钉几何不变量（不出屏/不相交/越界/降级边界）并落图；弹层：详情层已抽 `DetailSheetContent` 并做 6 格矩阵，订阅弹层直接复用 W8 的 `WatchlistSheetCard` 做 12 格矩阵（4 状态 × 3 字号，零产品代码改动）；**W12 触控审计**：6 个入口按语义树量命中矩形，清空 28→48、删除 44→48、完成 40→48，「零视觉位移」（空态图逐字节相同），并查证 Compose 无 HitTarget 等价公开 API；真机触控与观感仍欠（无 adb 设备） | `docs/W11-ERROR-HINT.md`、`docs/W12-STATIC-MATRIX.md`、`docs/W12-SURFACE-MATRIX.md`、`docs/W12-DETAIL-SHEET.md`、`docs/W12-WATCHLIST-SHEET.md`、`docs/W12-TOUCH-AUDIT.md` |
| W13 收尾 | **规格锚定完成**：`docs/SPEC.md` 立为唯一规格出处，含 37 条可执行 token（`SpecParityTest` 逐条比对代码真值，任一侧漂移即红）+ 形制规格（玻璃八道描边、版式几何、时段、格式化、数据源）+ 5 条与 Flutter 的已知偏离 + 文件映射；再把两处 Dart 独有行为补进 Kotlin：报价新鲜度（`QuoteFreshness` 5 分钟判决线 + `rememberQuoteStale` 单次定时器 + 读屏「收盘快照」，语义串逐字对齐 Flutter）与测试基础设施升级（8 个测试文件从 junit4 v1 切到 v2，0 处残留）；**编译告警清零**：main 10 条 + test 3 条全部处置完（13 条全部真修，见 §7；依赖同步升到各自最新稳定版，见 §8），`--rerun-tasks` 全量重编 `^w: ` 为 0；292 单测 / 34 套件全绿。删 `super_market-main/` 待真机走查后执行 | `docs/SPEC.md`、`docs/DECISIONS.md` §7 |

> **Rust 试点（旁路，不阻塞主线）**：`supermarket-core-rs/` 实现 `format` + `session` 两块纯逻辑，
> 9 条对照用例全绿（`cargo test`）。结论：技术干净但**不在热路径、收益≈0，不接进 App**；
> 真要下沉应选报文解析与轮询调度。见 `docs/RUST-CORE-PROBE.md`。

---

## 6. W0 构建踩坑（2026-12-10 实测，记下来免得再踩）

| 坑 | 现象 | 解法 |
| --- | --- | --- |
| **AGP 9 内置 Kotlin** | `org.jetbrains.kotlin.android` 插件「与新 DSL 不兼容」直接拒 | **删掉该插件**（kotl.in/gradle/agp-built-in-kotlin）；KGP 版本用根 `buildscript` classpath 钉到 2.5.0 |
| **compileSdk minor** | Compose 1.13.1 要求 compileSdk ≥ 37.1，`"37"` 解析成 37.0 | `compileSdk = 37; compileSdkMinor = 1` |
| **RRect 改名** | Compose 1.13 里 `RRect` / `drawRRect` 不存在 | 用 `drawRoundRect(color/brush, topLeft, size, cornerRadius, style)`，均匀圆角足够 |
| **JDK 21 toolchain** | 本机只有 17，Hilt 的 javac 报「无效的源发行版：21」 | 挂 `foojay-resolver-convention` 自动下载 21，且**用它跑 Gradle**（Hilt 的 javac 跟 Gradle JVM 走，不跟 Kotlin toolchain 走） |
| **Hilt 2.61 vs Kotlin 2.5.0** | `Provided Metadata instance has version 2.5.0, while maximum supported is 2.4.0` | `resolutionStrategy.force("org.jetbrains.kotlin:kotlin-metadata-jvm:2.5.0")`。2.5.0 才发布 8 天，Hilt 注解处理器没跟上 |
| **Roborazzi 1.51 vs AGP 9** | `Extension of type 'TestedExtension' does not exist` | W0 不需要截图测试，先摘掉；W7 再回来升到兼容版 |

**JDK 统一口径**：本机跑 Gradle 必须用 `C:\Users\Administrator\.gradle\jdks\eclipse_adoptium-21-amd64-windows.2`
（toolchain 下的 21）。用 17 跑会挂在 Hilt javac。

**命令**：
```bash
export JAVA_HOME=/c/Users/Administrator/.gradle/jdks/eclipse_adoptium-21-amd64-windows.2
export PATH="$JAVA_HOME/bin:$PATH"
/c/Users/Administrator/Downloads/super_market/supermarket-native/gradlew \
  -p /c/Users/Administrator/Downloads/super_market/supermarket-native :app:assembleDebug
```

---

## 7. 编译告警清零（2026-12-11）

口径：`./gradlew.bat :app:assembleDebug :app:testDebugUnitTest --rerun-tasks` 全量重编，
日志里 `^w: ` / `^e: ` 均为 0 行（main 10 条 + test 3 条，共 13 条），全部真修。原先第 1 条是「有据保留」，依赖升级后（material3 1.5.0）已迁到新 API，见 §8。

| # | 位置 | 告警 | 处理 |
| --- | --- | --- | --- |
| 1 | `MainActivity.kt:91/99` | `rememberModalBottomSheetState` 已弃用 | 迁到 `rememberBottomSheetState(SheetValue.Hidden)`。两点：① 必须先升 material3（BOM 2026.12.00 里是 1.4.0，1.5.0 才有这个函数，§8 单钉）；② 1.5.0 的形参是 **`enabledValues`（白名单）**，不是 `skippedValues`（黑名单）——订阅弹层要从「跳过半展开」翻成 `enabledValues = setOf(Hidden, Expanded)` |
| 2 | `common/MarketHolidays.kt:175` | `monthNumber` / `dayOfMonth` | `date.month.number` + `date.day`。**踩坑**：0.7.1 的 `Month.number` 是 `MonthKt` 里的扩展属性（`getNumber`），不写 `import kotlinx.datetime.number` 就报 Unresolved reference |
| 3 | `net/HttpClient.kt:189` | 对非空 `ResponseBody` 的多余安全调用 | OkHttp 5 的 `response.body` 非空，删掉 `?.` 与整段 null 分支 |
| 4 | `net/HttpClient.kt:225` | `Redundant call of conversion method` | `limit - buffer.size` 是 Int 减 Long，结果本就是 Long，去掉 `remaining.toLong()` |
| 5 | `store/KlineLoader.kt:90` | `List<IntradayPoint>` 未检查转换 | `(cache[key]?.value as? List<*>)?.mapNotNull { it as? IntradayPoint }`。注意 `_Entry.value` 的静态类型是 `Any`（一个 LRU 同时存日线和分时），不是 `List<*>` |
| 6 | `ui/QuoteListPage.kt:60` | `LocalLifecycleOwner` 搬家 | 改 `androidx.lifecycle.compose.LocalLifecycleOwner`（lifecycle 2.11.1 已提供） |
| 7 | `ui/WatchlistSheet.kt:81` | `hiltViewModel` 搬家 | 改 `androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel`；`hilt-lifecycle-viewmodel-compose` 已由 `hilt-navigation-compose` 1.3.0 传递进来，**未改依赖** |
| 8 | `ui/WatchlistSheet.kt:265` | 旧 `BasicTextField(value/onValueChange/decorationBox)` | 迁到 `state` 版：`rememberTextFieldState(query)`；打字经 `snapshotFlow { state.text }.drop(1)` 转成 `onQueryChange`；外部改写用 `LaunchedEffect(query)` 判等后 `setTextAndPlaceCursorAtEnd`（两边写前判等，不会互相打架）。`singleLine` → `TextFieldLineLimits.SingleLine`，`decorationBox` → `TextFieldDecorator`（inner 变成无参 lambda），占位与「清空」按钮改判 `state.text` |
| 9 | `common/TradingDayTest.kt:206` | `kotlinx.datetime.Instant` 已弃用 | 改 `kotlin.time.Instant`（0.7 起前者是废弃 typealias，同一类型） |
| 10 | `feed/FakeHttp.kt:30` | 覆写参数名与超类型不一致 | `uri` → `url`，对齐 `HttpGet.get(url, headers)` |
| 11 | `net/HttpClientTest.kt:53` | 非空接收者上的多余 `!!` | 去掉 |

**第 8 条（唯一有行为风险的）的证据链**：

- 视觉：`docs/glass-baselines/w12/` 23 张里 21 张逐字节相同；余下 2 张是页头 3.0× 的
  `auction` / `preopen`，今日改动不在这条渲染路径上（该项差异来源待查，未做归因）。
- 行为：新增 `WatchlistSearchFieldTest`（2 条）——一条断言「打字 → `onQueryChange` → ViewModel 回灌的
  query 对上」，一条断言「点清空 → 通知空串 → 占位文案真的回来」。矩阵截图对这两件事**完全没有分辨力**
  （像素一样、回调断掉也看不出来），所以必须单独立案。

**结果**：292 单测 / 34 套件 / 0 失败，APK 13.84MB（`app/build/intermediates/apk/debug/app-debug.apk`）。

---

## 8. 依赖盘点（2026-12-11，逐条对过官方 maven-metadata）

口径：只认**稳定版**（排除 alpha/beta/rc/dev/SNAPSHOT）。版本号来源不是记忆，是当场拉的
`maven-metadata.xml`：Google Maven（`dl.google.com/dl/android/maven2`）、Maven Central（`repo1.maven.org`）、
`services.gradle.org/versions/current`。

| 组件 | 升级前 | 现版本 | 是否最新 |
| --- | --- | --- | --- |
| Gradle | 9.9.3 | **9.9.4** | 是 |
| AGP | 9.5.3 | 9.5.3 | 是 |
| Kotlin (KGP) | 2.5.0 | 2.5.0 | 是 |
| KSP | 2.3.15 | 2.3.15 | 是 |
| Compose BOM | 2026.12.00 | 2026.12.00 | 是 |
| material3 | 1.4.0（BOM 定的） | **1.5.0（单钉）** | 是 |
| activity-compose | 1.12.0 | **1.13.0** | 是 |
| lifecycle-* | 2.11.1 | 2.11.1 | 是 |
| core-ktx | 1.19.0 | **1.19.1** | 是 |
| okhttp / mockwebserver | 5.3.0 | **5.5.1** | 是 |
| kotlinx-serialization-json | 1.13.0 | 1.13.0 | 是 |
| kotlinx-datetime | 0.7.1 | **0.8.0** | 是 |
| Hilt | 2.61 | 2.61 | 是（有强制项，见下） |
| hilt-navigation-compose | 1.3.0 | **1.4.0** | 是 |
| junit | 4.13.2 | 4.13.2 | 是 |
| robolectric | 4.16 | **4.18.1** | 是 |
| turbine | 1.2.1 | 1.2.1 | 是 |
| kotlinx-coroutines-test | 1.10.2 | **1.11.0** | 是 |
| roborazzi | 1.51.0 | **1.81.0** | 是（plugin 仍未挂，只占目录条目） |
| material-icons-core | 1.7.8 | 1.7.8 | 是（该 artifact 已冻结，1.7.8 就是终点） |
| desugar_jdk_libs | —（没有） | **2.1.5** | 是（`lintRelease` 逼出来的，见 §9） |

**两处「不跟随」是刻意的**：

1. **Hilt 2.61 + `force("kotlin-metadata-jvm:2.5.0")`**：2.61 已是最新，但它的注解处理器只认到
   Kotlin 2.4 的元数据，而 KGP 钉在 2.5.0。强制项在 `app/build.gradle.kts` 末尾，等官方放开再删。
2. **`composeUiTest = "1.13.1"` 是死条目**：没有任何 lib 引用它（ui-test 版本由 BOM 统一），留着不生效；
   清理属于独立的目录卫生动作，这次不动。

**升级后的验证**（不是「应该没事」，是真跑）：

- `:app:compileDebugKotlin` / `:app:compileDebugUnitTestKotlin`：0 error、0 warning。
- `:app:testDebugUnitTest`：**292 单测 / 34 套件 / 0 失败**。
- `:app:assembleDebug`：APK **13.91MB**（升级前 13.84MB，material3 1.5.0 带来 +70KB）。
- 视觉基线：`docs/glass-baselines/w12/` 23 张里 21 张逐字节相同（material3 换版没有动到玻璃与版式）；
  余下 2 张仍是页头的 `auction` / `preopen`，这轮改动不在这条渲染路径上。

**环境坑（这台机专属，跟依赖无关）**：本机物理内存 13.9GB，Gradle daemon `-Xmx4g` 起不来——
`hs_err_pid*.log` 里是 `Native memory allocation (mmap) failed ... G1 virtual space`，物理只剩 1.8GB。
全量构建请带 `--max-workers=2`，或先 `gradlew --stop` 掉旧 daemon；`gradle.properties` 保持 4g 不动。

---

## 9. Release 构建（2026-12-11）

**产物**：`dist/supermarket-2.0.0-alpha01-release.apk` —— 1.48MB，SHA-256
`CC632E26A5B424770C2686B6CF2380B48A97EBC053279EA5338C54C68E0E11B3`。
`versionCode 1` / `versionName 2.0.0-alpha01` / `applicationId app.supermarket` /
minSdk 24 / targetSdk 37 / 只含 `arm64-v8a`（`gradle.properties` 的 `android.injected.build.abi`）。
R8 full mode + `shrinkResources`，单 dex ≈ 2.5MB（压缩后 1.4MB），mapping 33MB 在
`app/build/outputs/mapping/release/mapping.txt`。

**签名：当时是 debug key**（`keystore.properties` 不存在，回落 `signingConfigs.debug`）。
该状态已被 §10 取代：现在用新建的 release 身份签，详见下一节。

**`lintRelease` 首跑 41 errors，全是 `NewApi`**——这不是 lint 洁癖，是真会在 Android 7.x 上崩：

| 触发点 | 原因 | 修法 |
| --- | --- | --- |
| `java.time.*`（`Format.kt`、`BeijingClock`、`MarketSession` 等 23 处） | kotlinx-datetime 在 JVM 上落到 `java.time`，而它 API 26 才有 | 开 **core library desugaring**（`desugar_jdk_libs 2.1.5`）；41 → 14 |
| `java.nio.file.Files.move` / `File.toPath`（`JsonFileStore` 14 处） | 原子写用了 nio，**脱糖库不覆盖 `nio.file`** | 删掉 nio，改 `File.renameTo`（Android 上就是 `rename(2)`，覆盖且原子，等价 `ATOMIC_MOVE`）；14 → 0 |

`JsonFileStore` 这轮踩了两个坑，都留在代码注释里：

1. **纯 `renameTo` 在 Windows 上不能覆盖已存在文件**：改成纯 renameTo 后
   `write then read round-trips` 等 3 条单测直接红（JVM 单测跑在 Windows）。
2. **失败路径不能「先删目标再拷贝」**：第一版写成 `if (!renameTo) { to.delete(); copyTo(...) }`，
   把「目标是个目录」的失败也吞了 —— `write failure restores previous value` 变红。
   最终形态：`renameTo` 优先；失败且**目标确实是普通文件**时才删了再 rename；其余原样抛
   （调用方靠异常回滚内存缓存）。

**验收**：`lintRelease` 0 error / 7 warning（2 个 unused 的 probe 文案、`EmptySuperCall`、
`ModifierParameter`、`FrequentlyChangingValue`、`ConfigurationScreenWidthHeight`、`DataExtractionRules`）；
`testDebugUnitTest` 292 / 34 / 0；`assembleRelease` 通过。

**没验的（明确记账）**：

- **真机安装与运行**：R8 之后的 kotlinx.serialization 反序列化、Hilt 组件、以及脱糖后的
  `j$.time.*` 在 API 24/25 上的实际行为，都只有静态证据（dex 里能查到 `j$/time/Instant`、
  `j$/time/ZoneId`，`j$/nio/file` 已归零）。
- **签名**：当时仍是 debug key；已由 §10 换成新 release 身份。

**环境坑**：这台机 free RAM 常年 <1GB。`:app:testDebugUnitTest` 曾报
`Failed to transform icu4j-79.1.jar / nativeruntime-dist-compat-1.0.20.jar` ——
不是 jar 坏（解压校验过，309/5877 个 entry 正常），是 `JavaResCompressionTransform`
在 157MB jar 上耗尽内存。构建前先 `Get-Process java | Stop-Process`，
并带 `--max-workers=1` + `-Dorg.gradle.jvmargs=-Xmx3g`。

## 10. Release 签名：新身份（2026-12-11）

### 旧身份无法复现

1.0.8+36 那个 release 包是**真实证书**签的：
`CN=iloat20, OU=super_market, O=iloat20, C=CN`，
SHA-256 `257fe86f…b97364`（SHA-1 `79aec812…3554`）。
但承载私钥的 keystore 在这台机器上已经不存在，取证范围与结果：

- `dir /s` 全盘 `*.jks` / `*.keystore`：只有 milan 系 5 个、`Android debug`
  （`34587e19…`，与 1.0.8 的证书不同）、Gradle 配置缓存 keystore、jks-js / Xamarin / Godot
  的示例或 debug keystore。
- Flutter 工程 `android/` 下只有 `build.gradle.kts` 与 `.gitignore`，没有 `keystore.properties`，
  也没有任何 `.jks`（其 `.gitignore` 明确排除 `**/*.jks`、`keystore.properties`）。
- 原始压缩包 `super_market-main.zip`（293 项）：只有 APK，没有 keystore。
- 该工程 `git log --all` 从未提交过 `*.jks` / `*.keystore` / `keystore.properties`。
- 云主机 `/home/user` 下亦无。

结论：**私钥不可恢复**。旧签名身份到此为止，Kotlin 版换新身份。

### 新身份

- keystore：`supermarket-native/keystore/supermarket-release.jks`
  （PKCS12，RSA 4096，有效期 10950 天，alias `supermarket`）
- 主体沿用同一套标识：`CN=iloat20, OU=super_market, O=iloat20, C=CN`
- 证书 SHA-256 `175155ad7c0e803942d2e94e8b1e2e847239fc1a59ed8987b800a50439864823`
  （SHA-1 `d72eb57c5560f9636bf4488175a3f5bae67a6eed`）
- 口令写在 `supermarket-native/keystore.properties`（`storeFile` / `storePassword` /
  `keyAlias` / `keyPassword`），随机生成；`build.gradle.kts` 已有读取逻辑，
  文件存在即自动建 `signingConfigs.release`，不存在仍回落 debug。
- 备份：`C:\Users\Administrator\Documents\supermarket-keystore-backup\`
  （`supermarket-release.jks` + `keystore.properties`）。
- `.gitignore` 新增 `keystore.properties` / `keystore/` / `*.jks` / `*.keystore`。

### 版本号

`versionCode` 由 `1` 改为 `37`：Flutter 线最后一个是 36，保持单调，避免将来
`INSTALL_FAILED_VERSION_DOWNGRADE`。`versionName` 定为正式版 **`2.0.0`**
（初版曾用 `2.0.0-alpha01` 出过一版测试包，该包已从 `dist/` 移除，未对外分发）。

### 产物与验收

- `dist/supermarket-2.0.0-release.apk`，1.48MB，
  SHA-256 `8A1719475D8ECD44158CCF9803C914AB9093915971363EC9AC139B8F175BAC20`
- `apksigner verify --print-certs`：Verifies；v2 方案通过（v1/v3 未启用，minSdk 24
  只需 v2）；单签名者；证书 DN 与 SHA-256 如上。
- `aapt2 dump badging`：`app.supermarket`，versionCode 37 / versionName 2.0.0，
  targetSdk 37，arm64-v8a，label「超级市场」，无 `application-debuggable`。

### 代价（必须记住）

签名与 1.0.8 不同，同包名覆盖安装会 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。
**装这个包必须先卸载旧 Flutter 版**，本地自选股/缓存在应用私有目录，卸载即丢。
要保住数据只有一条路：找回旧 keystore。

## 11. 图标与「安装包是测试版本」修复（2026-12-11）

### 症状

用户装 2.0.0 包，ColorOS 报「安装失败 / 安装包是测试版本，请联系开发者」，
且应用图标是系统默认的安卓机器人。

### 根因一：`android:testOnly="true"`

`gradle.properties` 里写着 `android.injected.build.abi=arm64-v8a`。只要出现任意
`android.injected.*` 属性，AGP 就把这次构建判为「IDE 注入的临时包」，
在合并清单里自动加 `android:testOnly="true"`——国产 ROM 安装器见到这个位直接拒装。
它和 debug 签名无关，也和 `debuggable` 无关。

修法：删掉该属性，ABI 限定改到 `defaultConfig.ndk.abiFilters += "arm64-v8a"`。
复验：`aapt2 dump xmltree --file AndroidManifest.xml` 里已无 `testOnly`。

### 根因二：图标从未接上

native 工程的 `res/` 只有 `values` / `xml` 两个目录，清单写的是
`android:icon="@android:drawable/sym_def_app_icon"`（系统默认图标），
Flutter 版那套图标资源根本没迁过来。

从 `super_market-main/android/app/src/main/res/` 原样搬入（逐字节一致，`Get-FileHash` 比对过）：

- `mipmap-{m,x,xx,xxx}h?dpi/ic_launcher.png` 五档 legacy 位图（白圆底 + 蓝鲸负空间）
- `mipmap-anydpi-v26/ic_launcher.xml` 自适应图标（背景 `@android:color/white`、
  前景与 monochrome 都用 `@drawable/ic_launcher_foreground`）
- `drawable-nodpi/ic_launcher_foreground.png`（108dp 画布 432px 前景）

清单改为 `android:icon="@mipmap/ic_launcher"`。

复验：`aapt2 dump resources` 中 `0x7f0a0000 mipmap/ic_launcher` 下挂
mdpi/hdpi/xhdpi/xxhdpi/xxxhdpi 五张 PNG + `anydpi-v26` 的 XML；
`badging` 的 `application-icon-*` 全部解析到自适应图标。

### 顺手记下的构建坑

AGP 9 的正式产物在 `app/build/outputs/apk/release/app-release.apk`。
`app/build/intermediates/apk/release/app-release.apk` 是**上一次**的旧文件，
时间戳不会跟着 `assembleRelease` 更新——之前交付就是从这里拷的，
差点把带 testOnly 的旧包再发一遍。以后只认 `outputs/apk/release`。

### 产物

- `dist/supermarket-2.0.0-release.apk`，1.50MB，
  SHA-256 `DD6A25C562782EFB062353A75B5F02FF3A7ED7A58F3569DF006AF56E1D368895`
- 签名复核：v2 通过，单签名者，证书 SHA-256 `175155ad…864823`
- 清单复核：无 `testOnly`、无 `debuggable`，`versionCode 37 / versionName 2.0.0`，
  `native-code: arm64-v8a`

## 12. 旁路通道 `app.supermarket.dev`（2026-12-11）

现象：即便用户已在主用户卸载「超级市场」，安装 2.0.0 仍报
「安装失败 / 已安装了签名冲突的应用」。同一包名 + 不同证书，PM 直接拒装；
卸载后仍报错，说明残留藏在分身 / 多用户 / 私密空间之一，非界面能清。

为了不再阻塞真机走查，加了一条构建期开关（不引入 productFlavor，避免
`testDebugUnitTest` 等任务名被拆成按 flavor 的变体）：

```kotlin
val devChannel = (project.findProperty("devChannel") as String?)?.toBoolean() == true
applicationId = if (devChannel) "app.supermarket.dev" else "app.supermarket"
versionName  = if (devChannel) "2.0.0-dev" else "2.0.0"
```

- 正式包：不带属性，仍是 `app.supermarket` / `2.0.0`
- 旁路包：`.\gradlew.bat :app:assembleRelease -PdevChannel=true`
- 产物：`dist/supermarket-2.0.0-dev.apk`，1.50MB，
  SHA-256 `F169DD872D472BF636F9590914A74214584F40B4D5E560441CEA3D8778321975`
  包名 `app.supermarket.dev`、版本 2.0.0-dev、无 testOnly、图标同名、同证书签名

坑：改 `applicationId` 会让 KSP 快照与 `BuildConfig.java` 对不上，
报 `Number of loaded files in snapshots differs`。删 `app/build/kspCaches`
与 `app/build/generated/source/buildConfig` 后重建即可。

真机验收用旁路包；正式包要等残留用 `adb shell pm list packages --user ALL`
定位后按 user 卸载，再装 `dist/supermarket-2.0.0-release.apk`。

---

## §13 玻璃观感第三次返工的根因：形状，而不是描边（2026-12-11）

用户三次判否（"不如原来的" / "还是这样" / "没有液态玻璃质感"）。拿原版真机截图
`super_market-main/docs/preview/device/27-glass-v21-restored.png` 逐像素对照后，
差异在四件事上，没有一件是"描边不够亮"：

1. **形状**：原版是超椭圆（`LiquidRoundedSuperellipse(28)`，曲率连续），
   我们一直用 `RoundedCornerShape`（正圆弧，直边接点曲率突变）。
2. **边缘是面不是线**：原版是 10dp 宽、明暗连续的斜面；我们是 1.6dp 硬白芯。
3. **卡身有明度梯度**：原版上白下暖；我们是与页面同色的平板。
4. **有柔和悬浮阴影**：原版明显浮起；我们贴在同色底上（无阴影）。

### 落地

- `glass/GlassShapes.kt`（新）：`GlassSquircle`（|u|^4+|v|^4 四分之一曲线，
  18 段折线/角）+ `SquircleShape`（Compose `Shape`，`clip`/`background`/`shadow` 通用）。
- `glass/GlassRim.kt`（重写）：斜面沿深度分 7 档（alpha 1.0→0.2）+ 3 档柔尾，
  每档乘"左上→右下"方向渐变（受光近白、背光收暖灰）；保留 1.3dp 受光角光泽、
  0.11 外沿发丝、右下 1.2dp 环境反光。仍然**不用模糊**。
- `glass/GlassSurface.kt`：形状换成 `SquircleShape`；新增 `GlassFills.card()`
  （白 0.62→0.48→暖 0.30 竖向渐变）与 `GlassFills.sheet()`。
- `ui/QuoteTile.kt`：卡片改走 `GlassFills.card()` + `shadow = 10.dp`。
- 详情弹层 / 订阅弹层：底膜改 `GlassFills.sheet()`（顶亮底实，仍 93% 挡住背后列表）。

### 验证

- `GlassSurfaceRenderTest` 12 条全绿；自检阈值 300→200（边缘已不是纯白亮芯，
  299 卡在噪声边缘；该断言只是"玻璃有没有画上去"的冒烟）。
- 全量：34 套件 / 292 条 / 0 失败。
- dev 包 `dist/supermarket-2.0.0-dev.apk`，1.50MB，SHA-256
  `6E783D658B4BDCC3408D8C8717A90B476256F6B9708C24847DC678EB79DD898E`。

## §14 W15：接 Kyant0/Backdrop 做「真折射」液态玻璃

**问题**：W14 的自绘斜面已经把「像玻璃」做到 Canvas 的上限，但缺了液态玻璃的
签名特征——**边缘把背后的内容掰弯、带色散**。这一层纯 Canvas 做不到。

**取舍**：改用 [io.github.kyant0:backdrop:2.0.2](https://github.com/Kyant0/AndroidLiquidGlass)。
`rememberLayerBackdrop()` 把极光底拍成可采样层，卡片用 `drawBackdrop` 采样后叠
`vibrancy → blur(2dp) → lens(14dp, 28dp, depth, chromatic)`，与 iOS 的渲染顺序一致。

**踩到的三个硬约束**：
1. `backdrop 2.0.2` 的 AAR metadata 要 `compileSdk 37.2`（37.1 会被
   `checkAarMetadata` 直接拦死）→ `compileSdkMinor = 1 → 2`。
2. `layerBackdrop()` 只认 `LayerBackdrop`，不是 `Backdrop`（编译期报
   ARGUMENT_TYPE_MISMATCH）→ `LocalGlassBackdrop` 的类型跟着改。
3. `lens()` 拿 `CornerBasedShape` 读 `minCornerRadius`；W14 的 `SquircleShape`
   是 `Outline.Generic`，角上会按圆角算 → 新增 `SquircleCornerShape`，把
   **同一条** `|u|⁴+|v|⁴` 曲线包成 `CornerBasedShape`，`clip`/`background`/`lens`
   共用一份 outline（圆角一个像素都没退）。

**降级链**：`RenderEffect` 要 API 31，`lens`（RuntimeShader）要 API 33。
低于门槛就不挂 backdrop，退回 W14 斜面；minSdk 24 不变。卡身白膜也因此分两档：
有折射 0.14/0.10/0.06，无折射 0.26/0.18/0.12（白膜给厚了会把折射糊掉）。

**验证**：`compileDebugKotlin` 绿；`testDebugUnitTest` 34 套件 / 292 用例 / 0 失败；
渲染基线 `w7-01-list-detail.png` 版式未回退。

**产物**：`dist\supermarket-2.0.0-dev.apk`，1.51 MB，
SHA-256 `CEFDB1669676EC6155E9864D48E78123C3D949DDFACBBE59A88698CB59EE84FE`，
包名 `app.supermarket.dev` / versionCode 37 / versionName 2.0.0-dev。

## §15 W16：把「鼓包」压回去（真机第二轮）

**现象**：W15 出包后在真机上，卡片轮廓被掰成不规则鼓包，边缘糊出光晕，用户判「形状太奇怪」。

**根因**：直接照抄 Kyant 官方 catalog 的按钮参数 `lens(14dp, 28dp, depthEffect = true,
chromaticAberration = true)`。那套参数是给 40dp 高胶囊调的；放到 110dp 高、28dp 圆角的
卡片上，28dp 的折射量把整圈边缘往里吸，`depthEffect` 再挤出立体感，轮廓就变形了。
叠加库默认的宽高光 + 我们的 `glassRim` 厚斜面 + Compose 投影，一共三层光边 = 双轮廓。

**改法**：
- `lens(6dp, 10dp, depth = false, chromatic = false)`：只掰边缘很薄一条；
- `blur 2dp → 1dp`：避免磨砂化；
- 显式接管 `highlight(1dp / 0.5)`、`shadow(0)`、`innerShadow(3dp / 0.12)`：
  外投影只由 `Modifier.shadow` 出，杜绝双轮廓；
- 有折射时 `glassRim` 的自绘斜面乘 0.25，只当一条发丝亮边；
- 卡身薄膜 0.14/0.10/0.06 → 0.10/0.07/0.05，`onDrawSurface` 白膜 0.08 → 0.05：
  透明度提上去，底色才透得出来。

**验证**：`compileDebugKotlin` 绿；`testDebugUnitTest` 292/292 通过。

**产物**：`dist\supermarket-2.0.0-dev.apk`，1.51 MB，
SHA-256 `40DE5EFD0CC7628308F77FC0BD70894AAE25305EC4B1F90687BE480300EF0DE5`。

## §16 W17：读库源码，修掉三个「把玻璃做没了」的结构性 bug

**现象**：W16 出包后卡片是「平板 + 一圈离卡 6px 的浅色框」，用户判「还是很奇怪，没有液态玻璃质感」。

**取证**：拉 `DrawBackdropModifier.kt` 源码，修饰符链是
`innerShadow → shadow → highlight → 采样层 → content`。三个 bug 由此看清：

1. `highlight` 画在采样层**下面**，而不透明的背景采样会把它盖死——我们那 1dp/0.5 的亮边
   从来没显示过，边光只能靠 `glassRim`。
2. 模糊会给采样层加 `padding`，而这一层**不受 shape 裁剪**；卡外因此多出模糊带边界
   （真机上那条幽灵描边，JVM 基线里也能复现：像素采样到卡外 1px 亮带 + 10dp 渐变）。
3. `.background(fill)` 排在折射层**之后**，等于给玻璃糊了层奶白——顺序应当是
   采样 → 薄膜 → 内容。

**改法**（`LiquidGlass.kt` / `GlassSurface.kt`）：
- `highlight/shadow/innerShadow` 全传 `null`（它们只产生卡外残边）；
- 去掉 `blur`，`padding` 归零；`lens(8dp, 14dp, depth=false)`；
- `clip` 提到折射**之前**，整块玻璃被裁进卡片轮廓；
- 卡身薄膜改由 `onDrawSurface` 画，夹在采样层与内容之间；
- `SquircleShape`（clip/shadow）与 `SquircleCornerShape`（lens 专用）分开用，同一份几何——
  把 CornerBasedShape 交给 `Modifier.shadow` 会在卡外多画一圈矩形投影边。

**背景**：卡身只剩 9% 白膜后，「有没有玻璃」几乎全看背后有什么。极光底从 8 团 0.08~0.2 的
低透明度雾，改成与 Flutter 原版真机图 `docs/preview/device/01-list.png` 同档的配方：
桃橙核心 0xA6、桃 0x8C、玫瑰 0x66、紫 0x5C、金 0x66、奶油 0x59，白纱 0x12。仍无绿色。

**边光**：受光角光泽 0.62 → 0.42、外沿发丝 0.11 → 0.07，往原版那种「软边」靠。

**验证**：292/292 单测通过；渲染基线 `w7-01-list-detail.png` 已呈现「桃橙→薰衣草」的背景与
半透明卡片（JVM 无 GPU，画不出 lens，只能验版式与配色）；冒烟阈值 300→120（边光变软，
纯白像素实测 133），探针图单独 6。

**产物**：`dist\supermarket-2.0.0-dev.apk`，1.51 MB，
SHA-256 `676548B2BEE3515A751BB0095D9397F0BFEE64D92DC9781F2B48C7A246ABC8DE`。

## §17 W18：让「透明」读得出来（而不是染成同色）

**现象**：W17 出包后卡片是一整片桃色板，用户判「卡片玻璃要透明」。

**根因三件事**：
1. `vibrancy()` 在库里就是 `colorControls(saturation = 1.5)`——玻璃比背景**更饱和**，
   读成「染色塑料」。真实玻璃透过去只会比背后**暗一点点**，不会更艳。
2. 卡身白膜 0.09 让卡整体比背景**亮 5~6 个灰阶**，正好是「实色卡」的特征。
3. 背景 8 团雾直径 700~1400dp，落在单张卡（110dp）范围内几乎是平的——
   **没有位移可透**，透与不透长得一样。

**改法**：
- 效果：`vibrancy()` → `colorControls(brightness = -0.05f, contrast = 1f, saturation = 1.02f)`；
- 卡身：0.08/0.05/0.03 → 0.045/0.03/0.015（净效果 ≈ 与背景同色，略暗）；
- 背景：追加 4 团 300~380dp 的局部小块（暖橙/玫瑰/紫/金），单张卡内部就能看出左右明暗；
- 边光：受光角光泽 0.42 → 0.55（卡身淡了，边就是唯一存在的证据）。

**验证方式升级**：渲染基线现在**真的建 backdrop**，走与真机同一条路径
（`rememberGlassBackdrop` + `layerBackdrop` + `drawBackdrop` 采样 + `onDrawSurface` 薄膜 + 裁剪），
所以 JVM 也能验「卡里颜色 = 卡外背景」。JVM 软渲编译不了 lens 的 SkSL
（`cannot swizzle value of type 'shader'`），`supportsLiquidLens` 因此额外排除
`Build.FINGERPRINT == "robolectric"`；其余效果照跑。

**验证**：292/292 通过；基线 `w7-01-list-detail.png` 中卡片与背景同色、只剩亮边与投影
（此前是明显的浅色板）。

**产物**：`dist\supermarket-2.0.0-dev.apk`，1.51 MB，
SHA-256 `1BEDA4A13A11DEE63B0EDA9D81D21098AE937052B7DE16CA48E1FBF1CC5EE211`。

## §18 W19：切回 Flutter 原版玻璃（撤掉 lens 折射）
- 结论：Kyant 的 lens 本质是「按半径量把边缘像素往内吸」，我们卡片只有 110dp 高、圆角 28dp，
  任何可感知的 refractionAmount 都会把矩形轮廓掰成鼓包（W15 的 28dp 鼓包、W16 的 10dp 幽灵框都验证过）。
  iOS 26 的液态玻璃在大面积面板上也不是靠折射成像的，靠的是「厚边缘渐变 + 半透明膜 + 柔投影」。
- 改动：MainActivity 不再注册 backdrop（rememberGlassBackdrop / LocalGlassBackdrop / glassBackdropLayer 三行注释保留），
  AuroraBackground 回到 W14 配方（Veil 0x2EFFFFFF、MIST_GAIN 1.0、8 团低透明度雾），
  GlassSurface 走 backdrop==null 分支：超椭圆 + 0.26/0.18/0.12 厚膜 + 满强度 rim + 8dp 软阴影。
- 基线：GlassSurfaceRenderTest 同步回退到无 backdrop 路径（避免基线展示真机不存在的渲染），全部 292 条通过。
- 产物：dist/supermarket-2.0.0-dev.apk SHA-256 54836508EA2343FDA45980487A3EFA8E0AFCF24F57061CB0700DF1B493907B3D


## §19 W23：卡片材质切到 haze-glass（Kyant lens 退役）

**起因**：用户要求把 milan-music 的液态玻璃接进本工程，整体换掉现有卡片材质。

**判断**：Kyant 的 `lens` 与 haze 的 `GlassStyle.clear` 是同一种架构（采样背景层再合成），
差别只在采样之后：前者按 `refractionAmount` 把边缘像素往内吸，在 110dp 卡 / 28dp 圆角上
必然把轮廓掰弯（W15/W16 实测）；后者是 28dp 折射带 + 边缘二次折射，位移发生在带内。
milan-music 已用这套参数在真机收敛，口径与本工程 W17/W18 一致（透明必须透出背景）。

**取舍**：
- 卡片走 haze；`GlassStyle.clear` 之上把白点/对比度/镜面/菲涅尔/edgeShadow/rimHighlight/
  edgeOutline 全部归零 —— 只在边界留光学，不画任何边。
- 形状换 `ContinuousRoundedCornerShape(radius, 0.6)`：haze 的 `shape()` 只认它和
  RoundedCornerShape，且材质边界必须与 clip 逐像素一致。
- 极光底回归并挂 `hazeSource`（W21 的豆腐白平底上折射无内容可弯）。
- 降级路径完整保留：没有 `LocalGlassHaze`（Robolectric 基线、API<31、`haze=false`）时仍走
  W14~W22 的超椭圆 + rim，`GlassSurfaceRenderTest` 因此零改动。
- **弹层不换**：`ModalBottomSheet` 在 `ModalBottomSheetDialogWrapper` 的独立窗口里，采不到
  主窗口的 source，详情/订阅弹层显式 `haze = false`。ErrorHint 的红 tint 不透明度已到 90%，
  同理保留旧材质。

**验证**：`:app:compileDebugKotlin` 绿；`:app:testDebugUnitTest` 298/298；细节见
`docs/W23-HAZE-GLASS.md`。

**产物**：`dist/supermarket-2.0.0-w23-haze-debug.apk`，15.55 MB，SHA-256 `339261189B8706020E53F0E8F4DC291605045CD3E2794CE20277349A2E1ABB81`（真机观感待走查，参数调整走 `optics`）。


## §19（W24）弹层也走 haze：把弹层搬回主窗口

**用户要求**：卡片已经是液态玻璃了，「弹层也用 haze」。

**根因**：`GlassSurface(haze = true)` 的硬约束是「玻璃与 `hazeSource` 同窗口、且是兄弟节点」。
`ModalBottomSheet` 跑在独立 Dialog 窗口里，采不到主窗口的极光底 —— 所以 W22 之前
详情/订阅弹层只能 `haze = false`，退回 93% 厚膜 + 自绘斜面，和列表卡不是一套材质。

**改法**：
1. 新增 `ui/GlassSheetHost.kt`：同窗口覆盖层，自己承担遮罩点击关闭 / 返回键 / 进出场
   （`offset {}` 布局期位移，不用 `graphicsLayer { translationY }` —— haze 按窗口坐标采样，
   祖先带 layer 变换会错位）。遮罩仍是 Flutter A05 的 `0x240B1220`。
2. `QuoteDetailSheet` / `WatchlistSheet` 去掉 `sheetState` 形参，外壳换成 `GlassSheetHost`；
   内容卡 `haze = true`，`GlassFills.sheet(haze = true)`（0.52 → 0.45 → 0.40 竖向白膜）——
   背后是真模糊，膜只负责压住文字；给到 0.7 以上就把折射糊成奶白（W19 的病）。
3. 弹层卡 `shadow = 0.dp`：贴屏幕下沿、盖在半透明遮罩上，投影只多一圈脏边。
4. 降级判定收口成 `LocalGlassHaze.current != null && supportsGlassHaze`：Robolectric 与
   API < 31 仍走 93% 厚膜 + 自绘斜面，**渲染基线继续展示测试真正跑的那条路**。
5. `DetailSheetOpenTest` 改成断言标题真的被测量（外壳换了、`SheetState` 没了）。

**放弃**：`ModalBottomSheet` 的手势拖拽。代价是弹层不能再「下滑关闭」，但换来的是
卡片与弹层同一套折射材质 —— 用户对「弹层是一块奶白板」的意见比手势更明确。

## §20（W25）按 milan-music `liquid-glass-kit` 对齐材质：撤白膜、补细节层

**用户要求**：`C:\Users\Administrator\Downloads\milan-music\liquid-glass-kit` 就摆在本地，
「根据这个改玻璃效果和折射效果」。

**对齐审计**：把 `LiquidGlass.kt` 与本项目 `HazeGlass.kt` 逐条比，`GlassStyle.clear`
上的 `whitePoint/contrast/specularIntensity/ambientResponse/edgeShadow/rimHighlight/
edgeOutline/chromaticAberrationStrength` 以及 `hovered/pressed` 完全一致 —— 折射剖面
本来就是同一套。真正差的只有三处：

1. **白膜**：参考实现没有膜（「面板内部与背景等价」），我们在采样层之上铺了
   `GlassFills.card(thin)` 的 0.110/0.070/0.045。W25 撤掉：haze 路径不再吃 `fill`，
   `fill` 只服务降级路径（Robolectric 基线 / API < 31）。这是「磨砂白片 + 彩边」→
   「一块弯背景的玻璃」的唯一开关。
2. **投影色**：参考实现是 0x0D000000 / 0x14000000 的纯黑；我们之前用偏蓝的
   `GlassPalette.shadow`（0x1A213A5C），落在暖白底上读成脏边。已换成纯黑。
3. **背景细节尺度**：kit 的硬约束第三条「背景在几十像素内要有明暗变化」我们没满足 ——
   八团雾直径 620~1100dp，在 110dp 的卡上近似线性渐变，折射掰了也看不出来。
   `AuroraBackground` 增补 10 团 110~240dp 的小雾（alpha 0x10~0x1E），只做折射的
   「可弯内容」，整体色温不变；`FINE_MIST_GAIN = 0` 可整层关掉。

**没跟的三条**：圆角仍走 `ContinuousRoundedCornerShape(0.6f)`（kit 的 shape 是形参，
不规定曲率，用户此前明确要「原来的形状」）；扫光仍不加（浅色玻璃 `alphaFor` 本来就 0）；
投影强度仍由调用方给（W19 用户明确「卡片周围的白光与阴影取消」）。

## §21（W26）暖黄→白 + 圆形圆角 + 扫光 + 折射加强

用户四条口径一次落地：
1. **shape 用形参**：`HazeGlassPanel` 内部从 `ContinuousRoundedCornerShape(0.6f)` 换成
   `RoundedCornerShape(radius)` —— 曲率交回调用方（kit 的 `shape` 本来就是形参）。
   顺带修掉一个隐性错位：卡片的 `clickable` 水波纹一直按 `RoundedCornerShape` 裁，
   玻璃却是超椭圆，按下时两者差半个像素。
2. **扫光**：`GlassSweep.alphaFor` 对浅色玻璃从 0 改成 0.07（深色 0.06，硬上限 0.08）。
   理由：撤了白膜之后面板内部与背景等价，背后是暖黄渐变，白带扫过去看得见；
   参考实现那条「浅色不扫」是**纯白面板**时代的结论。多块同时扫会被读成故障，
   所以 `glassSweepOnAppear` 加了 `delayMs`：列表按行 `index * 60ms`，弹层 40ms。
3. **折射加强**：`optics(GlassOptics.clear.copy(refractionStrength = 0.95f,
   refractionDisplacement = 64.dp, refractionProfile = Edge(34.dp),
   refractionDetailIntensity = 0.92f))`，色散 0.12 → 0.15。
4. **背景**：`AuroraBackground` 的八团冷雾整层删除，换成竖向渐变
   `#F8E2B4 → #FBEBCB → #FEF7EA → #FFFFFF` + 4 团暖色大雾 + 10 团细节雾。

**新增纸纹层**（`drawGrain`，1px 横纹 / 间隔 7dp / alpha 2%）：这是折射能不能被看见的
关键。位移 64dp 落在一条平滑渐变上只是同一条渐变的另一个位置，色差几个色阶，读成「没有
折射」；有高频细纹之后，折射带把纹路压缩，边缘那道「被挤细的纹」才是液态玻璃的标志。
平地看不见（对比度 <3%），`GrainAlpha = 0` 可关。

**代价**：`fill` 在 haze 路径彻底不参与（W25 起），弹层也因此没有底膜 —— 文字直接压
在暖黄底上。若真机觉得字被光吃掉，压背景不要加膜。

## §22（W26b）纸纹 3%、护眼米黄底、竞价不出错

1. **纸纹** `GrainAlpha` 0.02 → 0.03（用户口径）。折射边缘更明显，平地仍是 <4% 对比。
2. **底色换护眼米黄**：`#F8E2B4 → #F6F1DC`（顶）/ `#FBF7E9` / `#FEFCF5` / `#FFFFFF`。
   选色两条硬约束：**不能偏绿**（本 App 绿 = 跌，豆沙绿底会让语义失真）、
   **低饱和高明度**（红 `#C62828` / 绿 `#0A7341` 要跳出来）。
3. **集合竞价不显示错误**：新增 `FeedStatus.visibleError(session)` ——
   判断留在状态机（`Connected(gap)` / `Error(...)` 仍是事实），**显示只由时段决定**。
   竞价（09:15–09:30）整条提示压掉：那时数据源常常还没给参考价，引擎判「本轮没返回
   行情」是事实但不是故障。详情弹层的 `CHART_ERROR` 同样在竞价改读「加载中」。
   时段口径复用页头的 `rememberSession`（订阅市场并集，30s 刷新），`rememberSession`
   从 private 提为 internal。
4. 回归：`FeedStatusVisibilityTest` 4 条（竞价隐藏 / 连续竞价显示 / 竞价连硬错误也隐藏 /
   收盘后照常显示），全量 **302 条**绿。

## §23（W26c）薄膜回到 haze 路径：0.20/0.15/0.10

W26b 出包后真机判「**太透明了**」（10:45:42 截图：暖米黄底上卡片只剩极淡矩形，几乎与背景同色）。

根因不是折射力度，而是 W25「参考实现没有白膜」这条照抄在**这个 App 的背景上不成立**：`milan-music` 的桌面是照片/专辑封面，纹理极密，折射有燃料；我们的底是 4 段平滑渐变，位移采到的仍是同一族颜色，面板内部与背景等价 → 眼睛读成「没有卡」。

改法（三道）：
1. `HazeGlassPanel` 加回 `fill: Brush = SolidColor(Transparent)`，在 `hazeGlass` **之后**用 `drawWithContent` 画膜 —— 膜在折射之上、内容之下，既压住色噪又不吃掉位移。
2. `GlassSurface` 的 haze 分支重新把 `fill` 传进面板（W25 的「不吃 fill」作废）。
3. `GlassFills.card(thin = true)` 0.110/0.070/0.045 → **0.200/0.150/0.100**；弹层继续吃 `sheet(haze=true)` 0.52/0.45/0.40，不动。

判据：卡挪一下，边缘先动、卡身明暗跟着背景走；到 0.30 以上翻回「白卡」，折射被糊掉。doc 里的 SPEC 背景 token 同步为渐变。

302 单测绿；dev 包 SHA-256 `D3C210C0483DAE0FC63C25F34D52BFAA0976D16A03B5ACEA1802F687CCAF480A`。

## §24（W26d）页头改浮层：列表 own 整屏，状态栏与时间行全透

真机两张图（11:07:31 / 11:08:40）暴露的是**结构性遮挡**，不是材质问题：`Column { Header; Box(weight(1f)) { LazyColumn } }` 让列表 viewport 的上沿压在页头下沿，卡片滑到那里被硬裁，横切线上还叠着卡的投影与边缘光学 → 读成「一条黑线」。时间行与状态栏看着「不透明」，其实是被裁掉的列表空出来的底。

改法：
1. 页头不再参与 `Column` 布局，改成 `Box` 里的**顶部浮层**：`align(TopCenter) + statusBarsPadding() + onSizeChanged` 回写高度，本身无背景、无玻璃、无分隔线。
2. `LazyColumn` 改成 `fillMaxSize()` + `contentPadding.top = 页头高度 + 2dp`：静止时第一张卡仍落在页头下（版式不变），滚动时从页头**底下穿过去**，不裁不挡。
3. 页头高度先按设计值 `statusBar + 66dp` 兜底，测到真实值再校正，首帧不跳。
4. 状态栏/通知栏本来就是 `enableEdgeToEdge()` 透明（底色是 `AuroraBackground`），这次只是让内容也能进入该区域。

代价（有意接受）：滚动时文字会压在卡上。这是「透明」的定义；要压字就回到不透明条，两条路互斥。

302 单测绿（`SpecParityTest` 因 SPEC 背景 token 被改成渐变串先红了一次，已改回调色板真值 FFFAF9F4 + 备注写渐变）；dev 包 SHA-256 `FF56AB84564D2C9A9682BEF06F9F8CF5BD1EB6A3308B3C92F55BEACA4676EA72`。

## §25（W26e）页头与列表的让位改成「同一次 measure」

W26d 真机图（11:18:44）问题：卡片的膜压在秒表上，页头与首卡错半格。

两个来源都在骗人：
- `onSizeChanged` 要等下一帧才回写；
- `WindowInsets.statusBars` 在 Scaffold 子树里可能已被 consume（拿到 0），而页头自己的 `statusBarsPadding()` 又按真实值生效 —— 兜底值与实际值不等。

改法：
1. `QuoteListPage` 用 `SubcomposeLayout`：先量页头（`statusBarsPadding` 在内），拿到**真实像素高**，再用它组列表的 `contentPadding.top`，同一 measure pass 内闭合，没有状态、没有兜底、没有一帧延迟。
2. 页头下沿再加 14dp：浮层没有底色，卡膜直接顶到秒表底下会被读成「叠在一起」。
3. `Scaffold` 的 `contentWindowInsets = WindowInsets(0,0,0,0)` —— inset 只算一次，谁用谁加：页头顶部、列表底部（导航条）、两个弹层内容底部各一次。
4. 列表底部 = 导航条 inset + 12dp；详情/自选弹层内容底部各加导航条 inset。

302 单测绿；dev 包 SHA-256 `80815528ED1D1B21F36D4D0C5C6ED08153FE059C38EB919A0CCE4B90B0995E63`。

## §26（W26f）对齐参考「整片玻璃」的材质：暖白膜、无投影、更宽的折射带

用户给了一张参考截图（milan-music 的整片玻璃歌单：米黄底、大圆角面板、奶油白面、边缘把背后的封面掰弯、无投影、有细颗粒），要求「要像这样的玻璃效果」。

逐项对照后真正差四条，全部落在材质常量上，不动结构：

1. **膜是暖白不是中性白**：`Color.White` → `Color(0xFFFFFBF2)`。中性白压在米黄底上会发灰，读成塑料片；暖白把底色的色温带上来。
2. **膜再厚一档**：卡 0.20/0.15/0.10 → **0.30/0.22/0.15**；弹层 0.52/0.45/0.40 → **0.56/0.48/0.42**（同步暖白）。
3. **取消投影**：卡片的 `shadow` 8dp → **0dp**。参考实现整片玻璃没有任何落影，立体感全给边缘折射；「一圈亮边 + 一圈影子」是塑料卡语言。这也是用户从 W19 起反复说的「不要白光大阴影」的最后一块。
4. **折射带更宽更强、色散更大**：strength 0.95→**0.98**、位移 64→**76dp**、`Edge(34dp)`→**`Edge(40dp)`**、细节 0.92→**0.95**、色散 0.15→**0.18**。

没照抄的一点说清楚：参考面板是**盖在列表之上**的整片玻璃，所以边缘掰弯的是它背后的专辑封面；我们的玻璃是卡片自身，能弯的只有背景（`AuroraBackground`）。要让「卡片里的文字」也被掰弯，得把玻璃改成覆盖全页的一层——那不是盯盘列表该有的交互，不做。

302 单测绿；dev 包 SHA-256 `1650C949445DD196D492A7877952C06EAF969AF3F7027C7F63FA65655AAE8538`。

## §27（W26g）底色全部收进米黄系，底部不再落到纯白

真机（W26f 之后）判「背景色下方太白了，整体要暖一点」。

原因很具体：`BaseStops` 末段是 `#FFFFFF`。列表滑到底部那一段卡片最稀，大片底色直接露出来，纯白在暖调页面里读成一块冷块 —— 暖度断在留白最多的位置。

改法：四段全部落在米黄系，最亮一档也带暖
`#F6EFD6`（0.00）→ `#FAF4E2`（0.32）→ `#FCF7E9`（0.66）→ `#FEFAF0`（1.00）。
顶部同时从 `#F6F1DC` 压到 `#F6EFD6`，整页色温抬一档（ΔB 约 -5），明度仍足够让红绿报价跳出来。

不动的东西：4 团暖雾 + 10 团细节雾（折射燃料）、纸纹 3%、玻璃暖白膜与折射参数。

302 单测绿；dev 包 SHA-256 `85986AAFB0467D1EDB493B57BD9803150412E6937E7C1A3D1DEA6EAB19EAA2BE`。

## §28（W27）依赖审计落地：截图回归接回、55KB 死重量剔除、16 KB 页 / 预测性返回

2026-12-12 全量对过线上 `maven-metadata.xml`：21 个坐标全部停在最新 stable（AGP 9.5.3、
Kotlin 2.5.0、KSP 2.3.15、Hilt 2.61、OkHttp 5.5.1、Compose BOM 2026.12.00、Haze 2.2.0、
Roborazzi 1.81.0、Gradle 9.9.4），线上更新的只有 alpha/rc，属于刻意保守。审计暴露的三处
「写了但没生效」这次全部落地：

1. **roborazzi 重新挂上**。插件简介里的「1.51 与 AGP 9 不兼容」是旧结论；1.81 的插件已按
   AGP 9 的 Variant API 改写，`:app:recordRoborazziDebug` 一次通过。基线
   `app/src/test/screenshots/list-three-tiles.png`（整屏：极光底 + 涨/跌/停牌三卡），
   像素 diff 走 `verifyRoborazziDebug`。W7 手写 Bitmap 的 `GlassSurfaceRenderTest` 保留，
   职责变成「边缘光学逐项断言」，不再兼任看图。
2. **55KB 编译期资源剔除**。`packaging.resources.excludes` 补 `/kotlin/**`、
   `/kotlin-tooling-metadata.json`、`DebugProbesKt.bin`。复核：新包里
   `kotlin/**` 与 `DebugProbesKt.bin` 条目数 = 0（工程不用 kotlin-reflect，运行期不读）。
3. **Hilt 的 metadata force 保留**，这是上游债：Hilt 2.61 只认到 Kotlin 2.4 元数据，
   线上没有更新版本，等 Hilt 支持 2.5 再删。

Android 17（API 37，compileSdk 37.2）适配补齐两项：

- `android:enableOnBackInvokedCallback="true"` 显式声明（targetSdk 37 本就默认开，
  写死是为了不随平台默认值漂移）。
- `jniLibs.useLegacyPackaging` 由 true 改 false：`.so` 不再压进 APK 让安装器解压，
  改为未压缩 + 16 KB 对齐直读。实测 `libandroidx.graphics.path.so` 的
  `p_align_max = 0x4000`，`zipalign -c -P 16` 通过，清单 `extractNativeLibs=false`。

验证：303 单测 0 失败（39 个测试类），dev 包 1,671,863 B，
SHA-256 `750B79CA8221794E40ED7ED13F99C8E08781DA7E630B1E59016221A60581A9E4`。

## §29 W28 — 底色换「豆腐白偏中性」`#F5F2EA`

用户口径：豆腐白偏中性，`#F5F2EA` / `#F4F1E8`；接近白但亮度压低，红绿 K 线保持辨识度；
纯色或极轻微渐变，**哑光无纹理**，中心稍亮、边缘稍暗。

三项改动：

1. **`AuroraBackground` 从竖向米黄渐变改成径向中性渐变**：中心 `#F6F3EB` → `#F5F2EA`
   → `#F0ECE0` → 边角 `#EEEAE0`。W26 的 `#F6EFD6` 起手整页读成「黄纸」，撤掉。
   圆心落在 (0.5, 0.36)，亮心在列表上半部。
2. **雾团去黄**：4 团大雾 + 10 团细节雾的色相从琥珀/蜜桃换成中性暖灰（`#E7E1D2` 一族），
   alpha 压到 3%~8%；细节雾保留，因为折射需要几十像素尺度的明暗差。
3. **纸纹关闭**（`GrainAlpha = 0`）：用户要「哑光无纹理」，1px 横纹属于纹理。
   代价：折射边缘的「被挤细的纹」消失，玻璃更接近磨砂；开关留在常量上，改回 0.02 即恢复。

连带：`GlassPalette.background = #F5F2EA`（卡片/弹层底膜基准色），卡片膜从暖白
`#FFFBF2` 改成 `#FFFDF8`，否则压在旧暖白上会重新把卡片染成奶油色。

验证：303 单测 0 失败；截图基线重录（`app/src/test/screenshots/list-three-tiles.png`），
实测底色像素：中心 `#F6F3EB`、中部 `#F3F0E7`、边角 `#EEEAE0`；`SPEC.md` 的
`glass.palette.background` 同步为 `FFF5F2EA`；`GlassSurfaceRenderTest` 的亮芯阈值
从 250 降到 244（旧阈值在深一档的底上会把整页判成零亮芯）。

## §30 W29 — 列表卡去掉白膜，改「纯透明液玻 + 边光」

用户口径：「卡片不要白色，要透明液体玻璃」。

改动：`GlassSurface` 新增 `membraneOnHaze`（默认 true）。列表卡传 false ——
haze 路径下不再铺 `GlassFills.card()` 的白膜，面板内部**与背景逐像素等价**，
只保留库内折射（strength 0.98 / 位移 76dp / Edge 40dp / 细节 0.95）。

补边光：卡面全透明后，哑光径向底上折射的色差很小，真机会读成「没有卡」。
`HazeGlassPanel` 在 `membraneOnHaze = false` 时叠一圈自绘 `glassRim`，强度 0.45
（与降级路径「有 backdrop」同档）：左上受光 + 一圈极淡斜面，无外沿发丝、无投影。

弹层（详情 93% / 订阅 76%）仍走 `membraneOnHaze = true`：背后是列表文字，
去掉膜会直接穿透，可不透明性换来的可读性不能丢。

降级路径（API < 31）与渲染基线不受影响：它们本来就走 `RimGlassSurface`，
`fill` 照旧铺 0.19~0.34 的白膜保证「有卡」。

验证：303 单测 0 失败（基线像素未变，因为没有改降级路径）；dev 包
1,671,863 B，SHA-256 `735846CBA76C0BAD09D76A8179AAEAA2CF62A3BFCA88BF7BCF641DDFF9479025`。
真机观感待用户确认：若卡片「完全消失」，把 `GlassRimOnClearCard` 从 0.45 提到 0.6；
若又出现白片感，说明是边光过强，反向调到 0.3。

## §31 W29b — 边光从 0.45 降到 0.30

用户口径：「边光强度低一点」。`GlassRimOnClearCard` 0.45 → 0.30：左上受光仍在，
但整圈斜面淡一档，卡面读成「背景被弯了一下」而不是「一圈白边」。
dev 包 SHA-256 `76341AFD82E11D39391CC40D0D14D45DFB6A0E119BD784C5CF48A97EF740BE7F`。
（再往下到 0.2 以下，哑光底上卡片会近乎消失，不建议。）

## §32 W30 — 卡片两行对齐（名称↔股价，代码↔涨跌）

用户口径：「卡片的股票名称和代码要和股价，涨跌分别对齐」。

原因：原版是「左 Column（名称+代码）/ 右 Column（价格+涨跌）」两列各自排。
名称 18sp、价格 34sp，两列的内容高度不同，名称与股价基线天然错开，代码与胶囊也差半行。

改法：`QuoteTile` 拆成两行 `Row`，每行左右各一项、`verticalAlignment = CenterVertically`：
- 第一行：`NameRow(weight 1f)`（名称 + 市场角标 + 异常状态角标）↔ `PriceText`（34sp）；
- 第二行：`stock.code`（13sp，weight 1f）↔ `ChangeBadge`（涨跌胶囊）。
左列用 `weight(1f)` 吃剩余宽度，长名字走省略号，价格/胶囊仍贴卡片右缘；间距 10dp / 4dp。

验证：303 单测 0 失败；截图基线重录（名称与价格中心线、代码与胶囊中心线各自对齐）；
dev 包 1,671,863 B，SHA-256 `5783B55FB441FACC4F56679BE0F1F2A4AFB1E8001837893580C0FF32AEA16EA6`。

## §33 W31 — 边光「白」的本质：10dp 斜面是面，不是边

用户三次反馈（「不要白色」→「边光低一点」→「从第一性原理找本质原因」）。按证据重排因果：

1. **先证伪白膜**：拿用户真机截屏（1256×2760）逐像素比「卡内」与「同高度页边距」，
   差值 ≤2 级（WebP 噪声量级），说明膜确实已经撤干净了 —— 白不是 fill 造成的。
2. **再量几何**：`glassRim` 的斜面主带 10dp（7 档）+ 柔尾 16dp，等于在 110dp 高的卡上
   铺了 **26dp 的白面**。强度从 0.45 降到 0.30 只改了 alpha，没改带宽，所以观感几乎没变。
   这是「白卡」的真正来源：**带宽错了一个数量级**（边应是 1dp 量级）。
3. **为什么当初会走这条路**：W23 为了消掉库预设的「塑料描边」，把 `rimHighlight` 与
   `edgeOutline` 双双归零；库内没有边之后，只能用降级路径（W14 斜面）的几何来补，
   等于把「面」当「边」用。这是尽早归零造成的历史债。

修法（只动 haze 路径）：
- `liquidGlassStyle` 恢复库自带细边：`rimHighlight(0.5f, 0.9.dp, 0f)`（只给上下沿），
  外侧硬线 `edgeOutline` 继续透明（Clear 默认是黑 58%，那才是塑料描边）。
- `HazeGlassPanel` 删掉自绘 `glassRim` 覆盖层与 `GlassRimOnClearCard` 常量。
- 降级路径（API < 31）与 Robolectric 基线仍用 10dp 斜面 —— 那里没有真折射，需要它撑轮廓。

验证：303 单测 0 失败（基线未变，因为没改降级路径）；dev 包 1,671,863 B，
SHA-256 `8DC14EDE4DE4FA3BE34B257F2F1AE24A91D6E990A60AFF9165F5D90E176F90B6`。

## §34 W32 — 「玻璃没了」的本质：把「面」撤掉之后，没给回「边」

W31 把 10dp 斜面整层删掉，只留库内 `rimHighlight(0.5f, 0.9.dp)` 一条 0.9dp 上下沿。
用户 22:19 真机截图判断「卡片的液态玻璃没了」。按第一性原理拆「玻璃为什么能被看见」：

玻璃的可见性只来自三条通道 ——（a）**折射**（背后内容被弯折）；（b）**方向光**（镜面高光、
菲涅尔边缘提亮）；（c）**轮廓台阶**（边缘的明暗跃变，即厚度）。

1. 底色是哑光近白径向渐变（`GrainAlpha=0`、雾团 alpha 3%~8%），**几乎没有可弯的高频内容**，
   所以 (a) 即使 `refractionStrength=0.98 / displacement=76.dp` 也读不出来 —— 位移前后同色。
2. (b) 在 W23 为消「塑料描边」被 `specularIntensity(0f)` / `ambientResponse(0f)` 全关。
3. (c) 在 W31 被删干净（只剩 0.9dp、强度 0.5 的单线）。

三条通道同时归零 → 卡面与底色同色，只剩极弱轮廓。**这不是「玻璃调弱了」，是把玻璃的
全部可感知证据都拿掉了**：W31 只解决了「白面」，却没补回「边」这个最小可见单元。

修法（只动 haze 路径，带宽回到「边」的量级）：
- `liquidGlassStyle`：`specularIntensity(0.34f)`、`ambientResponse(0.10f)` —— 库自带的方向光
  与菲涅尔是 1dp 量级，给到默认（0.48 / 0.15）的约 2/3，不是白面。
- `glassRim` 增加 `bevel` / `feather` 带宽形参（默认仍 10dp/16dp，降级路径不变）。
- `HazeGlassPanel` 重新挂覆盖层，但用 **1.4dp + 2.6dp 柔尾、强度 0.85**：只有 4dp 总带宽，
  在 110dp 卡高上是「边」而非「面」，提供厚度与上亮下暗的方向感。

验证：303 单测 0 失败；dev 包 1,671,863 B，SHA-256
`D58875B1E85B89AC9FC492C026A0A1BC9601AE03665B38D49D65378083BB9F63`。

## §35 W32 — 原生核心真正接进 App：一条响应一次 JNI

用户口径：「UI 不需要（下沉），其他需要」。据此把**非 UI 的数据层**里最热的那个函数
搬到 Rust，并给出可验证的边界契约。

### 为什么挑新浪批量解析

`SinaSource.parseBatchQuotes` 是整条链路里唯一「每 500ms × 几十只 × 33~34 字段」的
纯文本拆解。Kotlin 原实现每题一行都要产生 `String`（`split('\n')`、`split(',')`）
和每个字段的临时串；一次响应数百个短命对象，全部落在 ART 的分配路径上。
它同时满足下沉的全部条件：**纯函数、无状态、输入输出都是字节、错一分就是错一个价**。
（格式化、Diff、指标计算同理可选，但一次只动一个，先把边界跑通。）

### 边界契约（`src/jni_bridge.rs` ↔ `core/SinaNative.kt`）

```text
int parseSina(byte[] response, String[] wireSymbols, ByteBuffer out)
  >= 0 : 写入 out 的记录条数，每条 88 字节
  <  0 : 不可用/参数非法，调用方退回 Kotlin 实现
```

记录布局（小端，`QuoteRec::write_to` 逐字节）：
`0` idx:Int · `4` status:Int（**wire 枚举**，非 `TradingStatus.ordinal`）·
`8` price · `16` change · `24` changePct · `32` prevClose · `40` open ·
`48` high · `56` low · `64` volume · `72` turnover · `80` ts:Long（`yyyyMMddHHmmss`）。

三条刻意的选择：

1. **direct ByteBuffer + 绝对下标读**：零拷贝、无 `byte[]` 中介、无每条记录的 Java 对象；
   缓冲按线程 `ThreadLocal` 独占（Rust 直接写它的本地地址，共享就是数据竞争）。
2. **时区折算留在 Kotlin**：Rust 只做「严格范围校验 + 分解」，`yyyyMMddHHmmss` 交给
   `checkedMillis` 的 `GregorianCalendar` —— 两条路径对同一报文必须得到同一个毫秒值，
   而不是各算一套时区。
3. **失败静默降级**：`System.loadLibrary` 失败 → `available=false` → 整条链路走 Kotlin 原实现。
   原生库不该成为可用性的单点；代价只是慢一点。

### 顺手补上的两个坑

- **R8 会把 native 方法改名**：`proguard-rules.pro` 加
  `-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }`。
  少了这条，`Java_app_supermarket_core_SinaNative_parseSina` 找不到符号，表现是
  「功能正常但原生层白装」——最难查的一类问题。
- **`.so` 必须按 ABI 放进 `jniLibs`**：`abiFilters` 只留 `arm64-v8a`，包里就只带一份。

### 验证（硬证据）

- Rust：`cargo test` **11 条 0 失败**（A/HK/US 三套字段表、0 价丢弃、13 月/25 点判死、
  空串、字段不足、未订阅代码、记录布局往返）。
- Kotlin：`:app:testDebugUnitTest` **311 条 0 失败**（原 303 + 新增 8 条 ABI 契约测试：
  按偏移量解完整行情、压缩时间戳回到同一毫秒、ts=0 丢弃、下标越界丢弃、wire 状态映射、
  缓冲复用、JVM 无 `.so` 时静默降级）。
- 打包：`aapt2 dump badging` → `native-code: 'arm64-v8a'`；
  APK 内 `lib/arm64-v8a/libsupermarket_core.so` 360,304 B，SHA-256
  `4F8BA1193D2EA3FD138839045EADA69143F3F7860A4803C625F27BD96EA7066E`（与构建产物逐字节一致）。
- 符号：`llvm-nm -D` 导出 `Java_app_supermarket_core_SinaNative_parseSina`；
  解包 dex 后仍含 `app/supermarket/core/SinaNative` 与 `parseSina`（证明 keep 规则生效）。
- 依赖面：`readelf -d` 只 `NEEDED` `libc.so` / `libdl.so`，没有意外拖进 libstdc++。
- dev 包：2,038,681 B（+366,818 B 即 .so 大小），SHA-256
  `875BEA6C9D081240B2B1A31BAC120CA302DF1D8745A8591E7ECB8949F6655163`，签名仍 `CN=iloat20`。

### 没做的事（明确边界）

- 只下沉**新浪批量解析**一条路径；腾讯/Eastmoney/东财 K 线的解析仍是 Kotlin。
- 没有下沉任何 UI 相关计算（格式化文本、Diff、布局）：那里跨边界只会更难调试。
- `format` / `session` 两个纯逻辑模块保持「已实现、未接入」的试验状态。

---

## 36. 腾讯解析 + 存档写入下沉到 Rust（W33）

### 为什么这三件事、为什么不是 UI

用户口径：「UI 不需要，其他需要」→「可以都做」。按「跨边界成本 vs 省下的工作量」逐条称重：

1. **腾讯批量报价解析**：与新浪同构（一次响应几十只股票、`~` 分隔 38 字段、每只十几个
   `substring` + `toDouble`）。JNI 一次进出摊到几十只票上，边界成本可忽略。
2. **存档写入**：热路径。每次自选股改动都要把整张表（含 K 线缓存）重新编码成 JSON 再整文件
   重写。Kotlin 侧要为每个值建 `String`、每个键做转义扫描；搬到 Rust 后 Java 只传两个路径
   和两个数组，`encode + fsync + rename` 一气做完。
3. **指标计算**：`sma/ema/macd` 已实现并测通，但**故意不接 JNI**——`KlineChart.drawMa`
   只算 120 根日线的 MA5/MA10（约 1200 次加法，且在 draw 内），per-frame 跨 JNI 只会更慢；
   App 也没有 MACD 面板。口径先钉死在 Rust 单测里，等真有面板再挂。

### 协议细节（腾讯，务必别「顺手优化」）

- `~` 分隔；`[29]` 是**天然空位**，不能跳过空字段——跳过会让后面整体错位一位。
- A 股 `[6]` 成交量单位是**手**（×100），`[37]` 成交额是**万元**（×1e4）；港股两者都不换算。
- A 股时间定宽 14 位 `20261103100451`；港股是 `2026/11/03 13:43:12` 斜杠格式。
- 状态恒 `UNKNOWN(3)`：腾讯不区分停牌/退市，别硬编。
- 派生涨跌若溢出成 `Inf`，归零兜底，不把 `Infinity` 送进 UI。

### 存档编码一致性

`json_map::encode_map` 必须与 `JsonFileStore.encodeMap` **逐字节一致**：只转义
`"` `\` `\b` `\f` `\n` `\r` `\t` 和 `<0x20` 的 `\u00XX`，非 ASCII 原样输出，顺序按入参。
文件格式是用户数据的兼容契约，差一个转义旧版本就读不回来。Rust `tests/json_map.rs`
与 Kotlin `JsonFileStoreTest` 双向夹住。

写入用「临时文件 → fsync → rename」；失败**不退化**成「先删再拷」，否则一次写失败就删了用户存档。

### 验证

- Rust：`cargo test` 28 条 0 失败（sina_parity 11 / tencent_parity 7 / json_map 5 / indicators 5）。
- Kotlin：313 条 0 失败（新增 `TencentNativeAbiTest` 2 条：状态恒 UNKNOWN、无 so 时静默降级）。
- `.so`（arm64）：377,064 B，SHA-256 `B64A55630D7C3C62C9B9CC2B07AFAF0A6BF3158B09354FA655C900C9692F5836`，
  导出 `SinaNative_parseSina` / `TencentNative_parseTencent` / `StoreNative_writeJsonMap` 三条符号。
- APK：2,055,441 B，SHA-256 `CA10C07B88B20116F694C84AC9148907AD9E871C6A33A2FD046507F0D51A500E`，
  dex 内 `TencentNative` / `StoreNative` / `writeJsonMap` / `parseTencent` 均在（R8 keep 生效），
  包内 `.so` 哈希与仓库一致。

### 没做的事（明确边界）

- `indicators` 未接 JNI、未接 App（理由见上），只在 Rust 单测里钉口径。
- 仍无真机运行验证（本机 `adb devices` 为空）；失败时三条路径都静默退回 Kotlin，不会崩。

---

## 37. 角不圆：一条轮廓曲线只能存在一次（W34）

### 现象与第一性原理

真机反馈「卡片的椭圆明显不圆，很别扭」。把 10:42 截图放大到 5x、按行扫最亮像素，
对左上角做圆拟合：左沿 x≈59、上沿 y≈420、半径 ≈100 px，点序列
（y=480→x=66、y=452→x=84、y=440→x=96、y=428→x=118）落在同一个圆上，误差 1~2 px。
**几何本身是正圆** —— 所以问题不在半径值，而在**画了几条不同的曲线**。

卡片轮廓同时由三处决定：

| 层 | 曲线 | 来源 |
| --- | --- | --- |
| `Modifier.clip` / 水波纹 | 正圆角 | `RoundedCornerShape(28.dp)` |
| `hazeGlass` 的 shape | 正圆角 | 库的 `GlassStyle.shape(RoundedCornerShape)` 只收这个类型 |
| 边缘光学 `glassRim` | **超椭圆 n=4** | W14 从 Flutter 移植的 `GlassSquircle` |

超椭圆在 45° 处是 0.841·r，正圆是 0.707·r，差 0.134·r ≈ 3.7 dp。于是亮带在角上
**跑到裁剪轮廓外面**：越靠近 45° 被裁得越多，到正中间整条带消失。眼睛看到的是
「一条沿着直边走到拐角就断掉的亮边」+「一圈更大的暗轮廓」——读成椭圆，而且是不圆的椭圆。

### 修法

给 `glassRim` 加 `circular: Boolean`：haze 路径传 `true`，边缘光学改用
`addRoundRect(RoundRect, CornerRadius(r, r))` 画**与 clip 逐像素同一条曲线**；
降级路径（Robolectric 基线、API < 31）保持超椭圆不动 —— 那里 clip 也是 `SquircleShape`，
本来就是自洽的，基线不该跟着变。

判断标准写进注释：**同一条轮廓曲线在整块面板里只允许存在一次**，任何一层换曲线，
角上就会岔开 0.13·r，肉眼一定读得出来。

### 验证

- Kotlin 313 条 0 失败（玻璃相关渲染测试不变，降级路径几何未动）。
- 新 APK：2,055,441 B，SHA-256 `942D25C1898DFC5834FC1035766E234D3480C1A992016CF7812BEFEB699FDF8A`；
  `classes.dex` 2,816,812 → 2,816,944 B（新代码确已进包）。
- 边界同前：本机无真机，视觉结论要在手机上复核；失败时不会崩（纯绘制层）。

---

## 38. W35 复盘：先删无用功，再修「文案与行为不一致」

**日期**：2026-12-13 ｜ **方法**：马斯克五步（质疑需求 → 删除 → 简化 → 加速 → 自动化），
先测后用，每条改动都要有「不靠肉眼」的证据。

### 38.1 需求质疑：3s 轮询在休市时到底在买什么

> **W36 已取代本节结论**：10/15/30/60s 四档「放慢」仍是轮询，用户 2026-12-13 明确
> 要求「休市以后不用轮询了」。最终实现是**窗口外 0 请求**，见 §39。本节保留过程记录。

报价接口只在**有成交**时更新。屏幕常亮过夜/周末时，3s 一轮拿回的是同一份收盘价：
一天 2.88 万次请求、全部无信息量。这不是「优化 100ms」，是整类无用功。

**改法**：新增 `PollCadence`（`feed/PollCadence.kt`），「多久问一次」从状态机里拆出来。
生产注入 `SessionAwareCadence`，按**订阅市场并集**判：交易/竞价 3s、盘前 10s、
午休 15s、收盘 30s、整日休市 60s。混合自选里只要有一只票可能跳（如 A 股收盘、
港股 16:10 前）就仍是 3s。`resume()` / `reconnectNow()` 仍立刻补一轮，用户主动看盘不降级。

**不做的事**：没有把轮询「停掉」。停掉之后开盘第一跳只能等用户切前后台；60s 是
「几乎不费电」与「最多晚一分钟」的折中，且屏幕一关本来就 `ON_STOP → pause()`。

**证据**：`PollCadenceTest` 9 条（含 09:20 竞价、12:00 午休、周六、A+HK 并集）；
`PollingEngineCadenceTest` 2 条证明引擎真的按注入节律等（不是策略写完没人用）。
粗算一天请求 28,800 → 约 6,600（-77%），夜间 19:00–09:00 从 16,800 → 1,100。

**边界**：默认 `fixedCadence()` 仍是 3s，313 条旧状态机测试一条都没改 —— 节律是
产品节奏，不该让「跑在周日晚上」的虚拟时间测试变红。

### 38.2 缺陷：走势补丁只有实现、没有调用方

`patchTodayBar` / `patchLatestPrice` 有完整实现和注释，但全仓库**没有任何调用点**：
新浪日线不含当日、分时尾滞后最多 60s，于是详情页同时出现「头部 1688.88 / 图上
最后一根还是昨天」。文档以为做了，代码没接 —— 这类「文档与代码各对一半」比崩溃更难发现。

**改法**：在 `DetailSheetContent` 主路径接上，key 用 `(chart 数据, quote 等值语义)`：
只有成交额变化、价格与时间戳都没动的帧不会重建列表。补 11 条行为规格
（同日覆盖 / 异天追加 / 更旧不倒长 / 美股按美东交易日 / 前复权只刷 close）。

### 38.3 缺陷：`ChartData.loading` 永不归零，「点此重试」不可点

`ChartData(bars=…, error=…)` 用了默认 `loading = true`，加载完成也没归零。后果：
`shouldHideChartSection` 永远 false、`CHART_ERROR` 永远不出现 —— 拉不到数据时画的
是一张空白图（美股也不收起）。而那段「点此重试」文案本来也没有点击处理，
是**纯装饰的错误态**：用户点了没反应，只会以为 App 坏了。

**改法**：完成后 `loading = false`；失败态 `clickable` 且真的把 `chartAttempt++`
（进 `produceState` 的 key，重拉并先归位 loading）；美股失败仍按 W4 产品口径整块收起。
`DetailSheetChartStateTest` 用固定时钟避开 09:15–09:30 竞价分支，断言「能点、点完
真的多一次请求」与「美股什么都没有」。

顺带给详情内容加了可注入 `clock`（页头早就这么做）：之前竞价判定读墙钟，测试在
工作日 09:20 跑就会换分支 —— 那是不该存在的日历型 flaky。

### 38.4 删除 / 简化（没有证据支撑的一律不做）

- **删**：`formatClock(Long?)`、`formatDateTimeShort`（全仓库无调用）、
  `QuoteDetailTexts.chartPlaceholder`（无调用）、`Sources` 之外重复构造搜索源。
- **合**：`AppModule.provideSymbolSearch()` 改为 `Sources.search`，换搜索源不再改两处。
- **合**：`MainActivity` 不再 `remember { KlineLoader(OkHttpGet()) }` 自建加载器 ——
  Hilt 提供的单例从没被用过，且每次 Activity 重建都换一份空 LRU（30s TTL 形同虚设）。
  改为 `QuoteListViewModel.klineLoader`，弹层切股票复用同一份缓存。
- **单飞**：`SymbolDirectory.ensureLoaded` 加 `Mutex`。冷启动预热与弹层首次打开几乎同时
  触发，之前会各拉一遍 56 页（112 请求，目录接口容易 429）。`SymbolDirectorySingleFlightTest`
  用 100ms 延迟的 fetcher 证明并发两次只抓一次。
- **时区**：`formatUpdateTime` 原来用 `ZoneId.systemDefault()`。报价时间戳是北京字段
  折算的瞬间，出差到伦敦会看到「页头 15:35、更新时间 08:35」。统一北京时区，
  `FormatBeijingTimeTest` 把设备时区钉在伦敦验证。

### 38.5 评估后**不做**的（写下来，防止下次重新讨论）

| 想法 | 数字 | 结论 |
| --- | --- | --- |
| 把 `parseBatchQuotes` 挪到 `Dispatchers.Default` | 腾讯 30 只约 1ms / 3s = 0.03% 单核 | 不值一次线程模型改动；Sina 已在 Rust JNI 里 |
| 轮询循环整体搬到后台线程 | `stocks/failStreak/ratchet` 与主线程共享，要加锁或 confinement | 现在没有可测的卡顿，先不动 |
| Baseline Profile | 需要真机/模拟器跑 macrobenchmark | 本机无设备，留作下一步（见 REVIEW-2026-12-13） |
| 拆多模块 | 6,200 行 / 39 文件 | 只会增加构建复杂度，收益为 0 |

### 38.6 验证

- `:app:testDebugUnitTest`：**342 条 0 失败**（313 → 342，新增 29 条）。
- `:app:assembleRelease`：BUILD SUCCESSFUL（R8 full + `lintVitalRelease` 通过），
  `app-release.apk` **2,055,437 B**（上一版 2,055,441 B —— 死代码删除与新护栏基本抵消，包体未膨胀）。
- `SPEC.md` 新增 4 个 `config.pollIdle*` token，`SpecParityTest` 文档/代码双向对齐。
- 边界：休市节律的收益是「请求量/耗电」的算术，不是真机电流实测；本机无设备，
  最终帧率与续航仍需手机上复核。
- 环境坑：本机页面文件偏小，首次 release 的 Gradle 守护进程 native OOM（3g 堆 + 768m
  metaspace）；`-Xmx2g` + `--no-daemon --no-parallel` 重跑通过。这不是代码问题，
  但 CI 上要留 ≥4GB 空闲内存。

---

## 39. W36：休市不是「放慢」，是「停」

**触发**：用户 2026-12-13 明确要求「休市以后不用轮询了」。
W35 把休市降到 10/15/30/60s，方向对、力度不够：**放慢仍然是轮询**，一天仍有一万多条
无信息量请求；而且「收盘价」要等下一档 30s 才被发现，慢且没必要。

### 39.1 规则：事件驱动，不是定时慢速

新增 `MarketSession.tradingWindows(date, market)`——「价格可能变」的唯一区间定义
（与状态角标 `MarketSession.of` 共用同一组钟点常量）：

| 市场 | 窗口（本地） |
| --- | --- |
| 沪深 | 09:15–11:30、13:00–15:00（含 09:15 开盘集合竞价） |
| 港股 | 09:00–12:00、13:00–16:10（含收市竞价；半日市 09:00–12:10） |
| 美股 | 09:30–16:00 ET（半日市 13:00） |

`SessionAwareCadence`：

1. 任一订阅市场在窗口内 → 3s；
2. 刚收盘的 `POLL_SETTLE_AFTER_CLOSE`=60s 内 → 仍 3s（抓官方收盘价）；
3. 其余（未开盘/午休/已收盘/周末/节假日）→ **不发请求**，`delay` 直接给到
   `MarketSession.nextWindowStart`（可能是 18 小时；向后最多找 20 天，覆盖春节长假）。

`resume()` / `updateStocks()` / `reconnectNow()` 仍立刻补一轮，所以「打开 App 要等定时器」
不会发生；休市期间新增自选也能马上看到上一笔收盘价。

### 39.2 为什么保留收盘后 60s

沪深 15:00、港股 16:10、美股 16:00 的官方收盘价/收市竞价结果常在收盘后几秒才写进行情。
「收盘即停」会把最后一笔定格在收盘前 3 秒——自选列表里的收盘价就是错的。
60s 只多 20 次请求，换的是收盘价正确。过了这段彻底 0 请求。

### 39.3 删除

- 删 `AppConfig.POLL_IDLE_PRE_OPEN / LUNCH / CLOSED / REST` 四个「慢速档」令牌；
- 删 SPEC 对应 4 行，新增 `config.pollSettleAfterCloseMs`（`SpecParityTest` 双向对齐）；
- 删「退避把休市 60s 砍成 30s」的隐患（上限仍为 `max(30s, 基础节律)`）。

### 39.4 失败态不再说假话

休市时若最后一轮恰好失败，`delayOf()` 会是几小时。以前会把
「已放慢到 64800s 重试」写进状态——既难读也是假话（今晚不会重试）。
`PollingEngine` 新增 `IDLE_WAIT_THRESHOLD = 5min`：超过它说明这是「休市等待」而不是
「退避」，状态回落 `Connected`（最后一次成功拿到的价格仍有效）；开盘后若仍失败，
错误提示照常出现。

### 39.5 数字

| 场景 | W35 之前（3s 全天） | W36 |
| --- | --- | --- |
| A 股单市场一天 | 28,800 | ≈5,140（4.25h × 1200 + 收尾 40）**-82%** |
| A+HK+US 一天 | 28,800 | ≈16,100（三市场窗口并集约 13.4h）**-44%** |
| 19:00–09:00 | 16,800 | **0** |
| 周末全天 | 28,800 | **0** |

### 39.6 验证（2026-12-13 实跑）

- 新增 `TradingWindowTest` 9 条（窗口形状/半日市/左闭右开/午休下一个开始/美东日历回看）。
- `PollCadenceTest` 重写 15 条（窗口内 3s、09:00→09:15 15min、午休→13:00 1h、
  收盘宽限、周六→周一、国庆→节后、A+US 16:00→22:30、错位周末、长等待恒正）。
- `PollingEngineCadenceTest` 4 条：**休市一小时 0 请求 + 周一 09:15 开盘那一刻恢复**、
  收盘宽限内仍 3s、长节律不被 30s 上限砍短。
- `:app:testDebugUnitTest`：**48 套件 / 359 条 / 0 失败**（W35 342 → +17）。
- `:app:assembleRelease`：BUILD SUCCESSFUL（R8 full + lintVitalRelease），
  `app-release.apk` **2,055,437 B**（与 W35 持平）；`mapping.txt` 已确认含
  `tradingWindows` / `lastCloseAtOrBefore`，不是旧包。
- **自查到一条假绿并已修**：首版「开盘恢复」用固定时钟，第二条请求其实仍在睡同一段
  61 小时长等待（时钟没动 → 永远算「还没开盘」）。改为时钟跟随虚拟时间 + 绝对时刻
  推进后，断言「周一 09:10 仍 1 发、09:15–09:30 之间 ≥200 轮」。第一版还因相对推进
  多算了 1 小时（在 09:10 的断言里数出 1,102 轮），也一并修正。
- 边界：收益是请求量算术；真机耗电仍需 `batterystats` 复核。
