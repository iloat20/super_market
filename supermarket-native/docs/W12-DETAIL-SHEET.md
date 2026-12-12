# W12 静态矩阵（第三批）：详情弹层 —— 先把内容抽出来

上轮记的「弹层测不了」有两个不同原因，这轮先解决其中一个：

| 弹层 | 卡在哪 | 这轮 |
| --- | --- | --- |
| `QuoteDetailSheet` | `ModalBottomSheet` 在 Robolectric 下跑独立 Dialog 窗口，`decorView` 抓不到 | **已解决**（抽内容层） |
| `WatchlistSheet` | 依赖 Hilt `WatchlistSheetViewModel` | 未动 |

---

## 1. 改动：`QuoteDetailSheet` → `DetailSheetContent`

原来内容直接写在 `ModalBottomSheet` 的花括号里，一行都测不了。现在拆成两层：

- `DetailSheetContent(stock, quote, loader, modifier)` —— **纯内容**：30 圆角玻璃卡 + 卡内滚动列（`SheetHandle` / `Title` / `PriceHeader` / 走势区 / `Metrics` / 顶部磨砂带）。没有 `onDismiss`、没有 `SheetState`，职责就是画。
- `QuoteDetailSheet(stock, quote, loader, onDismiss, sheetState)` —— 只剩弹层壳：`ModalBottomSheet` 配置（透明容器 / 直角 / 无把手）+ 调内容层。

拆的时候**一个像素没动**：`GlassSurface(Sheet, 93% 底膜, shadow 12dp, padding 12dp)`、内层 `20/20/10/18`、`Arrangement.spacedBy(12.dp)`、`produceState` 的 key 全部原样搬过去。这也是拆分的前提——不是重构顺手改样式。

状态归属也顺势理清了：`mode`（分时/日 K）与 `scroll` 属于内容，留在 `DetailSheetContent`；开合与手势属于弹层，留在 `QuoteDetailSheet`。

---

## 2. 矩阵：2 数据 × 3 字号 = 6 格

- 数据：A 股四位数价格（贵州茅台 1688.88）、美股九位数价格（BRK.A 712345.67，且带完整开高低/量额）。
- 字号：1.0× / 2.0× / 3.0×。
- 夹具：`KlineLoader(chain = emptyList(), http = { _, _ -> error(...) })` —— 空源必然返回 `Failed`，详情页落 `CHART_ERROR` 占位；不碰网络、不依赖时序。

断言仍是几何不变量（弹层没有 `clearAndSetSemantics`，但用像素更省事，也跟列表卡矩阵同一套判据）：

| 不变量 | 实测 |
| --- | --- |
| 卡片左右各留 12dp | 6 格全部 `left = 24px / right = 756px`（xhdpi 下 12dp = 24px） |
| 墨色文字横向不出卡 | 最坏 3.0× 九位价格：ink 右界 675 ≤ 756 |
| 价格横向不出卡 | 3.0× 时价格缩到 91–444（US）/ 91–377（A 股），都没顶到卡边 |
| 价格纵向随字号下移 | 1.0× 顶部 176 → 2.0× 214 → 3.0× 315（像素），单调递增 |
| 价格不出卡底 | 3.0× 价格底 485 ≤ 卡底 1304 |

两张关键图能看出两件事：

- 3.0× 时价格是**缩**下去的（`ShrinkToFitText`），不是省略号——九位数价格在 3.0× 仍完整。
- 卡片在 2.0× 起就被 640dp 的测试容器夹住并进入滚动（卡高 1280px = 容器满高），这正是真机弹层的行为：内容超屏就滚，不撑破。

---

## 3. 验收

- **270 tests / 0 failures / 28 suites**（新增 `DetailSheetMatrixTest` 1 条，内部 6 格 + 跨字号单调性）。
- `assembleDebug` 通过。
- 基线：`docs/glass-baselines/w12/detail-{1.0x,2.0x,3.0x}-a-share.png`、`detail-3.0x-us-price9.png`。

---

## 4. 没做

- **`WatchlistSheet` 仍未测**：它直接要 Hilt VM。要么把内容抽成 `WatchlistSheetContent(state, callbacks)`，要么给它做个 `@HiltViewModel` 之外的纯状态入口。下一轮做，别在测试里硬塞 Hilt。
- **像素 golden diff 仍不做**：只存图 + 几何断言。
- **真机两项**（太极观感、触控热区）照旧欠着。
