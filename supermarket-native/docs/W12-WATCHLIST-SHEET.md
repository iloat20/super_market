# W12 · 订阅弹层矩阵（状态 × 字号）

> 第四批静态矩阵。前三批：页头 36 格（`W12-STATIC-MATRIX.md`）、列表卡 25 格（`W12-SURFACE-MATRIX.md`）、详情弹层 6 格（`W12-DETAIL-SHEET.md`）。
> 本批把 `WatchlistSheet` 也纳入「不靠真机就能验错」的范围，12 格全绿，总计 **270 单测**。

---

## 1. 为什么这次不用先抽内容层

详情弹层当时必须先抽 `DetailSheetContent`，因为它把内容直接写在 `ModalBottomSheet {}` 花括号里——Robolectric 下弹层跑独立 Dialog 窗口，`activity.window.decorView` 抓不到。

订阅弹层在 W8 就已经把它拆成两层：

```kotlin
WatchlistSheet(initial, sheetState, onDismiss, vm = hiltViewModel())   // 弹层壳
  └─ WatchlistSheetCard(ui, onQueryChange, onAdd, onAddByCode, onRemove, onCommit, modifier)
       └─ GlassSurface(GlassRadius.Watchlist, α=SHEET, shadow 12dp)
```

第 111 行的注释当时就写明了意图：「渲染基线测试可以脱离 Hilt/ModalBottomSheet 直接画它」。所以本批**零改动产品代码**，只加测试文件 `app/src/test/kotlin/app/supermarket/ui/WatchlistSheetMatrixTest.kt`。

## 2. 矩阵设计

| 维度 | 取值 | 为什么 |
| --- | --- | --- |
| 状态 | `empty` 空草稿 / `full` 满配额 30/30 / `results` 有搜索结果 / `search-error` 搜索失败 | 覆盖标题行配额的两种颜色、`emptyHint` 的三条分支里的两条、列表行最多的一屏 |
| 字号 | 1.0× / 2.0× / 3.0× | 4.0× 必进滚动档，收益低；3.0× 已能压出标题行的极限 |

共 4 × 3 = **12 格**。取景架：

```kotlin
Box(Modifier.fillMaxSize().background(scrim), contentAlignment = Alignment.BottomCenter) {
    WatchlistSheetCard(...)   // 真机就是贴底 + 左右各 10dp
}
```

`CompositionLocalProvider(LocalDensity provides Density(density, fontScale = s))` + `mutableStateOf` 改状态，一次 `setContent` 跑完 12 格（Compose 测试规则：一个测试只能 `setContent` 一次）。

## 3. 断言：量的是「内框」，不是外框

第一个坑：`WatchlistSheetCard` 的 modifier 链是

```kotlin
modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(bottom = 10.dp).imePadding().heightIn(max)
```

传进去的 `onGloballyPositioned` 在 padding **之前**，量到的是「含 10dp 外距的外框」——宽度 780px 吃满全屏、底部多 20px。所以测试里先把外框内缩成真正的玻璃卡：

```kotlin
val inner = Rect(cardRect.left + 20f, cardRect.top, cardRect.right - 20f, cardRect.bottom - 20f)
```

（xhdpi 下 10dp = 20px。）四类断言全打在 `inner` 上：

1. **外框吃满宽**：`cardRect.width >= root.width`。
2. **卡高被 82% 屏高夹住**：`inner.height <= 844dp × 0.82 + 1dp`（1688×0.82 ≈ 1384px）。
3. **墨色不出卡**：亮度 <110 的包围盒必须落在 `inner` 横纵范围内（±3px 抗锯齿容差）。
4. **「完成」钉在卡内右侧**：`onNodeWithText("完成").boundsInRoot` 的四边都不得越出 `inner`。

第 4 条是这层的核心不变量：`TitleRow` 里标题吃 `weight(1f)`，配额胶囊和「完成」都是自然宽，字号放大时**只有标题会缩，按钮不会跑**。

## 4. 实测（xhdpi，屏 390×844dp = 780×1688px）

外框统一 `(0,0,780,*)`，内框宽度恒 740px。下表的「卡高」是内框高度。

