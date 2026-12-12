//! 时间解析：上游给的都是**市场挂钟时间（北京时间）**，没有时区标记。
//!
//! 这里只做「北京时间的壁钟 → epoch 毫秒」一件事。时区库（tzdb）不进网关：
//! 上游本来就只给北京时间的钟面，做一次时区折算再折算回去只会引入错误。

use chrono::{NaiveDate, NaiveDateTime, TimeZone, Utc};

/// 北京时间的固定偏移。中国不实行夏令时，这个常量在可预见的未来都成立。
const BEIJING_OFFSET_SECS: i64 = 8 * 3600;

fn to_millis(naive: NaiveDateTime) -> Option<i64> {
    Some(Utc.from_utc_datetime(&naive).timestamp_millis() - BEIJING_OFFSET_SECS * 1000)
}

/// `2026-11-03` + `15:00:03`（A 股，直杠横杠）
pub fn ymd_hms(date: &str, time: &str) -> Option<i64> {
    let d = NaiveDate::parse_from_str(date.trim(), "%Y-%m-%d").ok()?;
    let t = chrono::NaiveTime::parse_from_str(time.trim(), "%H:%M:%S").ok()?;
    to_millis(NaiveDateTime::new(d, t))
}

/// `2026/11/03` + `13:58:18`（港股，斜杠）
pub fn slash_ymd_hms(date: &str, time: &str) -> Option<i64> {
    let d = NaiveDate::parse_from_str(date.trim(), "%Y/%m/%d").ok()?;
    let t = chrono::NaiveTime::parse_from_str(time.trim(), "%H:%M:%S").ok()?;
    to_millis(NaiveDateTime::new(d, t))
}

/// `20261103100451`（腾讯 A 股：yyyyMMddHHmmss，无分隔）
pub fn compact(stamp: &str) -> Option<i64> {
    let s = stamp.trim();
    if s.len() != 14 || !s.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let d = NaiveDate::parse_from_str(&s[0..8], "%Y%m%d").ok()?;
    let t = chrono::NaiveTime::parse_from_str(&s[8..14], "%H%M%S").ok()?;
    to_millis(NaiveDateTime::new(d, t))
}

/// `2026-11-05 18:16:10`（新浪美股：整串北京时间）
pub fn full_stamp(stamp: &str) -> Option<i64> {
    let s = stamp.trim();
    for fmt in ["%Y-%m-%d %H:%M:%S", "%Y-%m-%d %H:%M"] {
        if let Ok(n) = NaiveDateTime::parse_from_str(s, fmt) {
            return to_millis(n);
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn beijing_wall_clock_to_epoch() {
        // 2026-11-03 15:00:03 +08:00 == 2026-11-03T07:00:03Z
        let ms = ymd_hms("2026-11-03", "15:00:03").unwrap();
        assert_eq!(ms, 1_793_689_203_000);
        assert_eq!(ms / 1000 % 60, 3);
    }

    #[test]
    fn compact_and_slash_agree() {
        let a = compact("20261103100451").unwrap();
        let b = ymd_hms("2026-11-03", "10:04:51").unwrap();
        assert_eq!(a, b);

        let c = slash_ymd_hms("2026/11/03", "13:58:18").unwrap();
        let d = ymd_hms("2026-11-03", "13:58:18").unwrap();
        assert_eq!(c, d);
    }

    #[test]
    fn rejects_partial_and_bad() {
        assert!(compact("2026110310").is_none());
        assert!(compact("2026-11-03").is_none());
        assert!(ymd_hms("2026/11/03", "15:00:03").is_none());
        assert!(full_stamp("").is_none());
    }

    #[test]
    fn full_stamp_accepts_minute_precision() {
        assert_eq!(
            full_stamp("2026-11-05 18:16:10").unwrap(),
            ymd_hms("2026-11-05", "18:16:10").unwrap()
        );
        assert!(full_stamp("2026-11-05 18:16").is_some());
    }
}
