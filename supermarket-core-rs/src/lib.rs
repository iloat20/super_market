//! supermarket-native 的**原生核心**。
//!
//! 三层东西，共用一套纯逻辑：
//! 1. [sina]：新浪行情批量解析 —— 通过 [jni_bridge] 暴露成 `libsupermarket_core.so`，
//!    一条响应一次调用、一次写入定长二进制记录（W32 起真正接进 App）；
//! 2. [format]：行情数字格式化（价格 / 带符号变化 / 大数压缩 / 秒表）；
//! 3. [session]：市场时段判定 + 订阅市场并集。
//!
//! [format] / [session] 仍是「纯函数、被 UI 和协议层同时依赖、错一分就是错一个价」的
//! 可行性验证，见 `docs/RUST-CORE-PROBE.md`；[sina] 是已上线的生产路径。
//!
//! 设计约束：**不碰 UI、不碰网络、不持有状态**。原生层只做「字节进、字节出」，
//! 时区折算、节假日表、去重排序全部留在 Kotlin —— 那里可调试、可被 JVM 单测覆盖。

pub mod format;
pub mod session;
pub mod sina;

#[cfg(feature = "android-jni")]
pub mod jni_bridge;

pub use format::{format_clock, format_compact, format_price, format_signed};
pub use session::{session_at, union_session, Market, Session};
pub use sina::{parse_batch, QuoteRec, RECORD_BYTES};
