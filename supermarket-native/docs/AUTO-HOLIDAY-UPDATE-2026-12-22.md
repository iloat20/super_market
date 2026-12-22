# 节假日日历自动更新（F7 追加需求）· 2026-12-22

> 针对上轮审查 `docs/REVIEW-2026-12-22.md` 的信息级项 **F7**（内置节假日表只写到 2027，
> 2028 起未知日期按交易日降级），用户追加需求：**「节假日表没有时要自动更新」**。
> 本文记录数据源、schema / 缓存文件、触发时机、校验与降级、规则局限，以及验证数字。
> 决策摘要见 `docs/DECISIONS.md` §51；版本号仍为 `2.0.8 (45)`（本轮未改版本号）。

---

## 1. 结论（一句话）

内置表（2026–2027）**不动**，仍是已核验基线与离线兜底；新增不可变**动态覆盖表 overlay** +
本地缓存 `holiday_state.json` + `HolidayRepository`：当「目标年份」超出自定义覆盖
（`year > MarketHolidays.lastCoveredYear`）且缓存也没有时，在冷启动 / 回前台**非阻塞**
拉取（A 股 Timor / 港股 Nager / 美股本地 NYSE 规则），校验合格后原子装入 overlay 并落盘；
失败或数据源未发布走 6h 冷却重试；未知年份继续按交易日降级——不崩、不挡首屏、不额外发报价请求。

---

## 2. 数据源（2026-12-22 实测）

| 市场 | 来源 | URL / 实现 | 说明 |
| --- | --- | --- | --- |
| A 股（SH/SZ 共用一张表） | timor.tech | `https://timor.tech/api/holiday/year/{year}` | `{"code":0,"holiday":{"MM-DD":{"holiday":true,"date":"YYYY-MM-DD",...}}}`；`holiday:false` 是**调休补班**（要开市，跳过）；`holiday:{}` = 国务院尚未公布（**未发布**） |
| 港股 | date.nager.at | `https://date.nager.at/api/v3/PublicHolidays/{year}/HK` | JSON 数组，每项 `{date, localName, name, ...}`；**含周末条目**（需过滤）；**不给半日市**（按规则推导，见 §3.4） |
| 美股 | 本地规则 | `common/NyseHolidays.kt`（零网络） | Nager 的 US 数据混有 Columbus Day / Veterans Day / Lincoln 等非 NYSE 假日，且 2028 会把 2027-12-31 误标成 New Year 补休（NYSE 规则是**元旦逢周六不提前休市、12/31 照常开市**），因此不用第三方源、直接按 NYSE 规则算 |

约束：`OkHttpGet` 关了重定向跟随（`followRedirects(false)`），上述 URL 均已实测 **HTTPS 直达 200、无重定向**；
URL 拼装走 `requireHttps`（`source/HolidayWire.kt`），scheme 错属于编码错误而不是网络失败。

实测对照（真实报文已内嵌为 `HolidayWireTest` 夹具，测试**不访问网络**）：

- **timor 2027**（36 条，含 5 条调休补班 + 若干周末）：`holiday==true` 过滤周末后 18 条，与内置 A 股 2027 表**逐条一致**
  （0101、0205、0208–0212、0405、0503–0505、0609、0915、1001、1004–1007）。
- **timor 2028**：`{"code":0,"holiday":{}}` → 视为**未发布**：不写缓存、不标记完成、6h 冷却重试，绝不把空表当成功覆盖。
- **nager HK 2026**（17 条）：滤周末 14 条 = 内置 `hkDays` 2026 逐条相等；推导半日 `{20260216, 20261224, 20261231}` = 内置 `hkHalfDays` 2026。
- **nager HK 2027**（17 条）：滤周末 13 条 = 内置 2027 逐条相等；推导半日 `{20270205, 20271224, 20271231}` = 内置 2027 半日表
  （2027-02-06 农历年初一是周六，被过滤但仍在报文里，半日推导据此得到 2/5；12/25 周六不产生全天，12/24 仍是半日）。
- **nager HK 2028**：滤周末 14 条（0126–0128、0404、0414、0417、0501、0502、0529、1002、1004、1026、1225、1226）；半日 `{20280125}`。
- **NYSE 规则**：2026/2027 与内置 `usDays` / `usHalfDays` 逐条相等；2028 钉死为
  全天 `{0117, 0221, 0414, 0529, 0619, 0704, 0904, 1123, 1225}`（元旦 1/1 周六不补休、2027-12-31 周五开市），半日 `{20281124}`（12/24 是周日）。

