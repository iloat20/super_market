//! 新浪行情批量解析器 —— 与 Kotlin `source/SinaSource.kt` **逐字节同语义**。
//!
//! 为什么这块要下沉：一次轮询就是一次「几十只股票 × 33~34 字段」的文本拆解，
//! Kotlin 侧原实现会为每一行产生 `String` + `List<String>` + 每个字段的临时串，
//! 500ms 一跳的盯盘页等于持续给 ART 制造垃圾。这里用**一条响应一次调用、
//! 一次写入定长二进制记录**的方式，把解析留在原生层，Kotlin 只按需构造
//! 真正要展示的 `Quote`。
//!
//! 三条铁律（照抄 Kotlin 侧注释，错一条就是错一个价）：
//! 1. 字段下标按市场分开钉死，A 股沪 34 / 深 33 不固定，**不能倒数**；
//! 2. `price <= 0`（退市/停牌/无成交）与时间戳不可信一律**丢弃**，不覆盖旧价；
//! 3. 单行脏数据只跳这一行，绝不炸整批。

/// 一条记录在共享缓冲里的字节宽度（必须与 Kotlin `SinaNative.RECORD_BYTES` 一致）。
///
/// 布局（小端）：
/// `0..4` code_idx(i32) · `4..8` status(i32) · `8..16` price ·
/// `16..24` change · `24..32` change_pct · `32..40` prev_close ·
/// `40..48` open · `48..56` high · `56..64` low · `64..72` volume ·
/// `72..80` turnover · `80..88` ts_compact(i64)
pub const RECORD_BYTES: usize = 88;

/// 交易状态：与 Kotlin `TradingStatus` 序号一一对应。
pub const STATUS_NORMAL: i32 = 0;
pub const STATUS_SUSPENDED: i32 = 1;
pub const STATUS_DELISTED: i32 = 2;
pub const STATUS_UNKNOWN: i32 = 3;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct QuoteRec {
    pub code_idx: i32,
    pub status: i32,
    pub price: f64,
    pub change: f64,
    pub change_pct: f64,
    pub prev_close: f64,
    pub open: f64,
    pub high: f64,
    pub low: f64,
    pub volume: f64,
    pub turnover: f64,
    /// `yyyyMMddHHmmss` 压缩整数；`0` 表示时间不可信（该行已被丢弃）。
    pub ts_compact: i64,
}

impl QuoteRec {
    fn zero() -> Self {
        QuoteRec {
            code_idx: -1,
            status: STATUS_UNKNOWN,
            price: 0.0,
            change: 0.0,
            change_pct: 0.0,
            prev_close: 0.0,
            open: 0.0,
            high: 0.0,
            low: 0.0,
            volume: 0.0,
            turnover: 0.0,
            ts_compact: 0,
        }
    }

    /// 写进共享缓冲（定长，无分配）。
    pub fn write_to(&self, dst: &mut [u8]) {
        dst[0..4].copy_from_slice(&self.code_idx.to_le_bytes());
        dst[4..8].copy_from_slice(&self.status.to_le_bytes());
        dst[8..16].copy_from_slice(&self.price.to_le_bytes());
        dst[16..24].copy_from_slice(&self.change.to_le_bytes());
        dst[24..32].copy_from_slice(&self.change_pct.to_le_bytes());
        dst[32..40].copy_from_slice(&self.prev_close.to_le_bytes());
        dst[40..48].copy_from_slice(&self.open.to_le_bytes());
        dst[48..56].copy_from_slice(&self.high.to_le_bytes());
        dst[56..64].copy_from_slice(&self.low.to_le_bytes());
        dst[64..72].copy_from_slice(&self.volume.to_le_bytes());
        dst[72..80].copy_from_slice(&self.turnover.to_le_bytes());
        dst[80..88].copy_from_slice(&self.ts_compact.to_le_bytes());
    }
}

const WIRE_HK: &str = "rt_hk";
const WIRE_US: &str = "gb_";

// A 股字段下标
const A_OPEN: usize = 1;
const A_PREV_CLOSE: usize = 2;
const A_PRICE: usize = 3;
const A_HIGH: usize = 4;
const A_LOW: usize = 5;
const A_VOLUME: usize = 8;
const A_TURNOVER: usize = 9;
const A_DATE: usize = 30;
const A_TIME: usize = 31;
const A_STATUS: usize = 32;
const A_MIN_FIELDS: usize = 33;

// 港股字段下标
const HK_OPEN: usize = 2;
const HK_PREV_CLOSE: usize = 3;
const HK_HIGH: usize = 4;
const HK_LOW: usize = 5;
const HK_PRICE: usize = 6;
const HK_CHANGE: usize = 7;
const HK_CHANGE_PCT: usize = 8;
const HK_TURNOVER: usize = 11;
const HK_VOLUME: usize = 12;
const HK_DATE: usize = 17;
const HK_TIME: usize = 18;
const HK_MIN_FIELDS: usize = 19;

