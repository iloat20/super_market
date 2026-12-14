# SPEC · 超级市场（Kotlin 版）规格之锚

> **这份文件是唯一的规格出处。** 迁移期它是「Kotlin 是否照抄 Flutter」的对照表；
> W13 删掉 `super_market-main/` 之后，它就是规范本身——所有「为什么是这个值」都在这。
>
> 规格分两类：
> - **可执行规格**（§1）：设计令牌与配置常量，写在下面 `<!-- spec-tokens -->` 表格里，
>   由 `SpecParityTest` 逐条对照代码里的真值，**任何一侧改动都会让测试变红**。
> - **形制规格**（§2–§6）：行为与几何约定，机器验不了的部分，用文字钉死，并给出代码位置。

---

## 1. 可执行规格（`SpecParityTest` 守卫）

规则：加一个令牌，必须同时在代码与下表各加一行；删改同理。
颜色写成 8 位 ARGB（`AARRGGBB`，不带 `#`）；时长一律折算成毫秒。

<!-- spec-tokens:begin -->
| key | value | 出处 / 为什么 |
| --- | --- | --- |
| glass.palette.ink | FF10131A | Flutter `glass.dart:39` |
| glass.palette.inkSoft | FF58616F | Flutter `glass.dart:40` |
| glass.palette.up | FFC62828 | Flutter `glass.dart:51`（A 股涨红） |
| glass.palette.down | FF0A7341 | Flutter `glass.dart:52`（A 股跌绿） |
| glass.palette.flat | FF5B616C | Flutter `glass.dart:53` |
| glass.palette.stroke | 99FFFFFF | Flutter `glass.dart:60` |
| glass.palette.strokeSoft | 4DFFFFFF | Flutter `glass.dart:61` |
| glass.palette.shadow | 1A213A5C | Flutter `glass.dart:62` |
| glass.palette.shadowSoft | 0D213A5C | Flutter `glass.dart:63` |
| glass.palette.action | FF1A5FD0 | **Kotlin 侧偏离**：Flutter 用 `#1D6BF3` 仅 4.07:1，改 `#1A5FD0` 得 5.04:1（见 §7-D1） |
| glass.palette.background | FFF5F2EA | 降级底色（调色板单一真值）。页面底是 AuroraBackground 的豆腐白偏中性径向渐变 F6F3EB（中心）→F5F2EA→F0ECE0→EEEAE0（边角），哑光无纹理（W28，不选豆沙绿：本 App 绿=跌） |
| glass.radius.card | 28 | Flutter `kGlassRadius = 28` |
| glass.radius.sheet | 30 | 详情弹层专用（Flutter 弹层自绘 30） |
| glass.radius.watchlist | 28 | Flutter `watchlist_sheet` 的 28，与卡片同值不同语义 |
| glass.membrane.card | 0.76 | 列表卡底膜 `background α=0.76` |
| glass.membrane.sheet | 0.93 | 弹层底膜 `background α=0.93`（v15 口径） |
| config.maxStocks | 30 | 公开源 `list=` 实测 30 只不截断 |
| config.pollIntervalMs | 3000 | 300ms 实测「越快越旧」，3000ms 得 17.9 次/分 |
| config.pollFailoverAfter | 3 | 连续 3 次失败换源 |
| config.pollBackoffMaxMs | 30000 | 全源失败退避上限 |
| config.pollSettleAfterCloseMs | 60000 | 收盘后收尾：仍按 3s 抓官方收盘价，过后**完全停轮询**（W36） |
| config.restTimeoutMs | 10000 | 单次请求超时 |
| config.maxRawBytes | 524288 | 响应体硬上限 512KB |
| config.httpIdleTimeoutMs | 15000 | 连接池空闲 > 轮询间隔，避免重建 |
| config.httpMaxPerHost | 8 | 单主机并发连接 |
| config.symbolCacheTtlDays | 30 | 目录缓存 TTL |
| config.catalogRequestGapMs | 400 | 目录翻页间隔 |
| config.catalogMaxPages | 200 | 翻页硬上限（防御重复页） |
| config.catalogPageSize | 100 | 接口单页上限（传 1000 也只返 100） |
| config.catalogRetries | 3 | 单页重试；4xx/429 不重试 |
| config.catalogConcurrency | 6 | 目录并发路数 |
| config.symbolRetryCooldownMinutes | 10 | 抓取失败冷却 |
| config.searchDebounceMs | 250 | 订阅弹层搜索防抖 |
| config.catalogWarmupDelayMs | 5000 | 冷启动预热延后，避开首屏抢带宽 |
| config.klineCacheTtlMs | 30000 | K 线缓存（分时每分钟才多一根） |
| config.klineDeltaProbe | 2 | `datalen=1` 证不了连续性 |
| config.klineLruMax | 12 | K 线内存 LRU 上限 |
| config.quoteStaleAfterMs | 300000 | 报价「已停止更新」判决线 5 分钟（3s 轮询 100 个周期无新帧；A 股最短自然静止窗 90 分钟远大于它） |
<!-- spec-tokens:end -->