---

## 3. 结构

### 3.1 内置基线 + 动态 overlay（`common/MarketHolidays.kt` + `common/HolidayOverlay.kt`）

- `MarketHolidays.byMarket` / `halfDays` **保持不变**（`SpecParityTest`、截图测试的既有契约不动）。
- 新增 `@Volatile private var dynamicOverlay: HolidayOverlay = HolidayOverlay.EMPTY`，写侧
  `installOverlay(next)` 整体替换（相等则返回 false、不递增版本），读侧无锁读一次引用 → 任意线程安全。
- `isClosedOn` / `isHalfDayOn`：**先查内置表，再查 overlay**。overlay 构造时就把
  `year <= lastCoveredYear` 的键过滤掉，从结构上杜绝第三方数据改写已核验的 2026/2027 基线。
- A 股 SH/SZ 仍是**同一个 Set 实例**（overlay 同样镜像）；未知 region 在 `Market.fromRegion` 落回 SH，与内置口径一致。
- `revision: StateFlow<Int>`：每次真正替换 / 复位 +1；`coversYear(year) = year <= lastCoveredYear || overlay.coversYear(year)`；
  `builtInCoversYear(year)` 单独保留确定性口径（测试用）。
- `resetOverlay()` 只给测试隔离用。

### 3.2 缓存文件与 schema（`store/HolidayStateCodec.kt`）

- 文件：`context.filesDir/holiday_state.json`（**新** `JsonFileStore`，与 `user_state.json` 物理隔离）；
  经 Hilt `@Provides @Singleton @Named("holidayStore")` 注入；`KeyValueStore` 键 `holiday_state.v1`。
- schema v1（紧凑 JSON）：

```json
{
  "version": 1,
  "savedAt": 1797990000000,
  "lastFailureAt": 0,
  "years": {
    "2028": {
      "full": { "SH": [20280103, "..."], "HK": ["..."], "US": ["..."] },
      "half": { "HK": [20280125], "US": [20281124] }
    }
  }
}
```

- 只存 `year > lastCoveredYear` 的年份（内置 2026/2027 永不入缓存）；A 股只存 `"SH"`（解码时镜像给 SZ）。
- `lastFailureAt`：`0` = 无失败；正数 = 最近一次失败 / 未发布 / 报文不合格的时刻（epoch ms）——随缓存落盘，**进程重启冷却仍生效**。
- 节假日数据**没有 TTL**（`savedAt` 仅诊断用）：年份一旦拉齐就不重复联网，下一年的拉取由「目标年」推进自然触发。
- 解码校验：`version != 1` / 畸形 / 缺字段 → 整份返回 `null`（按无缓存处理，触发重拉并自愈覆盖写）；
  单个市场-年份须重新通过 `HolidayRules`（升序去重、真实日期、工作日、数量区间、半日不与全天重叠），
  不合格的**那一项**丢弃、其余有效项照常恢复；非整数数组元素 / 未知市场名 / `SZ` 键忽略；半日必须跟着同市场全天的有效表走。

### 3.3 校验（`common/HolidayRules.kt`）

| 市场 | 内置实测（2026/2027） | 全天下限 | 全天上限 | 半日上限 |
| --- | --- | --- | --- | --- |
| A 股（SH/SZ） | 17 / 18 | 14 | 24 | 0（A 股无半日市） |
| 港股 | 14 / 13 | 11 | 20 | 3 |
| 美股 | 10 / 10 | 9 | 12 | 2 |

- 规则：键表升序且去重 → 每个键属于该年 → 是真实日历日（`20280230` 被拒）→ 周一至周五 → 数量在区间 → 半日不与全天重叠。
- 锚点：下限低于内置实测最小值（留春节/国庆落周末的年度波动余量），上限高于实测最大值；
  半截报文（如只有 1–5 条）必被拒。内置 2026/2027 表全部通过同一校验（`HolidayOverlayTest`）。

### 3.4 港股半日市推导（`source/HolidayWire.kt::deriveHkHalfDays`）

