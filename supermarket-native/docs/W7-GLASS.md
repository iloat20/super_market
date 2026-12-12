# W7 玻璃攻坚 · 全部玻璃面落地

> 目标：把 W0 探针验证过的 `GlassRim`（八道边缘光学）从探针页搬进**列表 / 详情
> 的每一块玻璃**，并守住「玻璃是背景层、内容是另一层」的结构铁律。
> 制定日 2026-12-11 · 状态：**代码完成、JVM 基线自检通过；真机并排走查待做**。

---

## 1. 落地范围（W7 的「全部玻璃面」）

| # | 玻璃面 | 代码位置 | 圆角 | 底膜 | 光学强度 |
| --- | --- | --- | --- | --- | --- |
| 1 | 列表行情卡 | `ui/QuoteTile.kt` → `GlassSurface` | **28**（`GlassRadius.Card`） | 页面色 76% | 1.0 |
| 2 | 详情弹层卡 | `ui/QuoteDetailSheet.kt`（`ModalBottomSheet` 内） | **30**（`GlassRadius.Sheet`） | 页面色 93%（v15） | 1.0 |
| 3 | 详情顶部磨砂带 | `ui/QuoteDetailSheet.kt` · `DetailHeaderScrim` | 无（跟随卡片裁剪） | 页面色 0.88→0.52→0 渐变 + 0.8dp 发丝线 | — |
| 4 | 探针页三块（卡/面板/胶囊） | `ui/GlassProbe.kt` | 28 / 24 / 16 | 76% | 1.0 / 1.0 / 0.8 |
| 5 | 订阅管理弹层 | `ui/WatchlistSheet.kt` → `GlassSurface` | **28**（`GlassRadius.Watchlist`） | 页面色 93% | 1.0 |

订阅管理（含搜索）弹层已在 W8 落地，直接复用 `GlassSurface`，没有另写一套；
行为与规则见 `docs/W8-WATCHLIST.md`。

---

## 2. 结构与实现

新增 `glass/GlassSurface.kt`，作为**所有玻璃面的唯一入口**：

```
Box(clip → 底膜) {
    ① Box(matchParentSize).glassRim(radius, intensity)   ← 边缘光学，独立绘制节点
    ② content()                                          ← 内容，另一个节点
}
```

- **玻璃在内容外面**：跳价 / 滚动只重绘内容节点，10 道描边不跟着重跑
  （对应 Flutter `paint_isolation_test` 的不变量）。
- `Modifier.glassRim` 用 `drawWithCache`：Brush 与几何在缓存块里算一次；
  尺寸/圆角/强度不变时只重放绘制命令（本项目**不用模糊**，重放就是 10 条描边）。
- 描边会溢出形状 1~2px，裁剪由 `GlassSurface` 外层的 `clip` 兜住。
- 详情弹层的 `ModalBottomSheet` 改为**透明容器 + 无 Material 把手 + 直角**，
  真正的玻璃是里面那张 30 圆角、带 12dp 悬浮阴影的卡 —— 否则容器只圆上面两个角，
  `GlassRim` 的整圈光学会被切掉。拖拽条改画在卡内（与 Flutter `_Handle` 一致），
  手势/下滑关闭仍由 `SheetState` 负责。

### 从 Flutter 平移时逐条对齐的东西

| Flutter | Compose |
| --- | --- |
| `GlassRim(radius, intensity)` 的 8 道描边与参数 | `DrawScope.drawGlassRim` 原值（未改任何 alpha / inset / 宽度） |
| 光轴左上 `kGlassLightAngle = 3π/4` | `LightFrom(-0.707,-0.707)` / `LightTo(0.707,0.707)` |
| 卡片 `padding: 18,15,16,15`、胶囊/角标样式 | `QuoteTile` 原布局不动，只把底膜换成 `GlassSurface` |
| 详情 `ClipRRect(30)` + `ColoredBox(93%)` + 玻璃层 + 内容层 | `GlassSurface(Sheet, 93%, shadow 12dp)` + 内容层 |
| `_DetailHeaderScrim`（滚动 28dp 浮出） | `DetailHeaderScrim`，同 0.88/0.52/0 与发丝线 |

