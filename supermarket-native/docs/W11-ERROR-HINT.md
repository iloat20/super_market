# W11 告警条：把「价格为什么不动」说出来

> 2026-12-11。补上 Flutter `quote_list_page.dart::_buildHints` + `_ErrorHint` 的对应物。
> 本轮结束：`267` 单测全绿、`assembleDebug` 通过、新增 1 张基线（`w11-01-error-hint`）。

---

## 1. 这是真缺口，不是装饰

`PollingEngine` 一直在维护 `FeedStatus`，`FeedStatus.lastError` 也早就写好了三种文案：

| 来源 | 典型文案 |
| --- | --- |
| 一圈源都不通 | `行情源暂时都不通：连接超时（已放慢到 30s 重试）` |
| 数据源配置错误 | `数据源配置错误：…` |
| 覆盖缺口 | `3 只标的没有更新：…` |

但 **UI 从来没消费过它**。后果是：源挂掉后价格静止、秒表在走、太极也不转——界面上没有任何东西解释「为什么不动」。盯盘 App 里这是最伤的一种静默失败。

所以补两条：

1. 列表页订阅 `viewModel.status`，`lastError != null` 时在列表顶部插入告警条；
2. 告警条右侧给「重试」，直接调 `PollingEngine.reconnectNow()`（跳过当前退避等待立即拉一轮）。

---

## 2. 位置：滚动内容的第一项，不是页头下的固定条

Flutter 阶段已经踩过这个坑：提示条最初是页头下方一条固定高度，结果它把列表 viewport 又推下去了，滚动时还像页头的一部分。现在它是 `LazyColumn` 的 `item(key = "error-hint")`——跟卡片一起滚，出错时占一格、恢复后消失，`contentPadding` 的 12dp 间距自然把卡片和它分开。

---

## 3. 规格

| 元素 | 值 |
| --- | --- |
| 圆角 | 20dp |
| 底膜 | 对角渐变 `#E6FFE1E1 → #B3FFC9C9`（左上 → 右下，Flutter `tint` 原值） |
| 边缘光学 | `intensity = 0.8`（小面积面板） |
| 内边距 | 左 13 / 上 9 / 右 9 / 下 9 |
| 叹号标记 | 14dp 圆环 + 1dp 描边 + 9sp「!」 |
| 正文 | 11.5sp / 行高 16.7sp / `#9B1C1C`，可换行、**不省略** |
| 「重试」 | 11.5sp w700 / 同色 / `contentPadding 8×10`（触控高 ≥ 40dp） |
| 阴影 | 无（贴在列表里，不是浮层） |

与已经删掉的「连接状态胶囊」的区别：胶囊是**常驻状态灯**（已连接也一直亮着），告警条只在**真的出错**时出现。用户不需要知道「连接正常」，只想知道「现在为什么不动」。

同一错误连续多轮不会闪：`stateIn`/`StateFlow` 对相等值去重，文案不变就不重组。

---

## 4. 对比度

`ContrastTest.errorHintTextMeetsAa`：`#9B1C1C` 压在渐变红膜上，**两端都量**——浅端（`#E6FFE1E1` 叠底）**6.67:1**、深端（`#B3FFC9C9` 叠底）**6.00:1**，都过 AA 4.5。这是「价格为什么不动」的唯一解释，21 字长句也必须读得清。

---

## 5. 验证

- **267 tests / 0 failures / 25 suites**（新增 `ErrorHintTest` 2 条、渲染 1 条、对比度 1 条）。
- `ErrorHintTest`：长文案（源全挂 + 30s 退避）与覆盖缺口文案都能完整显示；「重试」可点且回调只触发一次。
- 基线 `w11-01-error-hint.png`（390×844@xhdpi）→ 已复制到 `docs/glass-baselines/`。

### 基线断言换了判据

红膜上跑不出「亮芯」：白边 0.9α 叠在 `#FFE1E1` 上，g/b 只到 ~247，够不到 250 的阈值（第一次跑就是 `bright=0` 挂掉）。改成量**边缘比条内亮**——`maxLuminance(全图) = 249.5` vs `条内 = 227.5`，差 22，玻璃边确实画出来了。这条判据对彩色玻璃通用，比「白 ≥250」更结实。

---

## 6. 渐变 tint 补齐（`GlassSurface` 支持 `Brush`）

上一版这里记着「`GlassSurface` 只吃单色，红色渐变先拿浅端近似」。这轮把缺口补上了：

- `GlassSurface` 新增一个 `fill: Brush` 重载（`SolidColor` 版委托过去），原 `fill: Color` 签名保留——绝大多数调用点是单色 76%/93% 底膜，把 `fill` 全改成 `Brush` 只会让 `GlassPalette.background.copy(alpha = …)` 这些写法全部套一层 `SolidColor(...)`，噪音大于收益。渐变是少数派。
- `ErrorHint.HINT_TINT` 改成 `Brush.linearGradient(listOf(Color(0xE6FFE1E1), Color(0xB3FFC9C9)))`，默认 `start = Offset.Zero → end = Offset.Infinite`（= 绘制区右下），与 Flutter `Alignment.topLeft → bottomRight` 同向。

### 渐变怎么断言（踩了一次）

第一版断言写成「文字上方的填充带比文字下方的填充带亮」，实测 `226.78 vs 226.43` 直接挂。原因不是没渐变，而是**几何**：条宽 716px、条高 133px，对角渐变的纵向分量只占 `133²/(716²+133²) ≈ 3%`，13 级总落差里纵向只剩 ~1.5 级，落在噪声里。

改成同一行（`y = 40`，纯填充区）取左右两段：`leftBand = 233.3` vs `rightBand = 219.5`，差 13.9 级——这才是这条渐变的有效判据。

---

## 7. 未做 / 已知限制

- **真机走查仍未做**（无 adb 设备）：红条在真机上会不会太扎眼、`intensity 0.8` 的边缘够不够，只能等 OPPO PLJ110。
- **告警不会自动消失的边界**：`Connected(coverageGap)` 在缺口补齐后会变 null，条子随之消失；但如果引擎长时间停在 `Error`，条子会一直在——这是有意的（没恢复就不该装作没事）。