## 2. 玻璃：唯一入口与八道描边

**只有一条路能做出玻璃面**：`GlassSurface(radius, modifier, fill, intensity, shadow, content)`
（`glass/GlassSurface.kt`）。内部固定四层，顺序不许变：

1. `clip(RoundedCornerShape(radius))` —— 描边会溢出 1~2px，必须先裁；
2. 底膜：`fill`（单色 `Color` 或渐变 `Brush`）+ 阴影；
3. `Modifier.glassRim(radius, intensity)` —— 八道边缘描边，画在内容之下；
4. 内容层。

**八道描边的物理配方**（`glass/GlassRim.kt`，从 Flutter `glass_rim.dart` 1:1 平移）：
暗发丝边在最外圈 → 亮芯在发丝边内侧 → 内侧反光（倒角第二面）→ 冷/暖色散两条细边错开约 2px，
再加背光侧暗 meniscus 与右下次级反光。

三条禁令（都是踩过的坑）：

- **不做背景模糊**。实色底 `#F0EEE9` 上折射不可见，v20 已撤销磨砂；引 `BlurMaskFilter`
  等于每次滑动重新离屏栅格化。
- **不用 `MaskFilter.blur` 伪造柔和**。柔和靠多档低 alpha 描边叠出来。
- **底膜单色走 `fill: Color`、渐变走 `fill: Brush`**，不许拿渐变去「改良」普通卡片——
  76%/93% 单色膜是对照 Flutter 的定值。

## 3. 版式与几何

| 位置 | 约定 | 代码 |
| --- | --- | --- |
| 页头 | 太极 36dp 视觉 / 48dp 触控；太极与秒表间距 12dp；外距 start 14 / top 8 / end 10 / bottom 10 | `ui/QuoteListHeader.kt` |
| 秒表 | 19sp / w700 / 0.2sp / `tnum`；三档降级：原样 → 缩到 `MIN_CLOCK_SCALE=0.78` → 角标换行 | 同上 |
| 时段角标 | 11sp / 0.1sp；圆点 5dp、点与文字间距 4dp、与秒表间距 10dp | 同上 |
| 列表卡 | 玻璃卡 28 圆角、0.76 膜、阴影 12dp；可用区由卡内 18/15dp 内缩决定 | `ui/QuoteTile.kt` |
| 价格 | 「缩不截」：`ShrinkToFitText` 缩字号，**绝不用 Ellipsis**（截断会把精度位读成另一个价格） | `ui/ShrinkToFitText.kt` |
| 详情弹层 | 透明 `ModalBottomSheet` + **直角** + 无 Material 把手；卡内自绘 `SheetHandle`；30 圆角、0.93 膜、阴影 12dp、外距 12dp、内 20/20/10/18、`spacedBy(12.dp)` | `ui/QuoteDetailSheet.kt` |
| 订阅弹层 | 28 圆角、0.93 膜；`heightIn(max = 屏高 × 0.82)`；内容 `weight(1f, fill = false)`（三只不撑满） | `ui/WatchlistSheet.kt` |
| 告警条 | 20 圆角、0.8 光学、渐变 tint `#E6FFE1E1 → #B3FFC9C9`、文案可换行、「重试」调 `reconnect()` | `ui/ErrorHint.kt` |
| 触控目标 | 所有可点元素 ≥48×48dp（清空/删除/完成在 W12 审计后达标） | `ui/TouchTargetTest.kt` |
| 读屏播报 | 每卡一句话；无行情「等待行情」，方向「上涨/下跌/持平」，旧价尾部补「，收盘快照」 | `ui/QuoteTile.kt` |

