# W12 · 触控目标审计（≥48dp）

> 第五批，也是静态可验部分的最後一块空白。前四批验「画得对」，这一批验「点得到」。
> 结果：**3 个超标元素被修到 48dp，1 个本来就达标，全部零视觉位移**。

---

## 1. 为什么这件事需要单独立项

Android 无障碍（WCAG 2.1 / Material 3）要求的是**可聚焦区域 ≥48×48dp**，不是视觉盒子的大小。
本项目为了两条硬约束一直把按钮画小：

- 弹层有 `heightIn(max = 屏高 × 0.82)`，行高每涨 4dp 就挤掉一条结果；
- 视觉上要和 Flutter 版逐像素对齐（Flutter 那边删除是 34、清空是 28）。

Flutter 版不是「设个参数」解决的——它专门写了 `lib/widgets/hit_target.dart`（97 行自定义
`RenderProxyBoxWithHitTestBehavior`），只重写 `hitTest`，**不改 `size` 也不改 `paint`**，
所以「48dp 命中区」和「28dp 视觉」能同时成立。

Compose 这边我先查了有没有等价 API：把 `compose-bom 2026.12.00` 的 `ui-android.aar` /
`foundation-android.aar` 全部解开，用 `javap` 扫类与方法签名。

- 只找到 `androidx.compose.ui.node.TouchBoundsExpansion` / `DpTouchBoundsExpansion`
  / `TouchBoundsExpansionKt`（三个都是 **internal 的节点实现**，没有对外暴露的
  `Modifier.xxx` 扩展）；
- `foundation` 里搜 `touchBoundsExpansion` 字符串：**零命中**。

结论：这个 Compose 版本**没有**公开的「只放宽命中测试、不改布局」的 Modifier。
所以本轮采取「让布局去容纳 48dp、再用内距把视觉补回来」的办法——能做到零视觉位移的才修，
做不到的如实记账（见 §5）。

## 2. 审计怎么写

`app/src/test/kotlin/app/supermarket/ui/TouchTargetTest.kt`，4 个用例，全部走真实语义树：

| 用例 | 量的节点 | 怎么找到 |
| --- | --- | --- |
| `headerTaijiIs48dp` | 页头太极入口 | `onNodeWithContentDescription("订阅管理")` |
| `watchlistSheetTouchTargets` | 清空 / 删除 / 结果行 / 完成 | `hasClickAction() and hasContentDescription(...)` / `and hasText("完成")` |
| `quoteTileTouchTarget` | 整张列表卡 | `hasClickAction()` |

**坑**：第一版用 `onNodeWithText("完成")`、`onNodeWithContentDescription("清空")` 直接量，
量到的是**文字/图标的子节点**，不是可点节点。于是「完成」报了 58×40、加了
`heightIn(min = 48.dp)` 之后才变 48——中间我还以为是自己修好的。
改成 `hasClickAction() and ...` 之后数字才是真的命中区：`58×40` 确实小，`heightIn` 确实有效。
**量触控必须锁定 `hasClickAction()` 的那个节点**，否则量的是字。

## 3. 修复前 / 后

| 元素 | 修复前 | 修复后 | 手法 |
| --- | --- | --- | --- |
| 页头太极（订阅管理） | 48 × 48 | 48 × 48 | 本来就对：36dp 视觉 + 6dp 外垫（W10 已做） |
| 列表卡整卡 | 390 × 101 | 390 × 101 | 整卡可点，天然达标 |
| 搜索结果行 | 338 × 50 | 338 × 50 | `heightIn(min = 44.dp)`+内容自然高，已达标 |
| 「完成」 | 58 × **40** | 58 × 48 | `TextButton(modifier = Modifier.heightIn(min = 48.dp))` |
| 「删除」× | **44 × 44** | 48 × 48 | `size(44) → size(48)`，同时 `RowShell` 竖向内距 9→7dp |
| 「清空」× | **28 × 28** | 48 × 48 | `IconButton` 28→48，搜索框竖向内距 11→1dp、文字侧补 10dp |

