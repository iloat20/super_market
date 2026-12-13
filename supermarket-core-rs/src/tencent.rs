//! 腾讯行情批量解析 —— 与 Kotlin `source/TencentSource.kt` **逐字节同语义**。
//!
//! 与新浪的四处差异（切换时最容易错的四个点，全部在这里收口）：
//!
//! | 项 | 新浪 | 腾讯 |
//! | --- | --- | --- |
//! | 分隔符 | `,` | `~` |
//! | 成交量 | 股 | **手（A 股 ×100）** |
//! | 成交额 | 元 | **万元（A 股 ×1e4）** |
//! | 今开/昨收顺序 | `[1]`开 `[2]`收 | `[5]`开 `[4]`收（对调） |
//!
//! 港股在这套里是**两处例外**：量/额都不换算（股、HKD 元），时间格式也换成
//! `2026/11/03 13:43:12`。所以区域必须由符号前缀判定，不能由调用方「顺便告诉」——
//! 前缀就是协议（`hk` / `us` / `sh|sz`），判错等于单位整体错 100 倍。
//!
//! 记录布局与新浪共用（88 字节），Kotlin 侧复用同一个解码器。

use crate::sina::{QuoteRec, RECORD_BYTES, STATUS_UNKNOWN};

const IDX_PRICE: usize = 3;
const IDX_PREV_CLOSE: usize = 4;
const IDX_OPEN: usize = 5;
const IDX_VOLUME: usize = 6;
const IDX_TIME: usize = 30;
const IDX_HIGH: usize = 33;
const IDX_LOW: usize = 34;
const IDX_TURNOVER: usize = 37;
const MIN_FIELDS: usize = 38;

/// 与 `TencentSource` 同一入口：`bytes` 是整段响应，`symbols` 是本次发出去的 wire 写法。
pub fn parse_batch(body: &[u8], symbols: &[&str]) -> Vec<QuoteRec> {
    let mut out = Vec::with_capacity(symbols.len());
    for line in body.split(|b| *b == b'\n') {
        if let Some(rec) = parse_line(line, symbols) {
            out.push(rec);
        }
    }
    out
}

fn parse_line(line: &[u8], symbols: &[&str]) -> Option<QuoteRec> {
    let eq = find(line, b"=\"")?;
    let key_at = find(line, b"v_")?;
    if key_at + 2 >= eq {
        return None;
    }
    let end = rfind(line, b"\";")?;
    if end <= eq + 2 {
        return None;
    }
    let body_bytes = &line[eq + 2..end];
    if body_bytes.is_empty() {
        return None;
    }
    let symbol = std::str::from_utf8(&line[key_at + 2..eq]).ok()?;
    let idx = symbols.iter().position(|s| *s == symbol)? as i32;

    let body = std::str::from_utf8(body_bytes).ok()?;
    // 字段计数含 `29` 那个天然空位（报文里是 `~~`），跳过空字段会整体错位
    if count_fields(body) < MIN_FIELDS {
        return None;
    }
    to_rec(body, idx, region_of(symbol))
}

#[derive(Clone, Copy, PartialEq)]
enum Region {
    A,
    Hk,
    Us,
}

fn region_of(symbol: &str) -> Region {
    if symbol.starts_with("hk") {
        Region::Hk
    } else if symbol.starts_with("us") {
        Region::Us
    } else {
        Region::A
    }
}

fn to_rec(body: &str, idx: i32, region: Region) -> Option<QuoteRec> {
    let price = num(field(body, IDX_PRICE)?)?;
    if price <= 0.0 {
        return None;
    }
    let prev_close = num_opt(field(body, IDX_PREV_CLOSE));
    let time_raw = field(body, IDX_TIME)?;
    let ts = match region {
        Region::Hk => civil_hk(time_raw)?,
        // 美股在这个端点拿不到数据；万一来了也按 A 股紧凑格式读（与 Kotlin 分支一致）
        Region::A | Region::Us => civil_a(time_raw)?,
    };
    let (change, pct) = derive(price, prev_close);

    let volume = num_opt(field(body, IDX_VOLUME));
    let turnover = num_opt(field(body, IDX_TURNOVER));

    let mut r = QuoteRec {
        code_idx: idx,
        status: STATUS_UNKNOWN,
        price,
        change,
        change_pct: pct,
        prev_close: prev_close.unwrap_or(0.0),
        open: num_opt(field(body, IDX_OPEN)).unwrap_or(0.0),
        high: num_opt(field(body, IDX_HIGH)).unwrap_or(0.0),
        low: num_opt(field(body, IDX_LOW)).unwrap_or(0.0),
        volume: match volume {
            None => 0.0,
            Some(v) if region == Region::Hk => v,     // 股，不换算
            Some(v) => v * 100.0,                     // 手 → 股
        },
        turnover: match turnover {
            None => 0.0,
            Some(v) if region == Region::Hk => v,     // HKD 元，不换算
            Some(v) => v * 10_000.0,                  // 万元 → 元
        },
        ts_compact: ts,
    };
    // 派生值可能溢出成 Inf（昨收极小、现价极大）；交给 Kotlin 的 hasFiniteNumbers 前先挡一道
    if !r.change.is_finite() || !r.change_pct.is_finite() {
        r.change = 0.0;
        r.change_pct = 0.0;
    }
    Some(r)
}