## 3.1 报价新鲜度（「说错话」防线）

**判据只看时间差，不看交易时段、不看来源。** 时段只说明「现在该不该动」，说不清
「这条数据是不是现在这一刻的」；而来源判定在 Flutter 版翻过车（真实报价全是
`socket`，判据挂了 `snapshot`，结果昨日收盘被标成实时价）。

规则（`common/QuoteFreshness.kt`）：

1. 无行情 → 既不是实时也不是快照（返回 false，界面用「等待行情」）；
2. 有行情但无时间戳 → **算陈旧**（说不清什么时候的价就不能叫实时）；
3. `now - stamp > 5 分钟` → 陈旧；正好 5 分钟仍算实时（开区间）；
4. 时间戳略超前（分钟级时钟偏差）→ 不算陈旧；超前超过一个判决线 → 算陈旧（本地时钟被调回）。

UI 侧 `ui/FreshnessTicker.kt` 的 `rememberQuoteStale` 在判决线上**重组一次**
（单次定时器，不每秒轮询）：14:59 打开界面、15:00 停更，界面必须跟着改口。

## 4. 时段与市场

`common/MarketSession.kt` 的判定顺序与阈值：

- A 股：09:15 集合竞价 → 09:30 连续 → 11:30 午休 → 13:00 连续 → 15:00 收盘；
- 港股：09:30 / 12:00 / 13:00 / 16:10（半日市 12:10）；
- 美股：09:30 / 16:00（半日 13:00）；
- 周末优先于节假日判定；
- 多市场并集 `ofMarkets` 的优先级：**交易中 > 集合竞价 > 全部休市 > 午间休市 > 未开盘 > 已收盘**；
  空集合退回 A 股。

节假日与半日市表在 `common/MarketHolidays.kt`——**是数据，不是逻辑**，所以 Rust 试点
没有下沉它（见 `docs/RUST-CORE-PROBE.md`）。时区折算用 `common/BeijingClock.kt`，
不做手工 +8 小时偏移。

## 5. 数值格式化`ui/Format.kt` 是唯一入口，语义逐条对应 Kotlin/Java 的 `BigDecimal` 行为：

- `formatPrice(v)`：`BigDecimal(v).setScale(2, HALF_UP).toPlainString()`——**不是** `String.format`，
  后者是四舍六入五成双，`0.125` 会分叉成 `0.12`；
- `formatSigned(v, suffix)`：先取 2 位舍入，`toDouble() == 0.0` 时返回 `"0.00$suffix"`，
  否则正数加 `+`；
- `formatCompact`：`|v| ≥ 1e8` → 2 位 +「亿」；`≥ 1e4` → 「万」；整数值走 0 位；其余 2 位；
- `formatClock(instant)`：北京挂钟 `HH:mm:ss`。

## 6. 数据源与容错

- 报价：新浪主源、腾讯备源；`POLL_FAILOVER_AFTER` 次连续失败换源，全失败退避到
  `POLL_BACKOFF_MAX`；`FeedStatus` 四值（Disconnected / Connecting / Connected(coverageGap) / Error(lastError)）。
- 目录：`SinaCatalog` 用 `supervisorScope` + `CATALOG_CONCURRENCY` 路并发——**不能用
  `coroutineScope + awaitAll`**：一页失败会取消整个 scope，串行重试永远不执行（W9 修的真 bug）。
  5xx 重试、4xx/429 立刻放弃。