Nager 不给半日市。按港交所规则只推三天：**农历年初一前一天**、**12/24**、**12/31**——且只在
「周一至周五、且不是全天休市、且属于本年度」时算半日：
- 农历年初一从 `localName` 含「年初一」或 `name == "Lunar New Year"` 的条目找（该条目即便是周六也在数组里）；
- 找不到年初一条目时只跳过「除夕半日」（不整份拒收，全天表仍可用）；12/24、12/31 直接按年构造。

### 3.5 美股 NYSE 规则（`common/NyseHolidays.kt`）

元旦（周日顺延周一；**周六不补休**）、MLK 1 月第 3 周一、Washington 2 月第 3 周一、
Good Friday（匿名格里高利算法算 Easter，复活节前两天）、Memorial 5 月最后一个周一、
Juneteenth 6/19（周六→周五、周日→周一）、Independence 7/4（同）、Labor 9 月第 1 周一、
Thanksgiving 11 月第 4 周四、Christmas 12/25（周六→周五、周日→周一）；
半日市 = 感恩节次日 + 12/24（工作日且非全天休市）。

---

## 4. 触发时机与生效路径

| 环节 | 位置 | 行为 |
| --- | --- | --- |
| 冷启动 | `QuoteListViewModel.init` | `viewModelScope.launch { holidays.ensureFresh() }`（**非阻塞**；构造器第 5 参 `holidays: HolidayRepository? = null`，既有 4 参测试不受影响；生产由 Hilt 注入） |
| 回前台 | `QuoteListViewModel.onResume` | `engine.resume()` 之后再非阻塞调一次 `ensureFresh()`（跨年 / 冷却已过时补拉；已覆盖则零请求） |
| 只在启动/回前台 | `MainActivity` ON_START → `vm.onResume()`；ON_STOP → `vm.onPause()` | 无后台服务、无新权限、无 WorkManager / AlarmManager |
| 目标年 | `HolidayRepository.targetYears(now)` | 当前**北京年**；**12 月额外预取次年**（跨年后第一次打开即使离线也有 2028 日历） |
| 判定缺失 | `ensureFreshLocked` | ① 美股缺年 → `NyseHolidays` 本地算 + 校验（零网络、不受冷却影响）；② `needs` = 目标年里 `> lastCoveredYear` 且 overlay 未覆盖的 `(year, SH)` / `(year, HK)` |
| 拉取 | `HolidayRepository.fetch` | `http.get(uri, emptyMap())`；HTTP 非 200 / 网络异常 / `Invalid` / `NotPublished` → 计入 failures；`CancellationException` **原样抛出**（不设冷却、不写盘） |
| 单飞 | `Mutex` | init 与 ON_START 几乎同时触发 → 后到者排队，进来发现已覆盖/冷却中 → 零额外请求、零写盘 |
| 安装 | `MarketHolidays.installOverlay(next)` | 接受的新表合并进当前 overlay（`withMarketYear` 只替换该市场该年），不可变新实例原子替换；相等不递增版本、不回调 |
| 落盘 | `store.write("holiday_state.v1", encode(...))` | 仅当 overlay 变化或失败状态变化才写；写盘异常吞掉（内存 overlay 已生效，不崩） |
| 冷却 | `AppConfig.HOLIDAY_RETRY_COOLDOWN = 6.hours` | 有缺失且未 `force` 且 `now - lastFailureAt ∈ [0, 6h)` → 不联网，状态 `Unavailable("节假日拉取冷却中")`；6h 后**只重试仍缺的「年份 × 市场」**；时钟回拨（`now < lastFailureAt`）视为可重试，不会永久锁死 |
| UI 生效 | `QuoteListHeader.kt` | `rememberSession` / `rememberSessionsByRegion` 用 `collectAsStateWithLifecycle` 订阅 `MarketHolidays.revision`，作为 `remember` 与 `LaunchedEffect` 的 key → overlay 一变**立刻重判**时段角标，不等 30s 定时器 |
| 引擎生效 | `PollingEngine.reschedule()` | 仓库回调（`AppModule` 注入 `onOverlayInstalled = { engine.reschedule() }`）：循环在跑时发 `rescheduleSignal`（CONFLATED）；`awaitNextRound` 用 `select { wakeUp → 立即 poll; rescheduleSignal → 回顶部按最新日历重算 wait }` —— **只重算休市定时器、不 poll**，不因日历更新多发一轮报价请求；循环未跑 / 已暂停时 no-op |