// 美股字段下标
const US_PRICE: usize = 1;
const US_CHANGE_PCT: usize = 2;
const US_TIME: usize = 3;
const US_CHANGE: usize = 4;
const US_OPEN: usize = 5;
const US_HIGH: usize = 6;
const US_LOW: usize = 7;
const US_VOLUME: usize = 10;
const US_PREV_CLOSE: usize = 26;
const US_TURNOVER: usize = 30;
const US_MIN_FIELDS: usize = 31;

/// 批量解析。`symbols` 是本次请求发出去的 wire 写法（`sz000651` / `rt_hk00700` / `gb_aapl`），
/// 返回值里 `code_idx` 指向这个数组下标；响应里出现但没订阅的代码直接丢弃。
pub fn parse_batch(body: &[u8], symbols: &[&str]) -> Vec<QuoteRec> {
    let mut out = Vec::with_capacity(symbols.len());
    // 行扫描：不用 split('\n') 的 String，直接在字节上走。
    for line in body.split(|b| *b == b'\n') {
        if let Some(rec) = parse_line(line, symbols) {
            out.push(rec);
        }
    }
    out
}

fn parse_line(line: &[u8], symbols: &[&str]) -> Option<QuoteRec> {
    let eq = find(line, b"=\"")?;
    let key_at = find(line, b"hq_str_")?;
    if key_at + 7 >= eq {
        return None;
    }
    let end = rfind(line, b"\";")?;
    if end <= eq + 2 {
        return None; // 代码不存在 / 最后一行不完整
    }
    let body_bytes = &line[eq + 2..end];
    if body_bytes.is_empty() {
        return None; // 代码不存在：HTTP 200 + 空串
    }
    let symbol = std::str::from_utf8(&line[key_at + 7..eq]).ok()?;
    let idx = symbols.iter().position(|s| *s == symbol)? as i32;

    let body = std::str::from_utf8(body_bytes).ok()?;
    let n = count_fields(body);

    if symbol.starts_with(WIRE_HK) {
        if n < HK_MIN_FIELDS {
            return None;
        }
        to_hk(body, idx)
    } else if symbol.starts_with(WIRE_US) {
        if n < US_MIN_FIELDS {
            return None;
        }
        to_us(body, idx)
    } else {
        if n < A_MIN_FIELDS {
            return None;
        }
        to_a(body, idx)
    }
}

fn to_a(body: &str, idx: i32) -> Option<QuoteRec> {
    let price = num(field(body, A_PRICE)?)?;
    if price <= 0.0 {
        return None;
    }
    let prev_close = num_opt(field(body, A_PREV_CLOSE));
    let ts = civil_from_parts(
        field(body, A_DATE)?,
        field(body, A_TIME)?,
        DateStyle::Dash,
    )?;
    let (change, pct) = derive(price, prev_close);
    let mut r = QuoteRec::zero();
    r.code_idx = idx;
    r.status = status_of(field(body, A_STATUS).unwrap_or(""));
    r.price = price;
    r.change = change;
    r.change_pct = pct;
    r.prev_close = prev_close.unwrap_or(0.0);
    r.open = num_opt(field(body, A_OPEN)).unwrap_or(0.0);
    r.high = num_opt(field(body, A_HIGH)).unwrap_or(0.0);
    r.low = num_opt(field(body, A_LOW)).unwrap_or(0.0);
    r.volume = num_opt(field(body, A_VOLUME)).unwrap_or(0.0);
    r.turnover = num_opt(field(body, A_TURNOVER)).unwrap_or(0.0);
    r.ts_compact = ts;
    Some(r)
}

fn to_hk(body: &str, idx: i32) -> Option<QuoteRec> {
    let price = num(field(body, HK_PRICE)?)?;
    if price <= 0.0 {
        return None;
    }
    let ts = civil_from_parts(field(body, HK_DATE)?, field(body, HK_TIME)?, DateStyle::Slash)?;
    let prev_close = num_opt(field(body, HK_PREV_CLOSE));
    let change = match num_opt(field(body, HK_CHANGE)) {
        Some(v) => v,
        None => match prev_close {
            Some(p) if p > 0.0 => price - p,
            _ => 0.0,
        },
    };
    let pct = match num_opt(field(body, HK_CHANGE_PCT)) {
        Some(v) => v,
        None => match prev_close {
            Some(p) if p > 0.0 && change != 0.0 => change / p * 100.0,
            _ => 0.0,
        },
    };
    let mut r = QuoteRec::zero();
    r.code_idx = idx;
    r.status = STATUS_UNKNOWN;
    r.price = price;
    r.change = change;
    r.change_pct = pct;
    r.prev_close = prev_close.unwrap_or(0.0);
    r.open = num_opt(field(body, HK_OPEN)).unwrap_or(0.0);
    r.high = num_opt(field(body, HK_HIGH)).unwrap_or(0.0);
    r.low = num_opt(field(body, HK_LOW)).unwrap_or(0.0);
    r.volume = num_opt(field(body, HK_VOLUME)).unwrap_or(0.0);
    r.turnover = num_opt(field(body, HK_TURNOVER)).unwrap_or(0.0);
    r.ts_compact = ts;
    Some(r)
}

