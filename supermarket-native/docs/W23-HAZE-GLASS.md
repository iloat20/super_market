# W23：卡片材质切到 haze-glass

## 1. 为什么换引擎

W15~W22 用的 Kyant Backdrop 与这次接入的 haze 是**同一种架构**：把背景拍成一层可采样
的层，玻璃面在窗口坐标里采样它。差别在采样之后做什么。

- Kyant 的 `lens` 是「按 `refractionAmount` 把边缘像素往内吸」。我们的卡只有 110dp 高、
  圆角 28dp，任何可感知的位移都会把矩形轮廓掰成鼓包（W15 的 28dp 鼓包、W16 的 10dp
  幽灵框都实测过）。所以 W19 只能撤掉折射，退回纯 Canvas 斜面 —— 玻璃语言只剩一条描边。
- haze-glass 的 `GlassStyle.clear` 是「1.25dp 浅模糊 + 28dp 折射带 + 76% 边缘二次折射
  细节」，位移发生在带内，不重写轮廓。

来源项目（milan-music）已经用这套参数在真机上收敛过：**面板内部与背景等价，可见性全部
来自边界的光学**。这个口径与本项目 W17/W18 的结论一致（「透明必须透出背景」），换引擎
不需要重开设计辩论。

## 2. 机制

```
HazeState（页面根，rememberGlassHaze）
  └─ AuroraBackground  .glassHazeSource(haze)     ← 采样源
  └─ QuoteTile/GlassSurface .hazeGlass(Backdrop(haze), style)  ← 采样 + 折射
```

`liquidGlassStyle()` 的归零清单（缺一条就退回「奶白块 + 塑料描边」）：

| 调用 | 为什么关 |
|---|---|
| `whitePoint(0f)` / `contrast(0f)` | 库里这两段在亮底上共抬约 15 级，并把暗边抹平 |
| `specularIntensity(0f)` / `ambientResponse(0f)` | 镜面高光 + 菲涅尔提亮 = 两圈亮边 |
| `edgeShadow(Color.Transparent)` | 按形状描的一圈固定暗色，读成「脏边」，不是光学 |
| `rimHighlight(0f, 0.dp, 0f)` / `edgeOutline(Color.Transparent, 0.dp)` | 2.2.0 新增的两条边缘通道，clear 预设默认开，前几条归零管不到 |
| `chromaticAberrationStrength(0.12f)` | 库预设 0.04 几乎分不出色，文档区间 0.1~0.25；110dp 卡取下沿 |
| `pressed` / `hovered` | 瞬态流光，声明即装指针观察，不消费触摸 |

形状用 `ContinuousRoundedCornerShape(radius, smoothing = 0.6f)`：它是 CornerBasedShape，
haze 的 `shape()` 认；也是 clip/shadow 用的同一份几何（haze 要求材质边界与裁剪逐像素一致）。

薄膜（`GlassFills.card(thin = true)`）画在**采样层之上**：`hazeGlass(...)` 之后再
`drawWithContent { drawRect(fill); drawContent() }`。画在下面等于给玻璃糊一层奶白（W17 第 3 条）。

## 3. 改动清单

- `gradle/libs.versions.toml` / `app/build.gradle.kts`：加 `haze` + `haze-glass` 2.2.0；
  Kyant 不再挂在页面上，但依赖保留给降级/基线路径。
- `glass/HazeGlass.kt`（新）：`LocalGlassHaze` / `rememberGlassHaze` / `glassHazeSource` /
  `liquidGlassStyle` / `HazeGlassPanel` / `GlassSweep`。
- `glass/GlassSurface.kt`：按 `LocalGlassHaze` 分流。有源 → haze；没有（Robolectric 基线、
  API < 31、`haze = false`）→ W14~W22 的自绘斜面（原代码整体保留为 `RimGlassSurface`）。
- `MainActivity`：极光底回归并注册为采样源；`Scaffold(containerColor = Color.Transparent)`。
- `QuoteTile`：有真折射时用薄膜（原有逻辑扩展到 haze）。

## 4. 约束（真机上的硬边界）

1. 玻璃与 `hazeSource` 必须是**兄弟节点**，玻璃不能嵌在源里面；
2. 玻璃祖先不能带 `geometryLayer { scaleX/scaleY }`（采样按窗口坐标，会浮出错位内容）；
3. 背景必须有几十像素尺度的起伏。W21 的豆腐白平底上，任何折射都采回同一个颜色 ——
   所以极光底必须回来，这不是审美回退；
4. `ModalBottomSheet` 跑在 `ModalBottomSheetDialogWrapper` 的**独立窗口**里，采不到主
   窗口的 source：详情弹层与订阅弹层显式 `haze = false`，材质留在自绘斜面。
   ErrorHint 的红 tint 已经 90%/70% 不透明，折射在它下面等于零，同样走旧路径。

## 5. 验证

- `:app:compileDebugKotlin` 绿（haze 2.2.0 的 API 名字对照过 AAR 的 `javap`，不是猜的）。
- `:app:testDebugUnitTest` **298/298** 通过：基线仍在旧分支上跑，所以既没有「基线展示
  真机不存在的渲染」，也没有为了换材质去改基线。
- 产物：`dist/supermarket-2.0.0-w23-haze-debug.apk`，15.55 MB，SHA-256 `339261189B8706020E53F0E8F4DC291605045CD3E2794CE20277349A2E1ABB81`。

## 6. 待真机确认

- 28dp 折射带在 110dp 卡上的观感：过强会把卡读成「凸起」，过弱等于没有。调 `optics { copy(...) }`
  或降 `GlassChromaticAberration`，不要外挂 `blurRadius`（内置样式自带按尺寸校准的模糊）。
- 列表里同时可见 6~8 块玻璃，采样开销要实测帧率；必要时把 `LocalHazePerformanceMode`
  设成 `Default`（本工程未显式设置，用库默认）。
- API 31~32 没有 RuntimeShader，haze 会走它自己的 fallback delegate；若观感与 33+ 差距大，
  把 `supportsGlassHaze` 的门槛抬到 33。

