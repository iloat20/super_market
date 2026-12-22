//! 市场时段判定 —— 与 Kotlin `common/MarketSession.kt` 同口径。
//!
//! 输入是**市场本地挂钟**（沪深/港股用北京时间，美股用美东时间）：
//! tzdb 折算留在调用方（Android 侧 `java.time`，iOS 侧 `Foundation`），
//! 这里只做「分钟数 → 时段」的纯函数。这样 Rust 侧不需要打包时区库，
//! 逻辑也能被逐条单测钉死。
//!
//! 节假日/半日市的表在 Kotlin 侧是 `MarketHolidays`（数据问题，不是逻辑问题），
//! 这里用 `holiday` / `half_day` 两个入参接收结论，不在 Rust 里复制那张表。

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Market {
    Sh,
    Sz,
    Hk,
    Us,
}

/// 时段：`label()` 与 Kotlin 的展示文案逐字一致。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Session {
    PreOpen,
    CallAuction,
    Trading,
    LunchBreak,
    Closed,
    Weekend,
    Holiday,
}

impl Session {
    pub fn label(self) -> &'static str {
        match self {
            Session::PreOpen => "未开盘",
            Session::CallAuction => "集合竞价",
            Session::Trading => "交易中",
            Session::LunchBreak => "午间休市",
            Session::Closed => "已收盘",
            Session::Weekend => "休市",
            Session::Holiday => "休市",
        }
    }

    /// 价格会跳动的时段（集合竞价也算：09:25 出开盘价）。
    pub fn is_live(self) -> bool {
        matches!(self, Session::Trading | Session::CallAuction)
    }

    pub fn is_rest_day(self) -> bool {
        matches!(self, Session::Weekend | Session::Holiday)
    }
}

// 沪深（北京时间）
const A_CALL_AUCTION_START: u32 = 9 * 60 + 15;
const A_CONTINUOUS_START: u32 = 9 * 60 + 30;
const A_MORNING_END: u32 = 11 * 60 + 30;
const A_AFTERNOON_START: u32 = 13 * 60;
const A_CLOSE: u32 = 15 * 60;

// 港股
const HK_MORNING_OPEN: u32 = 9 * 60 + 30;
const HK_LUNCH_START: u32 = 12 * 60;
const HK_AFTERNOON_START: u32 = 13 * 60;
const HK_CLOSE: u32 = 16 * 60 + 10;
const HK_HALF_DAY_CLOSE: u32 = 12 * 60 + 10;

// 美股（美东挂钟，无午休）
const US_OPEN: u32 = 9 * 60 + 30;
const US_CLOSE: u32 = 16 * 60;
const US_HALF_DAY_CLOSE: u32 = 13 * 60;

/// 单市场时段。`is_weekend` / `holiday` / `half_day` 由调用方按本地日历给出。
pub fn session_at(
    market: Market,
    is_weekend: bool,
    holiday: bool,
    half_day: bool,
    minutes: u32,
) -> Session {
    // 周末优先于节假日（Kotlin 注释：周末本来就不开市，也不需要查表）
    if is_weekend {
        return Session::Weekend;
    }
    if holiday {
        return Session::Holiday;
    }
    match market {
        Market::Us => {
            let close = if half_day { US_HALF_DAY_CLOSE } else { US_CLOSE };
            if minutes < US_OPEN {
                Session::PreOpen
            } else if minutes < close {
                Session::Trading
            } else {
                Session::Closed
            }
        }
        Market::Hk => {
            if half_day {
                if minutes < HK_MORNING_OPEN {
                    Session::PreOpen
                } else if minutes < HK_HALF_DAY_CLOSE {
                    Session::Trading
                } else {
                    Session::Closed
                }
            } else if minutes < HK_MORNING_OPEN {
                Session::PreOpen
            } else if minutes < HK_LUNCH_START {
                Session::Trading
            } else if minutes < HK_AFTERNOON_START {
                Session::LunchBreak
            } else if minutes < HK_CLOSE {
                Session::Trading
            } else {
                Session::Closed
            }
        }
        Market::Sh | Market::Sz => {
            if minutes < A_CALL_AUCTION_START {
                Session::PreOpen
            } else if minutes < A_CONTINUOUS_START {
                Session::CallAuction
            } else if minutes < A_MORNING_END {
                Session::Trading
            } else if minutes < A_AFTERNOON_START {
                Session::LunchBreak
            } else if minutes < A_CLOSE {
                Session::Trading
            } else {
                Session::Closed
            }
        }
    }
}

/// 订阅市场并集：只要有一个市场在交易，整页就算「交易中」。
///
/// 优先级与 Kotlin `ofMarkets` 一致：交易中 > 集合竞价 > 全部休市 >
/// 午间休市 > 未开盘 > 已收盘。空集合退回 A 股口径。
pub fn union_session(sessions: &[Session]) -> Session {
    if sessions.is_empty() {
        return Session::Closed;
    }
    if sessions.contains(&Session::Trading) {
        return Session::Trading;
    }
    if sessions.contains(&Session::CallAuction) {
        return Session::CallAuction;
    }
    if sessions.iter().all(|s| s.is_rest_day()) {
        return if sessions.contains(&Session::Holiday) {
            Session::Holiday
        } else {
            Session::Weekend
        };
    }
    if sessions.contains(&Session::LunchBreak) {
        return Session::LunchBreak;
    }
    if sessions.contains(&Session::PreOpen) {
        return Session::PreOpen;
    }
    Session::Closed
}