fn to_us(body: &str, idx: i32) -> Option<QuoteRec> {
    let price = num(field(body, US_PRICE)?)?;
    if price <= 0.0 {
        return None;
    }
    let ts = civil_from_stamp(field(body, US_TIME)?)?;
    let mut r = QuoteRec::zero();
    r.code_idx = idx;
    r.status = STATUS_UNKNOWN;
    r.price = price;
    r.change = num_opt(field(body, US_CHANGE)).unwrap_or(0.0);
    r.change_pct = num_opt(field(body, US_CHANGE_PCT)).unwrap_or(0.0);
    r.prev_close = num_opt(field(body, US_PREV_CLOSE)).unwrap_or(0.0);
    r.open = num_opt(field(body, US_OPEN)).unwrap_or(0.0);
    r.high = num_opt(field(body, US_HIGH)).unwrap_or(0.0);
    r.low = num_opt(field(body, US_LOW)).unwrap_or(0.0);
    r.volume = num_opt(field(body, US_VOLUME)).unwrap_or(0.0);
    r.turnover = num_opt(field(body, US_TURNOVER)).unwrap_or(0.0);
    r.ts_compact = ts;
    Some(r)
}

// ── 字节/字段工具（全部无分配） ─────────────────────────────────────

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
    1 + body.as_bytes().iter().filter(|b| **b == b',').count()
}

/// 第 `idx` 个逗号分隔字段；越界返回 `None`。
fn field(body: &str, idx: usize) -> Option<&str> {
    let mut start = 0usize;
    let bytes = body.as_bytes();
    let mut cur = 0usize;
    for (i, b) in bytes.iter().enumerate() {
        if *b == b',' {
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

/// 与 Kotlin `toWireDouble` 同义：空串/`-`/NaN/Inf 一律 `None`。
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

fn status_of(raw: &str) -> i32 {
    match raw.trim() {
        "00" => STATUS_NORMAL,
        "01" => STATUS_SUSPENDED,
        "02" => STATUS_DELISTED,
        _ => STATUS_UNKNOWN,
    }
}

// ── 日期时间：只做「严格范围 + 分解」，时区折算留在 Kotlin ────────────

#[derive(Clone, Copy, PartialEq)]
enum DateStyle {
    Dash,
    Slash,
}

fn all_digits(s: &[u8]) -> bool {
    !s.is_empty() && s.iter().all(|b| b.is_ascii_digit())
}

/// `date` + `time` → `yyyyMMddHHmmss`。格式与范围任一不合规返回 `None`
/// （对应 Kotlin 的 `checkedMillis` 拒绝策略：避免超界值被日历归一化）。
fn civil_from_parts(date: &str, time: &str, style: DateStyle) -> Option<i64> {
    let d = date.trim();
    let t = time.trim();
    let (y, mo, da) = parse_date(d, style)?;
    let (h, mi, s) = parse_clock(t)?;
    pack(y, mo, da, h, mi, s)
}

fn civil_from_stamp(raw: &str) -> Option<i64> {
    let t = raw.trim();
    // 严格 `yyyy-MM-dd HH:mm:ss` 的形状（日期段必须 4-2-2，时间允许 1~2 位）
    let (date, clock) = t.split_once(' ')?;
    let (y, mo, da) = parse_date(date, DateStyle::Dash)?;
    let (h, mi, s) = parse_clock(clock)?;
    pack(y, mo, da, h, mi, s)
}

fn parse_date(s: &str, style: DateStyle) -> Option<(i32, i32, i32)> {
    let sep = match style {
        DateStyle::Dash => '-',
        DateStyle::Slash => '/',
    };
    let parts: Vec<&str> = s.split(sep).collect();
    if parts.len() != 3 || !all_digits(parts[0].as_bytes()) {
        return None;
    }
    // 年份必须 4 位，月日宽度按风格：Dash 严格 2 位，Slash 允许 1~2 位
    if parts[0].len() != 4 || !all_digits(parts[1].as_bytes()) || !all_digits(parts[2].as_bytes()) {
        return None;
    }
    let ok_width = match style {
        DateStyle::Dash => parts[1].len() == 2 && parts[2].len() == 2,
        DateStyle::Slash => {
            (1..=2).contains(&parts[1].len()) && (1..=2).contains(&parts[2].len())
        }
    };
    if !ok_width {
        return None;
    }
    Some((
        parts[0].parse().ok()?,
        parts[1].parse().ok()?,
        parts[2].parse().ok()?,
    ))
}

fn parse_clock(s: &str) -> Option<(i32, i32, i32)> {
    let parts: Vec<&str> = s.split(':').collect();
    if parts.len() != 3 {
        return None;
    }
    for p in &parts {
        if !all_digits(p.as_bytes()) || p.len() > 2 {
            return None;
        }
    }
    Some((
        parts[0].parse().ok()?,
        parts[1].parse().ok()?,
        parts[2].parse().ok()?,
    ))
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
