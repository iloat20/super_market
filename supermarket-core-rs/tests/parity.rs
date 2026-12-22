//! 与 Kotlin 实现的逐条对照用例。
//!
//! 每条断言都对应 Kotlin 侧的一个既有行为（`ui/Format.kt`、`common/MarketSession.kt`），
//! 不是「Rust 自己觉得对」。改这里之前先确认 Kotlin 那边也改了。

use supermarket_core::format::{format_compact, format_price, format_signed};
use supermarket_core::session::{session_at, union_session, Market, Session};

// ==================== 格式化 ====================

#[test]
fn price_matches_bigdecimal_half_up() {
    assert_eq!(format_price(1688.88), "1688.88");
    assert_eq!(format_price(6.02), "6.02");
    assert_eq!(format_price(712345.67), "712345.67");
    assert_eq!(format_price(0.0), "0.00");
    assert_eq!(format_price(-3.5), "-3.50");
}

/// 分叉点：`0.125` 精确等于二进制，HALF_UP 必须进位（`{:.2}` 会给出 0.12）。
#[test]
fn exact_tie_rounds_half_up_not_half_even() {
    assert_eq!(format_price(0.125), "0.13");
    assert_eq!(format_price(2.5), "2.50");
    // 2.675 的二进制值略小于中点 → 不进位（BigDecimal 同样给 2.67）
    assert_eq!(format_price(2.675), "2.67");
}

#[test]
fn signed_changes_and_negative_zero() {
    assert_eq!(format_signed(12.34, ""), "+12.34");
    assert_eq!(format_signed(-1234.56, ""), "-1234.56");
    assert_eq!(format_signed(0.74, "%"), "+0.74%");
    assert_eq!(format_signed(-0.001, ""), "0.00");
    assert_eq!(format_signed(0.0, "%"), "0.00%");
}

#[test]
fn compact_uses_wan_and_yi() {
    assert_eq!(format_compact(16_742_235.0), "1674.22万");
    assert_eq!(format_compact(3_774_688_301.0), "37.75亿");
    assert_eq!(format_compact(42.0), "42");
    assert_eq!(format_compact(-42.0), "-42");
    assert_eq!(format_compact(42.5), "42.50");
}

// ==================== 市场时段 ====================

fn cn(minutes: u32) -> Session {
    session_at(Market::Sh, false, false, false, minutes)
}

#[test]
fn a_share_boundaries() {
    assert_eq!(cn(9 * 60 + 14), Session::PreOpen);
    assert_eq!(cn(9 * 60 + 15), Session::CallAuction);
    assert_eq!(cn(9 * 60 + 29), Session::CallAuction);
    assert_eq!(cn(9 * 60 + 30), Session::Trading);
    assert_eq!(cn(11 * 60 + 29), Session::Trading);
    assert_eq!(cn(11 * 60 + 30), Session::LunchBreak);
    assert_eq!(cn(12 * 60 + 59), Session::LunchBreak);
    assert_eq!(cn(13 * 60), Session::Trading);
    assert_eq!(cn(14 * 60 + 59), Session::Trading);
    assert_eq!(cn(15 * 60), Session::Closed);
    assert_eq!(cn(23 * 60), Session::Closed);
}

#[test]
fn hk_has_lunch_and_closing_auction() {
    let hk = |m: u32| session_at(Market::Hk, false, false, false, m);
    assert_eq!(hk(9 * 60 + 29), Session::PreOpen);
    assert_eq!(hk(9 * 60 + 30), Session::Trading);
    assert_eq!(hk(12 * 60), Session::LunchBreak);
    assert_eq!(hk(13 * 60), Session::Trading);
    assert_eq!(hk(16 * 60 + 9), Session::Trading);
    assert_eq!(hk(16 * 60 + 10), Session::Closed);

    // 半日市：只有早市，没有午休
    let half = |m: u32| session_at(Market::Hk, false, false, true, m);
    assert_eq!(half(12 * 60 + 9), Session::Trading);
    assert_eq!(half(12 * 60 + 10), Session::Closed);
}

#[test]
fn us_is_single_session_and_half_day() {
    let us = |m: u32| session_at(Market::Us, false, false, false, m);
    assert_eq!(us(9 * 60 + 29), Session::PreOpen);
    assert_eq!(us(9 * 60 + 30), Session::Trading);
    assert_eq!(us(12 * 60), Session::Trading);
    assert_eq!(us(16 * 60), Session::Closed);

    let half = |m: u32| session_at(Market::Us, false, false, true, m);
    assert_eq!(half(12 * 60 + 59), Session::Trading);
    assert_eq!(half(13 * 60), Session::Closed);
}

/// 周末优先于节假日：周末本来就不开市，不去查表。
#[test]
fn weekend_beats_holiday() {
    assert_eq!(
        session_at(Market::Sh, true, true, false, 10 * 60),
        Session::Weekend
    );
    assert_eq!(
        session_at(Market::Sh, false, true, false, 10 * 60),
        Session::Holiday
    );
}

#[test]
fn union_follows_priority() {
    // A 股 15:30 已收盘，港股还在交易 → 整页「交易中」
    let a = cn(15 * 60 + 30);
    let hk = session_at(Market::Hk, false, false, false, 15 * 60 + 30);
    assert_eq!(a, Session::Closed);
    assert_eq!(hk, Session::Trading);
    assert_eq!(union_session(&[a, hk]), Session::Trading);

    assert_eq!(
        union_session(&[Session::CallAuction, Session::Closed]),
        Session::CallAuction
    );
    assert_eq!(
        union_session(&[Session::Weekend, Session::Weekend]),
        Session::Weekend
    );
    assert_eq!(
        union_session(&[Session::Weekend, Session::Holiday]),
        Session::Holiday
    );
    assert_eq!(
        union_session(&[Session::Closed, Session::LunchBreak]),
        Session::LunchBreak
    );
    assert_eq!(
        union_session(&[Session::Closed, Session::PreOpen]),
        Session::PreOpen
    );
    assert_eq!(union_session(&[Session::Closed]), Session::Closed);
}
