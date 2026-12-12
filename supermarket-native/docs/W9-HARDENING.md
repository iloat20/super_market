# W9 加固第一轮：字号、对比度、语义、预热

> 2026-12-11。范围是「W9 全市场目录」之后的第一轮收口：不改视觉，只让现有玻璃面在**极端字号 / 读屏 / 低对比度 / 冷启动**四种压力下不塌。
> 本轮结束时：`252` 条单测全绿，`assembleDebug` 通过，JVM 基线 7 张（4 张 1.0× + 3 张 2.0×）。

---

## 1. 字号缩放韧性（2.0×）

系统字号到 2.0× 时，列表卡最先崩的两处：

1. **价格折行**：34sp × 2 = 68sp，`1688.00` 自然宽约 300dp，和涨跌胶囊（也随字号翻倍）挤在同一行 → 价格碎成两行、卡片高度翻倍。
2. **标题把按钮挤出去**：订阅弹层的「完成」原本靠 `Spacer(weight(1f))` 顶到右侧，标题变宽后按钮直接跑到卡片外。

### 1.1 价格：等比缩小，**不截断**

新增 `ui/ShrinkToFitText.kt`：单行文字按槽宽 `scaleX` 缩放，语义同 Flutter 的 `FittedBox(fit: scaleDown)`。

- 先以**无限宽**测量拿自然宽度（不触发 ellipsis），再把图层 `scaleX` 压到槽宽；
- 缩放锚在左下角（`TransformOrigin(0f, 1f)`），基线不跑；
- 布局高度用**未缩放**高度——行高不塌，卡片不跳。

为什么不用省略号：`1688.00` 截成 `1688...` 会被读成另一个价格——截断的那几位正好是精度。第一版确实写了 `TextOverflow.Ellipsis`，2.0× 基线里出现 `1688....` 之后立刻回退。

价格之外的真文本（股票名、标题、行内名称）仍用 `Ellipsis`：文字截断可接受，数字不行。

### 1.2 让位规则

| 位置 | 规则 |
| --- | --- |
| 列表卡名称行 | 名称 `weight(1f, fill = false)` + `Ellipsis`；市场角标、停牌角标不缩 |
| 列表卡价格行 | 价格 `weight(1f, fill = false)`（缩），`Spacer(8dp)`，涨跌胶囊不缩 |
| 详情弹层 Title / PriceHeader | 同上（Title 加 `fillMaxWidth`，否则 weight 无处可让） |
| 订阅弹层标题行 | 标题 `weight(1f)`（**吃满剩余**，不 `fill = false`），配额胶囊 + 「完成」右对齐固定 |

订阅弹层标题行那条是踩过的：`fill = false` 时候标题不占剩余空间，「完成」跟着左移悬在中间——要「标题省、按钮钉右」，只能让标题吃满。

### 1.3 触控区

- 订阅行「删除」按钮 `34dp → 44dp`；
- 所有行容器加 `heightIn(min = 44.dp)`——按钮之外整行高度也统一到 44dp，删除按钮不再是「精确点击」的靶子。

### 1.4 2.0× 基线

| 文件 | 尺寸 | 亮芯像素 | 断言 |
| --- | --- | --- | --- |
| `w9-01-list-2x.png` | 780×1688 | 2422 | 卡片高度 ≤ 210dp（实测 **127dp**，1.0× ≈ 97dp） |
| `w9-02-watchlist-2x.png` | 780×1688 | 1832 | 「完成」按钮在 root 内（实测 x 562–716 px，root 780 px） |
| `w9-03-shrink-2x.png` | 780×1688 | — | `1688.00` 全部数字在 120dp 槽内（红字形包围盒 38–267 px，槽 32–272 px） |

`w9-03` 是「缩放不截断」的硬证据：语义 bounds 只反映布局槽位、不反映 `scaleX`，所以直接量**红色字形像素的包围盒**——字形右沿 267 px 落在槽位 272 px 内，说明整串数字被压进去了，不是被切掉。

> 高度 127dp 低于「36sp + 68sp 两行」的直觉值，是因为名与价共用同一行间距预算；关键判据是**没有第三条行**。

---

## 2. 对比度护栏