// ── 时间两种写法 ───────────────────────────────────────────────

/// A 股 `20261103100451` — 定宽 14 位，不给 `substring` 机会（停牌时是空串）。
fn civil_a(raw: &str) -> Option<i64> {
    let t = raw.trim().as_bytes();
    if t.len() != 14 || !t.iter().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let d = |a: usize, b: usize| -> Option<i32> {
        std::str::from_utf8(&t[a..b]).ok()?.parse().ok()
    };
    pack(d(0, 4)?, d(4, 6)?, d(6, 8)?, d(8, 10)?, d(10, 12)?, d(12, 14)?)
}

/// 港股 `2026/11/03 13:43:12` — 斜杠 + 空格，月日允许 1~2 位。
fn civil_hk(raw: &str) -> Option<i64> {
    let t = raw.trim();
    let (date, clock) = t.split_once(' ')?;
    let parts: Vec<&str> = date.split('/').collect();
    if parts.len() != 3 {
        return None;
    }
    let y: i32 = parts[0].parse().ok()?;
    let mo: i32 = parts[1].parse().ok()?;
    let d: i32 = parts[2].parse().ok()?;
    let cparts: Vec<&str> = clock.split(':').collect();
    if cparts.len() != 3 {
        return None;
    }
    let h: i32 = cparts[0].parse().ok()?;
    let mi: i32 = cparts[1].parse().ok()?;
    let s: i32 = cparts[2].parse().ok()?;
    pack(y, mo, d, h, mi, s)
}

fn pack(y: i32, mo: i32, d: i32, h: i32, mi: i32, s: i32) -> Option<i64> {
    let ok = (2000..=2100).contains(&y)
        && (1..=12).contains(&mo)
        && (1..=31).contains(&d)
        && (0..=23).contains(&h)
        && (0..=59).contains(&mi)
        && (0..=59).contains(&s);
    if !ok {
        return None;
    }
    Some(
        y as i64 * 10_000_000_000
            + mo as i64 * 100_000_000
            + d as i64 * 1_000_000
            + h as i64 * 10_000
            + mi as i64 * 100
            + s as i64,
    )
}

// ── 无分配工具 ─────────────────────────────────────────────────

fn find(hay: &[u8], needle: &[u8]) -> Option<usize> {
    if needle.len() > hay.len() {
        return None;
    }
    hay.windows(needle.len()).position(|w| w == needle)
}

fn rfind(hay: &[u8], needle: &[u8]) -> Option<usize> {
    if needle.len() > hay.len() {
        return None;
    }
    hay.windows(needle.len()).rposition(|w| w == needle)
}

fn count_fields(body: &str) -> usize {
    1 + body.as_bytes().iter().filter(|b| **b == b'~').count()
}

fn field(body: &str, idx: usize) -> Option<&str> {
    let bytes = body.as_bytes();
    let mut start = 0usize;
    let mut cur = 0usize;
    for (i, b) in bytes.iter().enumerate() {
        if *b == b'~' {
            if cur == idx {
                return Some(&body[start..i]);
            }
            cur += 1;
            start = i + 1;
        }
    }
    if cur == idx {
        return Some(&body[start..]);
    }
    None
}

fn num(s: &str) -> Option<f64> {
    let t = s.trim();
    if t.is_empty() {
        return None;
    }
    let v: f64 = t.parse().ok()?;
    if v.is_finite() {
        Some(v)
    } else {
        None
    }
}

fn num_opt(f: Option<&str>) -> Option<f64> {
    f.and_then(num)
}

fn derive(price: f64, prev_close: Option<f64>) -> (f64, f64) {
    match prev_close {
        Some(p) if p > 0.0 => {
            let c = price - p;
            (c, c / p * 100.0)
        }
        _ => (0.0, 0.0),
    }
}

/// 记录宽度与新浪共用，提醒改 ABI 的人：这里不是独立格式。
const _: () = assert!(RECORD_BYTES == 88);
