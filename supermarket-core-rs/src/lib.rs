//! supermarket-native 的**原生核心**。
//!
//! 五个模块，两种性质：
//! - **已接入**：[sina]（新浪批量报价）、[tencent]（腾讯批量报价）、
//!   [json_map]（存档编码 + 原子落盘）—— 通过 [jni_bridge] 暴露成 `libsupermarket_core.so`；
//! - **已实现未接入**：[format] / [session] / [indicators] —— 纯函数，口径先钉死，
//!   等真实调用点再挂（见 `docs/RUST-CORE-PROBE.md`）。
//!
//! 设计约束：**不碰 UI、不碰网络、不持有状态**。原生层只做「字节进、字节出」，
//! 时区折算、节假日表、去重排序全部留在 Kotlin —— 那里可调试、可被 JVM 单测覆盖。

pub mod format;
pub mod indicators;
pub mod json_map;
pub mod session;
pub mod sina;
pub mod tencent;

#[cfg(feature = "android-jni")]
pub mod jni_bridge;

pub use format::{format_clock, format_compact, format_price, format_signed};
pub use indicators::{ema, macd, sma};
pub use session::{session_at, union_session, Market, Session};
pub use sina::{QuoteRec, RECORD_BYTES};