| 字号 | 状态 | 卡高 px | 墨色包围盒 | 判定 |
| --- | --- | --- | --- | --- |
| 1.0× | empty | 383 | (58,76,703,349) | 贴合内容 |
| 1.0× | full | 1384 | (58,76,703,1338) | 顶到 82% 夹子 |
| 1.0× | results | 1384 | (57,76,703,1383) | 顶到夹子（8 条结果 + 1 条订阅） |
| 1.0× | search-error | 686 | (57,76,703,652) | 贴合内容 |
| 2.0× | empty | 558 | (58,72,709,518) | |
| 2.0× | full | 1384 | (58,72,709,1383) | |
| 2.0× | results | 1384 | (58,72,709,1351) | |
| 2.0× | search-error | 913 | (58,72,709,873) | |
| 3.0× | empty | 838 | (60,78,707,793) | |
| 3.0× | full | 1384 | (61,78,707,1321) | |
| 3.0× | results | 1384 | (60,78,707,1331) | |
| 3.0× | search-error | 1384 | (59,78,707,1366) | **本批新发现**：3.0× 时「搜索结果 + 订阅」已顶满夹子 |

`full` 三档恒 1384px = 844×0.82×2，夹子生效；`empty` 随字号线性长（383 → 558 → 838），说明 `weight(1f, fill = false)` 的「只订三只不能撑满屏」语义是活的。

## 5. 三个发现

### 5.1 3.0× 时标题只剩「订…」

3.0× + 满配额那格，标题被压到两个字形槽：`订…`。原因是 `TitleRow` 里配额胶囊（11sp × 3 = 33sp 的 `30 / 30`）和「完成」（14sp × 3 = 42sp）都是自然宽，标题 `weight(1f)` 只能吃剩饭。

这不是 bug，是「优先级写在权重里」的必然结果——和列表卡 4.0× 价格被缩到 0.31× 是同一类取舍。**记账不动**：真要救，得在大字号下隐藏配额胶囊或将标题折行，属于产品口径，且与 Flutter 版不一致（Flutter 也是 `Expanded` 标题 + 固定按钮）。

### 5.2 3.0× 的 `search-error` 已经吃满 82% 夹子

1.0× 只要 686px 的状态，3.0× 要 1384px。也就是说**大字号下「搜索失败」这一屏已经没有余量给键盘**——`imePadding()` 一上，可视区更小。实际体感只能真机确认（见 §7）。

### 5.3 底部 10dp 是内距不是外距

`padding(bottom = 10.dp)` 在 `GlassSurface` 外面，所以真机上玻璃卡底边距屏幕底 10dp，与 `SheetChrome` 的直角弹层口径不同（详情弹层是 `ModalBottomSheet` 自己贴底 + 卡内 12dp 内距）。两处不一致是 W7/W8 分别落地的历史结果，**本批不动**，仅记录。

## 6. 复跑

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.gradle\jdks\eclipse_adoptium-21-amd64-windows.2'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :app:testDebugUnitTest --tests "app.supermarket.ui.WatchlistSheetMatrixTest" --console=plain
```

12 张全量图落在 `app/build/glass-baselines/matrix/watchlist-*.png`（每次重写，不入库）；精选 6 张已复制进 `docs/glass-baselines/w12/`：

| 文件 | 用途 |
| --- | --- |
| `watchlist-1.0x-empty.png` | 基线常态（贴合内容） |
| `watchlist-1.0x-results.png` | 搜索结果 + 订阅同屏 |
| `watchlist-1.0x-search-error.png` | 失败文案不冒充「没找到」 |
| `watchlist-2.0x-full.png` | 满配额黄色胶囊 |
| `watchlist-3.0x-empty.png` | 大字号贴合档 |
| `watchlist-3.0x-full.png` | 标题只剩「订…」的证据 |

## 7. 没做的

- **4.0× 未纳入**：与页头/列表卡口径一致地停在 3.0×（4.0× 全部进滚动档，信息量重复）。
- **键盘态未测**：Robolectric 没有真实 IME，`imePadding()` 恒 0；「3.0× + 搜索失败 + 键盘弹出」的实际可视高度只能真机看。
- **`submitting` / `hint` 两个状态未覆盖**：`submitting=true` 只让「完成」变灰（`enabled=false`），`hint` 是提交结果提示行，都属于瞬时态；本批只覆盖稳态四态。
- **`disabled` 行（已订阅或满配额时搜索结果变灰）未单独取格**：`full` 状态里所有结果行都是 disabled 的，视觉上已包含，但没有单独立断言颜色。
- **触控目标尺寸未断言**：`CurrentRow` 的删除 ×、`ResultRow` 的 + 都靠 `IconButton`/`clickable` 的自然尺寸，48dp 下限在本批没有像素级校验。
- **真机观感**：全部欠着（见项目总账）。