---

## 3. 红线（继承，W7 没有改任何一条）

- **不用模糊**、不用 `BackdropFilter` / `RenderEffect`：实色底上折射不可见，
  模糊只会把面板做成磨砂（v20 已整组撤销）。
- **卡身透明**：底膜必须是 `GlassPalette.background` 的同色膜；换成白色会把卡身
  洗亮，边缘光学立刻「贴纸化」。
- **光轴不回到正上方**：正上方会让宽扁卡片上下各出一条白带。
- 边缘光学的参数（暗发丝边 0.22 / 亮芯 0.9 / 色散 0.07·0.12 / 内侧反光 0.18）
  **一个字都没动**——W7 只负责「搬到正确的结构里」。

---

## 4. 验证

### 4.1 编译 / 单测

```
:app:assembleDebug            BUILD SUCCESSFUL（1m40s）
:app:testDebugUnitTest        BUILD SUCCESSFUL（0 failed）
```

### 4.2 JVM 基线（不需要真机）

`app/src/test/.../ui/GlassSurfaceRenderTest.kt` 用 Robolectric **Native Graphics**
把玻璃面画到 Bitmap 存 PNG（390×844 @xhdpi，与 Flutter 基线同尺寸），并做一条
像素自检：**亮芯像素数必须 > 300**（白 0.9α ≈ 253，背景 240），否则判定
「GlassRim 没生效或被裁剪整圈切掉」。

| 基线 | 覆盖 | 亮芯像素 |
| --- | --- | --- |
| `docs/glass-baselines/w7-01-list.png` | 列表三张卡（涨 / 跌 / 停牌） | 3215 |
| `docs/glass-baselines/w7-02-detail.png` | 详情弹层卡（30 圆角 + 93% 膜 + 阴影） | 982 |
| `docs/glass-baselines/w7-03-probe.png` | 探针页（28/24/16 三档 + 无 rim 对照） | 1771 |
| `docs/glass-baselines/w7-04-watchlist.png` | 订阅管理弹层卡（28 圆角 + 搜索栏 + 行小条） | 1370 |

产物落在 `app/build/glass-baselines/`，需要时跑：

```bash
export JAVA_HOME=/c/Users/Administrator/.gradle/jdks/eclipse_adoptium-21-amd64-windows.2
/c/Users/Administrator/Downloads/super_market/supermarket-native/gradlew \
  -p /c/Users/Administrator/Downloads/super_market/supermarket-native \
  :app:testDebugUnitTest --tests "app.supermarket.ui.GlassSurfaceRenderTest"
```

> ⚠️ Robolectric 只能证明「画出来了、方向对、没被裁掉」。**最终 parity（与 Flutter
> 版并排肉眼不可辨）仍以真机截图为准**（OPPO PLJ110 / 390×844）。

### 4.3 真机走查（未完成）

当前机器 `adb devices` 无设备，以下三项留到接真机时做：

1. 列表滚动时玻璃不闪、不重影；快速跳价没有「边缘被文字层冲掉」。
2. 详情弹层滑入：拖拽条位置、卡片四角光学完整、下滑关闭仍跟手。
3. 详情内滚动到顶：磨砂带 28dp 内浮出，底边发丝线不闪。

---

## 5. 已知取舍

- **列表卡不加阴影**：卡身与页面同色，Flutter 卡的投影在实色底上几乎不可见，
  加了反而多一层灰边；只给详情弹层 12dp 悬浮阴影。
- **详情弹层的 `ModalBottomSheet` 保留**：只把容器变透明，手势/无障碍/焦点
  行为不自己造；代价是卡片宽度受 `sheetMaxWidth`（640dp）约束，平板上和
  Flutter 的 520 不完全一致，属可接受偏差。
- **磨砂带没有进 `GlassSurface`**：它不是「一块有边的玻璃」，只有渐变 + 发丝线，
  套 rim 会变成一条突兀的框。
