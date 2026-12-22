# supermarket-core（Rust 可行性验证）

`supermarket-native` 里两块**纯逻辑**的 Rust 实现，用来验证「核心下沉」值不值得做：

| 模块 | 对应 Kotlin | 内容 |
| --- | --- | --- |
| `format` | `ui/Format.kt` | 价格 / 带符号变化 / 大数压缩 / 秒表 |
| `session` | `common/MarketSession.kt` | 单市场时段 + 订阅市场并集 |

## 为什么不直接用 `format!("{:.2}")`

Kotlin 侧是 `BigDecimal(double).setScale(2, HALF_UP)`：拿 double 的**精确二进制值**
做十进制进位。Rust 的 `{:.2}` 是「四舍六入五成双」，在中点上会分叉：

| 值 | Kotlin (HALF_UP) | `{:.2}` | 本 crate |
| --- | --- | --- | --- |
| `0.125` | `0.13` | `0.12` | `0.13` |
| `2.675` | `2.67` | `2.67` | `2.67` |

所以 `format` 把 double 拆成 `±m·2^e`，用整数除法 + 余数判半做精确 HALF_UP，零依赖。

时段判定只吃**市场本地挂钟的分钟数**：tzdb 折算留在调用方（Android `java.time`），
节假日/半日市的表也在 Kotlin 侧（那是数据，不是逻辑），Rust 只接收
`is_weekend / holiday / half_day` 三个结论。

## 验证

```bash
cargo test        # 9 条对照用例（边界逐分钟、并集优先级、-0.00、中点进位）
cargo run --release --example bench
```

云主机实测（rustc 1.100.1，release + LTO）：

```
format_signed : 91.5 ns/op   （含 String 分配）
session_at    : 0.94 ns/op
```

## 还没做（别当成已完成）

- **没有接进 Android**：要走 `cargo-ndk` + JNI 或 UniFFI 生成绑定，还得处理 NDK 版本、
  `minSdk`、16KB 页对齐、每个 ABI 的产物。这一步没试过，不敢写成「已可上线」。
- **没有 JVM 侧基准**：91.5 ns 只能说明「Rust 这侧有多快」，没有同机 Kotlin 对照，
  不能拿来说「快 N 倍」。
- **节假日表没下沉**：`MarketHolidays` 仍是 Kotlin 的静态表，两边各存一份就会漂。

## 结论（给下一步用）

纯逻辑下沉技术上干净：零依赖、可单测、边界能逐分钟钉死。但收益取决于调用频次——
行情格式化每次刷新几十次、时段判定 30s 一次，**根本不在热路径上**，收益接近零；
真正值得下沉的是解析（`source/*` 的报文切分 + 数值校验）和轮询调度，那里才是
每次刷新 × N 只股票的热点。