状态流 `HolidayRepository.status: StateFlow<HolidayUpdateStatus>`：
`Idle` → `UpToDate`（已覆盖、零请求）/ `Updated(years)`（新装入）/ `Unavailable(reason, updatedYears)`（失败 / 未发布 / 冷却中；`updatedYears` 为部分成功装入的年份）。

---

## 5. 失败降级矩阵

| 情形 | 行为 |
| --- | --- |
| 目标年已由内置表覆盖（2026/2027，含 2026-12 目标 {2026, 2027}） | 零请求、零写盘，`UpToDate` |
| 缓存命中（含跨年后离线冷启动） | 首次 `ensureFresh` 读缓存 → 校验 → 装 overlay（并回调重算引擎）；零请求；`UpToDate` |
| 数据源空表（timor `holiday:{}` / nager `[]`）= 未发布 | `NotPublished`：**不写进 overlay、不写进缓存、不标记完成**；`coversYear` 为 false；记 `lastFailureAt` → 6h 冷却后重试 |
| 报文畸形 / 字段漂移 / 数量不足 / 含周末 / 非法日期 / 半日与全天重叠 | `Invalid(reason)`：整份拒收；**不覆盖已有好数据**（已装入的 SH 等保留，缓存仍留好表）；记失败 → 冷却重试 |
| 部分成功（如 SH 成功、HK 500） | SH + US 照常装入并落盘；HK 缺失；`Unavailable(reason, updatedYears={2028})`；6h 后只重试 HK（不再打 timor） |
| 网络异常 / HTTP 非 200 | 同上，失败原因含 `网络异常：…` / HTTP 状态标签 |
| 协程取消（`CancellationException`） | 原样抛出：不设冷却、不写缓存、不落半截状态（与 `PollingEngine` / `SymbolDirectory` 同约定） |
| 写盘失败（磁盘满等） | 吞掉异常：内存 overlay 已生效，状态照常 `Updated`；下次写入 / 冷启动再试 |
| 缓存损坏 / `version` 不符 | 按无缓存处理 → 重新拉取并覆盖写自愈 |
| 冷却中且已有一半数据（如只有 US 规则算出的 2028） | 未知日期的 A 股 / 港股继续按交易日降级（旧行为）；已知的 US 照常生效 |
| 时钟回拨 | 不视为冷却（可重试），不会把失败当成永久冷却 |

---

## 6. 规则局限与风险（如实记录）

1. **美股临时休市 / 临时半日市算不出来**：国葬、极端天气、交易所技术故障等临时公告不在 NYSE 年度规则内，
   也拿不到（不走第三方日历）。遇到时按交易日处理：界面显示「交易中」但无行情，报价停留在旧价。
2. **A 股 / 港股依赖第三方源**：`timor.tech`、`date.nager.at` 是公开免费接口，存在可用性、限流、字段命名变化风险。
   - nager 若改了「農曆年初一」的 `localName`/`name`：全天表仍可用，只缺「除夕半日」；
   - nager 若不可用：港股 2028+ 降级按交易日（全天表也不会错标，只是节假日显示「交易中」）；
   - timor 若不可用或尚未发布：A 股 2028+ 降级按交易日。两者都不会崩、不会卡启动，6h 后自动重试。
3. **数据源发布时机**：timor 对国务院未公布的年份返回空表（2028 当前实测如此）→ 只有公布后（通常 11–12 月）才会补齐；
   这是数据源的正常节奏，不是失败。
4. **港股半日市是规则推导而非源数据**：只覆盖「农历年初一前一天 / 12/24 / 12/31」三条规则；若港交所临时安排半日市不会自动获知。
5. **未在真机验证**：本轮验证为 JVM 单测（467 条）、Roborazzi 截图校验、release APK 构建；真实网络下的首次启动/跨年行为未在真机跑过。
6. 版本号仍为 `2.0.8 (45)`（本轮未改版本号）；上轮信息级项 F5（`PollingEngine.start()` 复位语义）、F6（空自选口径）不在本需求范围内，未改。

---

## 7. 改动文件

**新增（主代码，6 个）** — 均在 `app/src/main/kotlin/app/supermarket/`：

