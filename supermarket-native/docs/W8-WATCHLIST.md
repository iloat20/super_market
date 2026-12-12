# W8 订阅管理弹层（含搜索）· 落地记录

> 目标是补齐 W7 之后剩下的两块玻璃面（搜索、订阅管理），顺手修掉「冷启动
> 永远是空列表」这个会直接让日用的缺口。
> 2026-12-11 · 状态：**代码完成、235 条单测全绿、JVM 基线出图；真机走查待做**。

---

## 1. 为什么先做它

- W7 只覆盖了列表卡与详情弹层；**搜索与订阅管理在 Kotlin 版里根本不存在**，
  而它们正是「第二块玻璃面」。
- `WatchlistRepository.load()` 此前**没有任何调用方** —— 应用启动进列表页是空的，
  默认订阅（茅台/平安/苹果）只存在于存档逻辑里，从没被读出来。
- 没有增删入口，用户只能看默认那几只，谈不上日用。

---

## 2. 交付

| # | 内容 | 文件 |
| --- | --- | --- |
| 1 | 订阅管理弹层：搜索 + 添加/删除 + 配额 + 「完成」落盘 | `ui/WatchlistSheet.kt` |
| 2 | 弹层状态机：防抖、过期响应丢弃、错误三分、草稿语义 | `ui/WatchlistSheetViewModel.kt` |
| 3 | 纯规则（判重/配额/至少 1/按代码推市场） | `ui/WatchlistSheetLogic.kt` |
| 4 | 冷启动读存档（修缺口） | `ui/QuoteListViewModel.kt` |
| 5 | 详情 K 线加载器只建一次（原来每次重组都 new 一个 OkHttp 客户端） | `MainActivity.kt` |
| 6 | 顶栏「+」入口 | `MainActivity.kt` |

玻璃：`GlassSurface(GlassRadius.Watchlist = 28, 93% 同色膜, shadow = 12dp)`，
`ModalBottomSheet` 只当手势/遮罩外壳（透明容器、直角、无 Material 把手）。

---

## 3. 交互口径（与 Flutter `watchlist_sheet.dart` 对齐）

1. **取消 = 零改动**：增删只改草稿，点「完成」才 `watchlist.save`。
2. **至少 1 只、至多 30 只**：删最后一只 / 加第 31 只都只出提示，不改草稿。
3. **判重按身份键 `code@region`**：公司改名（贵州茅台 → 贵州茅台酒）不会变成两张卡。
4. **按代码添加只在「能推出市场」时出现**：A 股 6 位、港股 5 位；美股字母代码
   合法但缺交易所，只能走搜索 —— 否则加进来是三个 `--`。
5. **搜索错误三分**：搜索中 / 服务不可用 / 真没搜到，三种文案必须不同。

## 4. 搜索管道

```
输入 → trim → 250ms 防抖（新输入取消旧 job）
     → GET 东财 suggest（一次 20 条）
     → parse（市场/号段/衍生品/交易所四道闸在 EastmoneySuggest 里）
     → merge(本地目录优先, 远端独有追加) → 最多 12 条
```

两条防串词：

- `remoteFor`：远端结果只在「它回答的关键词 == 当前关键词」时参与合并；
- `requestSeq` + job 取消：换关键词时旧请求真的停（`CancellationException` 直接
  上抛，不吞）。

目录（`SymbolDirectory`）只负责「没网也能搜」，`ensureLoaded()` 在弹层打开时
**异步**触发，绝不挡输入。

---

## 5. 测试

`./gradlew :app:testDebugUnitTest` → **235 条，0 失败**（新增 15 条）：

- `WatchlistSheetLogicTest`（9）：远端串词丢弃、本地优先去重、12 条上限、空关键词、
  按代码添加的四条闸、同名不同码、配额 30、至少 1、手输代码推市场。
- `WatchlistSheetViewModelTest`（6）：start 重置草稿、250ms 后合并、**旧关键词响应
  整批丢弃**、离线报「服务不可用」而不是空结果、草稿不落盘直到 commit、
  重复添加只出提示。
- `GlassSurfaceRenderTest` 新增 **w7-04 基线**（订阅弹层卡，亮芯像素 1370）。

基线：`docs/glass-baselines/w7-04-watchlist.png`（390×844@xhdpi）。

---

## 6. 已知限制 / 留给下一步

- **全市场目录抓取器**已在 W9 接上（新浪翻页，见 `docs/W9-CATALOG.md`）：首次打开
  弹层触发抓取（约 56 页），之后 30 天走缓存，搜索可完全离线；抓取期间仍可走
  东财联想。
- **没接触觉反馈**：Flutter 版添加/删除有 `HapticFeedback.lightImpact`，Compose
  侧暂缺（可选，不影响功能）。
- **真机未走查**：本机 `adb devices` 空。接真机时要看：键盘弹起时卡片是否被
  `imePadding` 顶住、长列表（30 只 + 12 条结果）滚动是否跟手、下滑关闭与
  列表滚动是否抢手势。
- 目录/搜索失败时提示只出现在弹层内，不写进列表页状态条（与 Flutter 一致）。