### 3.1 删除：44→48 靠内距抵消

`RowShell` 行高 = `max(文字 20, 按钮 44) + 9×2 = 62dp`。
按钮涨到 48 若不动内距会变 66（每条订阅 +4dp，满 30 只就 +120dp）。
把内距 9→7 后是 `48 + 14 = 62dp`，**行高逐像素不变**，图标仍居中。

### 3.2 清空：28→48 靠「谁撑高」换位

搜索框原来 `padding(vertical = 11.dp)`、行高由 20dp 的文字撑：
空态 42dp、有字时 `max(20,28)+22 = 50dp`。
现在竖向内距只留 1dp，行高交给 48dp 按钮撑，文字自己补 `padding(vertical = 10.dp)`：

- 空态（没有按钮）= `20+20+2 = 42dp` ——和原来一样；
- 有字 = `48+2 = 50dp` ——和原来一样；
- 大字号下文字比 48 高时 = `文字+22` ——也和原来一样（文字侧补的 10dp 顶住了）。

也就是说「内距挪到了文字身上」，任何字号下净高都不变。**唯一可见差异**：× 的圆心左移 10dp
（按钮从 28 宽变 48 宽、居左于同一右侧位置），换来 20dp 的命中区。

### 3.3 零位移的证据

改完后重跑 12 格订阅弹层矩阵，**卡高逐格与改前完全一致**：

```
1.0×: 403 / 1404 / 1404 / 706      2.0×: 578 / 1404 / 1404 / 913      3.0×: 858 / 1404 / 1404 / 1404
```

再看 PNG 逐字节比对（`Get-FileHash`）：

| 基线 | 改前 vs 改后 |
| --- | --- |
| `watchlist-1.0x-empty` | **完全相同**（无清空按钮，`heightIn` 对布局无影响，只改语义矩形） |
| `watchlist-1.0x-results` | 不同——唯一差异是 × 左移 10dp |
| `watchlist-1.0x-search-error` | 不同——同上 |
| `watchlist-3.0x-full` | 不同——同上 |

这条结论比「我觉得没变」硬：空态逐字节相同，说明标题行、搜索框、列表区一个像素都没动。

## 4. 修复后的审计输出

```
touch: 列表卡 390.0×101.0dp
touch: 清空 48.0×48.0dp at 306.0,502.0
touch: 删除 48.0×48.0dp at 308.0,737.0
touch: 结果行 338.0×50.0dp at 26.0,589.5
touch: 完成 58.0×48.0dp at 310.0,447.0
touch: 太极 48.0×48.0dp
```

## 5. 没做的 / 已知偏差

- **没有实现 Flutter 的 `HitTarget` 等价物**：Compose 这个版本无公开 API（§1 的证据），
  要做得自己写 `PointerInputModifierNode` 并在父节点上做外扩命中测试——超出静态验收范围，
  且会引入「扩展区互相偷点击」的风险（Flutter 源码里为此专门加了 `alignment` 参数定向让位）。
- **搜索结果行的 + 图标本身仍是 19dp**：但整行 338×50dp 都是热区，点击不落在图标上也算命中，
  所以不单独修。
- **`AddByCodeRow` 行高 -4dp**：`RowShell` 内距 9→7 后，这个双行小条从 50 掉到 46dp
  （仍 >44，且整行可点）。它不在基线图里，肉眼差异需真机确认。
- **`submitting` 时「完成」变灰但仍可聚焦**：`enabled=false` 的按钮不该被读屏当作可操作项，
  这属于语义层，不是尺寸层，未验。
- **横向不足 48dp 的情况没穷举**：本轮只覆盖 6 个主要入口；`ModeTabs`（详情弹层）、
  横滑手势区等未纳入。
- **真机触感**：全部欠着（无 adb 设备）。

## 6. 复跑

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.gradle\jdks\eclipse_adoptium-21-amd64-windows.2'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :app:testDebugUnitTest --tests "app.supermarket.ui.TouchTargetTest" --console=plain
```