`ui/ContrastTest.kt` 把 WCAG 公式搬进测试（相对亮度 → 对比度），实测三个真实底：整页底 `#F0EEE9`、列表卡（76% 白膜）、弹层（93% 白膜）。

| 令牌 | 整页底 | 卡面 76% | 弹层 93% |
| --- | --- | --- | --- |
| `ink` | 16.03 | 16.62 | 16.18 |
| `inkSoft` | 5.40 | 5.60 | 5.45 |
| `up` | 4.85 | 5.03 | 4.90 |
| `down` | 5.11 | 5.30 | 5.16 |
| `flat` | 5.37 | 5.57 | 5.42 |
| `action` | 5.04 | 5.23 | 5.09 |

全部 ≥ AA 4.5。两条要点：

1. **膜改深会先崩**：白膜让底变亮，深字对比度**升高**，所以卡面数字天然高于整页底；将来谁把 `CARD` 从 0.76 往下调，卡面这列会先掉线。
2. **旧操作色被钉在测试里**：`#1D6BF3` 实测 4.07:1（14sp 粗体踩在 AA 线下），`#1A5FD0` 5.04:1。测试同时断言「旧色仍然 < 4.5」——谁把 `action` 改回旧蓝，测试立刻红。

`#1A5FD0` 已收进 `GlassPalette.action`，替换了 `WatchlistSheet` 里三处手写 `0xFF1D6BF3`（完成按钮、结果行「+」、按代码添加行）。

---

## 3. 无障碍语义

列表卡的内容是一个整体（名称 + 代码 + 价格 + 涨跌 + 角标），屏幕上却拆成 5 个文本节点。原来的 `Modifier.semantics { contentDescription }` **不合并**子节点——读屏会先念描述、再把价格单独念一遍。

改成 `clearAndSetSemantics`：

- 子节点文字不参与播报，整卡只剩一句 `tileSemantics(...)`；
- `onClick != null` 时补 `Role.Button`，读屏会说「按钮」，双击激活；
- 不用 `mergeDescendants`：Merge 会把子文本拼进播报串，仍然重复。

详情弹层未改：它是模态浮层，卡片本身就是「一屏一件事」，逐段朗读（名称 → 价格 → 指标）比合成一句更好定位，没有合并的必要。

---

## 4. 冷启动预热目录

`QuoteListViewModel` 注入 `SymbolDirectory`，在 `init` 里延迟 `AppConfig.CATALOG_WARMUP_DELAY = 5s` 后 `ensureLoaded()`。

为什么延迟：目录首次要发约 56 页请求（`CATALOG_CONCURRENCY=6`，页间 400ms 起步），和首屏 3s 轮询同时起跑会互相抢带宽；等两轮报价落定再打，用户此时还在看第一屏。

为什么不阻塞：预热失败静默（`SymbolDirectory` 自带 30 天缓存与失败冷却），搜索仍走 `EastmoneySuggest` 联想，功能不受影响。

---

## 5. 验证

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.gradle\jdks\eclipse_adoptium-21-amd64-windows.2'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest --console=plain
```

- `:app:assembleDebug` 通过（AGP 9 产物在 `app/build/intermediates/apk/debug/app-debug.apk`）；
- `testDebugUnitTest`：**252 tests / 0 failures / 23 suites**（新增 `ContrastTest` 3 条 + `GlassSurfaceRenderTest` 3 条 2.0× 用例）；
- 基线产物 `app/build/glass-baselines/` 7 张，已复制到 `docs/glass-baselines/`。

---

## 6. 未做 / 已知限制

- **真机走查仍未做**（无 adb 设备）：2.0× 观感、GlassRim 在真实屏幕上是否可辨，只能等 OPPO PLJ110 到手。
- **极端数字**：`1,234,567.89` 这类超长价格在 2.0× 下会被压到 60% 以下字号（数字完整但偏小）。是否改为「超长时换行并把胶囊下移」需要真机看观感再定。
- **对比度只覆盖文字**：图标描边、玻璃边缘光学（`stroke` 99% 白）不在 WCAG 判据内，未测。
- **页头未移植**：Flutter 的太极 + 秒表 + 时段角标页头仍未决，当前是 Material `TopAppBar`；`ClockTitle` 还是静态文本桩。
- **`EmptyWatchlist` 文案**仍写「点右上角搜索添加」，与实际的「+」按钮不一致。