| 文件 | 职责 |
| --- | --- |
| `common/HolidayOverlay.kt` | 不可变动态覆盖表（只收 `year > lastCoveredYear`、SH/SZ 共享实例、`covers` / `coversYear` / `withMarketYear` / `years`） |
| `common/HolidayRules.kt` | 数据校验（升序去重、真实日期、工作日、数量区间、半日不重叠） |
| `common/NyseHolidays.kt` | NYSE 全天 / 半日规则（含 Easter 匿名格里高利算法） |
| `source/HolidayWire.kt` | timor / nager 协议解析（`Ok` / `NotPublished` / `Invalid`）、港股半日推导、https URL |
| `store/HolidayStateCodec.kt` | `holiday_state.json` schema v1 编解码与脏缓存拒收 |
| `store/HolidayRepository.kt` | 自动更新器（缓存 / 目标年 / 拉取 / 校验 / 冷却 / 落盘 / 状态流） |

**修改（主代码，6 个）**：`common/MarketHolidays.kt`（`@Volatile` overlay、`revision`、`installOverlay` / `resetOverlay`、`builtInCoversYear` / `coversYear`、查询叠加 overlay）、
`AppConfig.kt`（`HOLIDAY_RETRY_COOLDOWN = 6.hours`）、`di/AppModule.kt`（`holidayStore` + `HolidayRepository`、`onOverlayInstalled = engine.reschedule()`）、
`feed/PollingEngine.kt`（`rescheduleSignal` + `awaitNextRound` 的 select 等待）、`ui/QuoteListViewModel.kt`（第 5 参 `holidays` + init / onResume 非阻塞触发）、
`ui/QuoteListHeader.kt`（`rememberSession` / `rememberSessionsByRegion` 订阅 `revision`）。

**测试**：
- 改：`app/src/test/kotlin/app/supermarket/common/MarketHolidaysTest.kt` —— 跨年过期断言改为
  `calendar coverage gap is detected and closed by dynamic overlay`（保留内置表不变量；把「缺失年份被检测到 + overlay 闭合」作为新护栏；若真实年份已超过 `lastCoveredYear`，只断言「内置表必然没覆盖这一年」）。
- 新增（8 个文件 / 50 条）：

| 文件 | 条数 | 覆盖 |
| --- | --- | --- |
| `common/HolidayOverlayTest.kt` | 10 | overlay 规范化（不收内置年、SH/SZ 同实例、`withMarketYear`、`installOverlay` 相等不递增版本、`resetOverlay`）；`HolidayRules` 阈值锚定内置实测值 + 合法 2028 合成表通过 + 截断/超限/周末/假日期 `20280230`/跨年/乱序重复/半日与全天重叠被拒 |
| `common/NyseHolidaysTest.kt` | 5 | 2026/2027 与内置全天+半日逐条相等；2028 预期钉死（无 `20280101`、2027-12-31 开市、11/23 全天、11/24 半日、12/24 不推）；Easter 已知值（2026-04-05 / 2027-03-28 / 2028-04-16 / 2029-04-01）；周末顺延规则；overlay 下 `MarketSession.of` = `Rest.Holiday`、`TradingDay.isTradingDay=false`、`tradingWindows` 空、`nextWindowStart` → 次日 09:15 北京、`SessionAwareCadence` 长等待（休市日 0 轮询）、港股半日 12:30 已收盘、美股 MLK 与半日市 |
| `source/HolidayWireTest.kt` | 9 | 真实报文夹具：timor 2027 = 内置 A 股 2027 逐条相等且补班日不入表；timor 2028 `{}` → `NotPublished`；timor 畸形/错误码/缺字段/假日期/跨年/只有周末/数量不足被拒；nager 2026/2027 真实报文滤周末后 = 内置 HK 全天，推导半日 = 内置 HK 半日；nager 2028 = 14 天 + 半日 `{20280125}`；nager `[]` → `NotPublished` 与各类畸形/截断被拒；半日推导边界（年初一在周六、前一天已是全天、12/24 已是全天、找不到年初一）；URL 为 https 直达且 host/path 正确 |
| `store/HolidayStateCodecTest.kt` | 8 | encode→decode round-trip（含时间戳、schema 字段）；`lastFailureAt=0 ↔ null`；空 overlay；畸形/版本不符→null；缓存里的内置年份被忽略；脏市场条目逐项丢弃而好条目存活（短表、周末键、半日重叠、无全天表的半日、`SZ` 键、未知市场、非整数元素）；编码产物可被重新校验通过 |
| `store/HolidayRepositoryTest.kt` | 11 | 2028 触发拉取（timor + nager 各一次、URI 精确、overlay 生效、`Updated({2028})`、回调一次、落盘、再调零请求零写盘）；缓存命中离线冷启动零请求并恢复 overlay；12 月预取次年 + 跨年离线可用；`targetYears` 北京时区边界；内置年份零请求零写盘；部分成功 → 6h-1ms 冷却零请求 → 恰好 6h 只重试缺的 HK → 半截报文被拒且不覆盖好数据 → 再 6h 成功清冷却 → 齐全后 `force` 也零请求；未发布（空表）不算成功、冷却重试后补齐；网络异常冷却 / `force` 跳过 / 时钟回拨不锁死；取消原样抛出且零写盘、不设冷却；写盘失败不崩；损坏缓存自愈 |
| `feed/PollingEngineRescheduleTest.kt` | 3 | 2028-01-03 上午 3s 轮询 → 装 overlay + `reschedule()`：等待立刻变「睡到 2028-01-04 09:15」且**零额外报价请求**、旧 3s 定时器不再提前醒、次日 09:15 恢复 3s 轮询；长等待（凌晨等 09:15）中 `reschedule` 顺延到次日、原定 09:15 不醒、零请求；未启动 / 已暂停时 `reschedule` 是 no-op（不复活轮询） |
| `ui/HolidayRefreshTriggerTest.kt` | 2 | VM `init` 非阻塞触发 `ensureFresh`（拉 2 次、overlay 覆盖 2028、`Updated`）且不额外发报价请求；`onResume` 已覆盖 → 零节假日请求（报价只多 resume 自带 1 轮）；节假日源全挂时报价照常出数、`Unavailable`、冷却内回前台不再请求 |
| `ui/HolidayRevisionSessionTest.kt` | 2 | Robolectric + 真组合：`refresh=false`（关掉 30s 定时器）下，装 overlay 后页头角标立刻「交易中 → 休市」，复位立刻回「交易中」；`rememberSessionsByRegion` 只有被标休市的 SH 变 `Rest.Holiday`，HK 照常 `Trading` |