- 覆盖缺口：目录未拉全时 `Connected(coverageGap = true)`，页头据此标注，不假装全市场。
- 搜索：`SymbolSearch` 250ms 防抖 + `requestSeq` 防串词（后发请求先回也要丢弃旧结果）。
- 轮询节律（W36）：`PollCadence` 决定「多久问一次」，与「失败怎么办」的状态机解耦。
  生产用 `SessionAwareCadence`：**有行情才轮询，休市 0 请求**。
  - 行情窗口（`MarketSession.tradingWindows`）：沪深 09:15–11:30 / 13:00–15:00，
    港股 09:00–12:00 / 13:00–16:10（含收市竞价，半日市到 12:10），美股 09:30–16:00 ET
    （半日市 13:00）。窗口内 3s。
  - 窗口外（未开盘 / 午休 / 已收盘 / 周末 / 节假日）：不发请求，定时器直接拨到
    **下一个窗口开始**；`resume()` / `updateStocks()` 仍会立刻补一轮。
  - 收盘后 `config.pollSettleAfterCloseMs` 内继续 3s：官方收盘价常在收盘后几秒
    才落地，收盘即停会把最后一笔定格在收盘前 3 秒。过后彻底停。
  - 按**订阅市场并集**判：只要有一只票在窗口内（如 A 收盘、港股 16:10 前）就是 3s。
  - 退避乘在基础节律上、上限 `max(30s, 基础节律)`：休市的长等待不会被砍短。

## 7. 与 Flutter 的已知偏离（明账）

| # | 项 | Flutter | Kotlin | 原因 |
| --- | --- | --- | --- | --- |
| D1 | 主操作色 | `#1D6BF3` | `#1A5FD0` | 前者在 `#F0EEE9` 上 4.07:1，踩线；后者 5.04:1，色相不变。`ContrastTest` 实测 |
| D2 | 48dp 命中区 | 自定义 `HitTarget`（97 行 RenderObject，只放宽 hitTest） | 布局容纳 + 内距回补 | Compose 该版本无公开 hit-slop API（已翻 aar 验证，见 `W12-TOUCH-AUDIT.md` §1）；结果等价，实现不同 |
| D3 | 秒表降级下限 0.78 | 同值 | 同值 | **0.78 是拍的**，没有可用性实验（`W10-HEADER.md §7` 自认） |
| D4 | 4.0× 下价格小于名称 | 同现象（`FittedBox.scaleDown`） | 同现象（`ShrinkToFitText`） | 语义照抄，不是回归；改它要动产品口径 |
| D5 | Rust 核心 | 无 | `supermarket-core-rs/` 旁路 crate，**未接 App** | 不在热路径（每次刷新 ~2.7µs），收益≈0 |

## 8. 文件映射（删 Flutter 前的最后一瞥）

| Flutter | Kotlin | 备注 |
| --- | --- | --- |
| `lib/widgets/glass.dart` | `glass/{GlassSurface,GlassRim,GlassPalette}.kt` | 玻璃令牌与八道描边 |
| `lib/widgets/taiji_mark.dart` | `ui/TaijiMark.kt` | 每来一条行情转 1/24 圈，300ms，仅 isLive |
| `lib/widgets/market_session_badge.dart` | `ui/QuoteListHeader.kt`（`SessionBadge`） | 角标 + 语义「市场时段：…」 |
| `lib/utils/market_session.dart` | `common/{MarketSession,MarketHolidays}.kt` | 时段判定 |
| `lib/pages/quote_list_page.dart` | `ui/QuoteListPage.kt` + `QuoteListViewModel.kt` | 页头/列表/错误条/弹层调度 |
| `lib/pages/watchlist_sheet.dart` | `ui/{WatchlistSheet,WatchlistSheetViewModel,WatchlistSheetLogic}.kt` | 弹层 + 判重/上限/推市场 |
| `lib/services/watchlist_repository.dart` | `store/WatchlistRepository.kt` | 持久化 + 迁移 |
| `lib/widgets/hit_target.dart` | 无对应文件 | 见 §7-D2 |
| `docs/{glass-surface-history,glass-background-history,dep-liquid-glass}.md` | 本文件 §2 | 结论已吸收，原文随 Flutter 目录删除 |

## 9. 本文件不负责的部分

- **真机观感**：太极转动、`GlassRim` 在真机上的可辨性、2.0×/4.0× 实际阅读——只能上真机。
- **性能数字**：Flutter 侧 `PERF-AUDIT-2026-11-05.md` 是 Dart 的结论，Kotlin 侧没有等价基线，
  不许直接引用（不同运行时、不同 GC）。
- **后端可用性**：新浪/腾讯接口行为会变，本文件只钉「我们怎么应对」，不钉「接口返回什么」。