所有新测试只用 `FakeHttp` + `MemoryKeyValueStore`（+ `FakeClock` / `testScheduler` 虚拟时间），**不访问真实网络**。
涉及全局单例 `MarketHolidays` overlay 的测试一律 `try/finally` 或 `@After` `resetOverlay()`。

---

## 8. 验证结果（2026-12-22）

| 门槛 | 结果 |
| --- | --- |
| `:app:testDebugUnitTest`（`-Dorg.gradle.jvmargs="-Xmx2g -XX:MaxMetaspaceSize=512m" --no-daemon --no-parallel`） | ✅ **64 套件 / 467 条 / 0 失败 / 0 跳过**（上轮 56 套件 / 417 条；本轮 +8 套件 / +50 条，未删/弱化既有断言） |
| `:app:verifyRoborazziDebug` | ✅ 通过（截图基线 `app/src/test/screenshots/list-three-tiles.png` 未变、未重录） |
| `:app:assembleRelease`（compose 渠道，默认，不加 `-PdevChannel`） | ✅ 首跑在 `:app:minifyReleaseWithR8` 时 Gradle 守护进程消失（14GB 机上残留 Kotlin daemon 抢内存，属已知 native OOM 类）；清理残留 java 进程后同参数重跑 BUILD SUCCESSFUL |
| 既有跨年断言适配 | `MarketHolidaysTest::calendar coverage gap is detected and closed by dynamic overlay` 取代原「calendar is not expired yet」——保留内置表不变量，把缺口检测 + overlay 闭合变成新护栏 |

Release APK：`app/build/outputs/apk/release/app-release.apk`（applicationId `app.supermarket.compose`，`versionCode 45` / `versionName 2.0.8`）

- 大小 **2,088,285 B**（上轮 2,071,901 B → **+16,384 B / +0.79%**；新增 6 个主代码类 + 正则/JSON 解析与缓存逻辑）
- sha256 `B45FF50FCEA5738FE8B13B07DEFE5595C589ADFD8F297EE2CCD68FFF14BFC56F`
- 构建时间 2026-12-22 22:35:10（本轮改动全部落地后重出）