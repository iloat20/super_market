//! 腾讯。
//!
//! - 报价 `https://qt.gtimg.cn/q=<wire,...>` → `v_<wire>="1~名称~代码~现价~...";`，**GBK**
//! - 日/周/月 K `.../app/fqkline/get?param=<wire>,day,,,320,qfq` → `data.<wire>.qfqday`
//! - 分时 `.../appstock/app/minute/query?code=<wire>` → `data.<wire>.data.data`
//!
//! 三条协议坑，都是照 Android 侧实测定下来的：
//! 1. **报价**不支持美股（返回 `v_pv_none_match`），`supports()` 会把美股挡掉；
//! 2. **日 K 数组是 `[日期, 开, 收, 高, 低, 量]`**（O-C-H-L），不是 OHLC；
//! 3. **分时的量是当日累计手**，必须差分才是每分钟增量；A 股还要 ×100 换股。

use super::{http_text, sanitize, QuoteSource, SourceResult};
use crate::model::{Candle, Quote};
use crate::symbol::{Region, Sym};
use crate::timeutil;
use futures::future::BoxFuture;
use serde_json::Value;

const QUOTE_BASE: &str = "https://qt.gtimg.cn/q=";
const FQKLINE_BASE: &str = "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get";
const MINUTE_BASE: &str = "https://web.ifzq.gtimg.cn/appstock/app/minute/query";
const REFERER: &str = "https://gu.qq.com";

/// 腾讯报价最少 38 段，`29` 是空位（`split('~')` 会保留空串，不能 `filter` 压缩）。
const MIN_QUOTE_FIELDS: usize = 38;

pub struct TencentSource {
    client: reqwest::Client,
}

impl TencentSource {
    pub fn new(client: reqwest::Client) -> Self {
        Self { client }
    }

    async fn fetch_quotes(&self, syms: &[Sym]) -> SourceResult<Vec<Quote>> {
        let wires: Vec<String> = syms.iter().filter_map(|s| s.tencent()).collect();
        if wires.is_empty() {
            return Ok(vec![]);
        }
        let url = format!("{QUOTE_BASE}{}", wires.join(","));
        let text = http_text(&self.client, &url, REFERER, true).await?;
        Ok(sanitize(parse_quotes(&text)))
    }

    async fn fetch_kline(&self, sym: &Sym, period: &str, n: usize) -> SourceResult<Vec<Candle>> {
        let wire = sym.tencent_kline();
        if period == "1m" || period == "5m" {
            return self.fetch_minute(&wire, n, sym.region).await;
        }
        let p = match period {
            "day" => "day",
            "week" => "week",
            "month" => "month",
            other => return Err(format!("tencent does not support period `{other}`")),
        };
        let url = format!("{FQKLINE_BASE}?param={wire},{p},,,{},qfq", n.clamp(1, 640));
        let text = http_text(&self.client, &url, REFERER, false).await?;
        parse_kline(&text, &wire, p, sym.region)
    }

    async fn fetch_minute(&self, wire: &str, n: usize, region: Region) -> SourceResult<Vec<Candle>> {
        let url = format!("{MINUTE_BASE}?code={wire}");
        let text = http_text(&self.client, &url, REFERER, false).await?;
        let mut candles = parse_minute(&text, wire, region)?;
        if candles.len() > n {
            candles = candles.split_off(candles.len() - n);
        }
        Ok(candles)
    }
}

impl QuoteSource for TencentSource {
    fn name(&self) -> &'static str {
        "tencent"
    }

    fn supports(&self, sym: &Sym) -> bool {
        sym.tencent().is_some()
    }

    /// K 线比报价多一个市场：美股 K 线腾讯是给的（`usPDD.OQ`），只是报价不给。
    fn supports_kline(&self, _sym: &Sym) -> bool {
        true
    }

    fn quotes<'a>(&'a self, syms: &'a [Sym]) -> BoxFuture<'a, SourceResult<Vec<Quote>>> {
        Box::pin(self.fetch_quotes(syms))
    }

    fn kline<'a>(
        &'a self,
        sym: &'a Sym,
        period: &'a str,
        n: usize,
    ) -> BoxFuture<'a, SourceResult<Vec<Candle>>> {
        Box::pin(self.fetch_kline(sym, period, n))
    }
}

fn num(fields: &[&str], idx: usize) -> f64 {
    fields
        .get(idx)
        .and_then(|s| s.trim().parse::<f64>().ok())
        .filter(|v| v.is_finite())
        .unwrap_or(0.0)
}

fn text(fields: &[&str], idx: usize) -> Option<String> {
    fields
        .get(idx)
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty() && s != "-")
}

/// A 股量的单位是「手」，港股是「股」。
fn volume_scale(region: Region) -> f64 {
    match region {
        Region::Sh | Region::Sz => 100.0,
        _ => 1.0,
    }
}

fn parse_one(line: &str) -> Option<Quote> {
    let start = line.find("v_")? + 2;
    let rest = &line[start..];
    let eq = rest.find('=')?;
    let key = rest[..eq].trim();
    if key.contains("none_match") {
        return None;
    }
    let raw = rest[eq + 1..].trim();
    let raw = raw.strip_prefix('"')?;
    let body = raw
        .strip_suffix("\";")
        .or_else(|| raw.strip_suffix('"'))
        .or_else(|| raw.strip_suffix(";\""))?;

    let sym = Sym::from_tencent_key(key)?;
    let fields: Vec<&str> = body.split('~').collect();
    if fields.len() < MIN_QUOTE_FIELDS {
        return None;
    }

    let price = num(&fields, 3);
    if price <= 0.0 {
        return None;
    }
    let prev_close = num(&fields, 4);
    let scale = volume_scale(sym.region);
    // 成交额单位是万元；港股腾讯只做兜底（主源是新浪），不猜单位、原样返回。
    let turnover = match sym.region {
        Region::Sh | Region::Sz => num(&fields, 37) * 1e4,
        _ => num(&fields, 37),
    };

    let ts = match sym.region {
        Region::Hk => {
            let stamp = text(&fields, 30)?;
            let mut parts = stamp.split_whitespace();
            timeutil::slash_ymd_hms(parts.next()?, parts.next()?)?
        }
        _ => timeutil::compact(&text(&fields, 30)?)?,
    };

    let change = num(&fields, 31);
    let change_pct = num(&fields, 32);

    Some(Quote {
        code: sym.code.clone(),
        region: sym.region.tag().to_string(),
        name: text(&fields, 1),
        price,
        prev_close,
        open: num(&fields, 5),
        high: num(&fields, 33),
        low: num(&fields, 34),
        volume: num(&fields, 6) * scale,
        turnover,
        change: if change != 0.0 {
            change
        } else {
            price - prev_close
        },
        change_pct: if change_pct != 0.0 {
            change_pct
        } else if prev_close > 0.0 {
            (price - prev_close) / prev_close * 100.0
        } else {
            0.0
        },
        ts_millis: ts,
        source: "tencent".into(),
    })
}

pub fn parse_quotes(text: &str) -> Vec<Quote> {
    text.lines().filter_map(parse_one).collect()
}

/// 取 `data.<wire>`；上游偶尔用别的 key，退化为唯一那个值。
fn entry<'a>(root: &'a Value, wire: &str) -> Option<&'a Value> {
    let data = root.get("data")?;
    data.get(wire)
        .or_else(|| data.as_object().and_then(|o| o.values().next()))
}

/// 日 K：`[日期, 开, 收, 高, 低, 量]`，量按市场换算成股。
pub fn parse_kline(
    text: &str,
    wire: &str,
    period: &str,
    region: Region,
) -> SourceResult<Vec<Candle>> {
    let v: Value = serde_json::from_str(text.trim()).map_err(|e| format!("bad json: {e}"))?;
    let node = entry(&v, wire).ok_or_else(|| format!("no data.{wire}"))?;

    let rows = ["qfq", ""]
        .iter()
        .find_map(|prefix| {
            let key = format!("{prefix}{period}");
            node.get(&key).and_then(|x| x.as_array())
        })
        .ok_or_else(|| format!("no kline rows for {wire}/{period}"))?;

    let scale = volume_scale(region);
    let mut out = Vec::with_capacity(rows.len());
    for row in rows {
        let arr = match row.as_array() {
            Some(a) => a,
            None => continue,
        };
        let cell = |i: usize| -> Option<f64> {
            arr.get(i)
                .and_then(|x| {
                    x.as_str()
                        .map(|s| s.to_string())
                        .or_else(|| x.as_f64().map(|f| f.to_string()))
                })
                .and_then(|s| s.parse::<f64>().ok())
        };
        let date = arr.first().and_then(|x| x.as_str()).unwrap_or("");
        // ⚠️ 顺序：日期, 开, **收**, **高**, 低, 量
        let (Some(open), Some(close), Some(high), Some(low)) = (cell(1), cell(2), cell(3), cell(4))
        else {
            continue;
        };
        if date.is_empty() {
            continue;
        }
        out.push(Candle {
            t: date.to_string(),
            open,
            high,
            low,
            close,
            volume: cell(5).unwrap_or(0.0) * scale,
        });
    }
    if out.is_empty() {
        return Err("kline had no usable rows".into());
    }
    Ok(out)
}

/// 分时：`"09:30 39.75 1234 49383858.0"`，第 3 段是**当日累计手**。
///
/// 输出按分钟增量（股）。分时上游只给一个价，OHLC 同一值——画折线够用。
pub fn parse_minute(text: &str, wire: &str, region: Region) -> SourceResult<Vec<Candle>> {
    let v: Value = serde_json::from_str(text.trim()).map_err(|e| format!("bad json: {e}"))?;
    let node = entry(&v, wire).ok_or_else(|| format!("no data.{wire}"))?;
    let block = node
        .get("data")
        .ok_or_else(|| format!("no data.{wire}.data"))?;

    // 新形状：`data.<wire>.data = {date, data:[...]}`；老形状：`data.<wire>.data` 直接是数组。
    let (date, rows) = match block {
        Value::Object(o) => (
            o.get("date").and_then(|x| x.as_str()).unwrap_or(""),
            o.get("data").and_then(|x| x.as_array()),
        ),
        Value::Array(a) => (
            node.get("date").and_then(|x| x.as_str()).unwrap_or(""),
            Some(a),
        ),
        _ => ("", None),
    };
    let rows = rows.ok_or_else(|| "minute payload has no rows".to_string())?;
    if date.len() != 8 {
        return Err("minute payload has no usable date".into());
    }
    let day = format!("{}-{}-{}", &date[0..4], &date[4..6], &date[6..8]);

    let scale = volume_scale(region);
    let mut prev_hands = 0.0;
    let mut out = Vec::with_capacity(rows.len());

    for row in rows {
        let s = match row.as_str() {
            Some(s) => s,
            None => continue,
        };
        let mut it = s.split_whitespace();
        let (Some(stamp), Some(price_s)) = (it.next(), it.next()) else {
            continue;
        };
        let price = match price_s.parse::<f64>() {
            Ok(p) if p > 0.0 => p,
            _ => continue,
        };
        // 有 `09:30` 也有 `0930` 两种写法
        let hhmm = if stamp.len() == 5 && stamp.as_bytes()[2] == b':' {
            stamp.to_string()
        } else if stamp.len() == 4 {
            format!("{}:{}", &stamp[0..2], &stamp[2..4])
        } else {
            continue;
        };

        let cum_hands = it.next().and_then(|v| v.parse::<f64>().ok()).unwrap_or(0.0);
        let delta = (cum_hands - prev_hands).max(0.0);
        prev_hands = cum_hands;

        out.push(Candle {
            t: format!("{day} {hhmm}"),
            open: price,
            high: price,
            low: price,
            close: price,
            volume: delta * scale,
        });
    }
    if out.is_empty() {
        return Err("minute had no usable rows".into());
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn a_share_line() -> String {
        let mut f = vec![""; 40];
        f[1] = "格力电器";
        f[2] = "000651";
        f[3] = "39.90";
        f[4] = "39.75";
        f[5] = "39.70";
        f[6] = "123456";
        f[30] = "20261103150003";
        f[31] = "0.15";
        f[32] = "0.38";
        f[33] = "40.10";
        f[34] = "39.50";
        f[37] = "49383.8585";
        format!("v_sz000651=\"{}\";", f.join("~"))
    }

    #[test]
    fn parses_a_share_and_scales_units() {
        let q = &parse_quotes(&a_share_line())[0];
        assert_eq!(q.code, "000651");
        assert_eq!(q.region, "SZ");
        assert_eq!(q.name.as_deref(), Some("格力电器"));
        assert!((q.price - 39.9).abs() < 1e-9);
        assert!((q.prev_close - 39.75).abs() < 1e-9);
        assert!((q.open - 39.7).abs() < 1e-9);
        assert!((q.high - 40.1).abs() < 1e-9);
        assert!((q.low - 39.5).abs() < 1e-9);
        // 手 → 股
        assert!((q.volume - 12_345_600.0).abs() < 1e-6);
        // 万元 → 元
        assert!((q.turnover - 493_838_585.0).abs() < 1.0);
        assert!((q.change - 0.15).abs() < 1e-9);
        assert_eq!(q.ts_millis, timeutil::compact("20261103150003").unwrap());
        assert_eq!(q.source, "tencent");
    }

    #[test]
    fn parses_hk() {
        let mut f = vec![""; 40];
        f[1] = "腾讯控股";
        f[2] = "00700";
        f[3] = "391.0";
        f[4] = "388.0";
        f[5] = "390.0";
        f[6] = "20987654";
        f[30] = "2026/11/03 13:43:12";
        f[33] = "392.0";
        f[34] = "387.0";
        f[37] = "8123456789";
        let line = format!("v_hk00700=\"{}\";", f.join("~"));
        let q = &parse_quotes(&line)[0];
        assert_eq!(q.code, "00700");
        assert_eq!(q.region, "HK");
        assert_eq!(
            q.ts_millis,
            timeutil::slash_ymd_hms("2026/11/03", "13:43:12").unwrap()
        );
        // 港股不做 ×100，量就是股
        assert!((q.volume - 20_987_654.0).abs() < 1e-6);
    }

    #[test]
    fn rejects_none_match_short_and_us() {
        assert!(parse_quotes("v_pv_none_match=\"1\";").is_empty());
        assert!(parse_quotes("v_sz000651=\"1~格\";").is_empty());
        // 美股走腾讯报价即便报回来也不收（supports() 已经挡掉，这里是双保险）
        let mut f = vec![""; 40];
        f[3] = "110.0";
        let line = format!("v_usPDD=\"{}\";", f.join("~"));
        assert!(parse_quotes(&line).is_empty());
    }

    #[test]
    fn parses_qfqday_rows_in_open_close_high_low_order() {
        let body = r#"{"code":0,"data":{"sz000651":{"qfqday":[["2026-12-10","39.10","39.50","39.80","39.00","1234567.00"],["2026-12-11","39.50","40.00","40.10","39.40","2234567.00"]],"qt":{}}}}"#;
        let k = parse_kline(body, "sz000651", "day", Region::Sz).unwrap();
        assert_eq!(k.len(), 2);
        assert_eq!(k[1].t, "2026-12-11");
        assert!((k[1].open - 39.5).abs() < 1e-9);
        assert!((k[1].close - 40.0).abs() < 1e-9);
        assert!((k[1].high - 40.1).abs() < 1e-9);
        assert!((k[1].low - 39.4).abs() < 1e-9);
        // A 股日 K 量是手 → 股
        assert!((k[1].volume - 223_456_700.0).abs() < 1e-3);
    }

    #[test]
    fn hk_kline_volume_is_not_scaled() {
        let body = r#"{"data":{"hk00700":{"qfqday":[["2026-12-11","390.0","391.0","392.0","389.0","20987654.00"]]}}}"#;
        let k = parse_kline(body, "hk00700", "day", Region::Hk).unwrap();
        assert!((k[0].volume - 20_987_654.0).abs() < 1e-6);
    }

    #[test]
    fn kline_reports_missing_symbol() {
        assert!(parse_kline(r#"{"data":{}}"#, "sz000651", "day", Region::Sz).is_err());
        assert!(parse_kline("not json", "sz000651", "day", Region::Sz).is_err());
    }

    #[test]
    fn minute_diffs_cumulative_hands() {
        let body = r#"{"code":0,"data":{"sz000651":{"data":{"date":"20261211","data":["09:30 39.75 100 4000.0","09:31 39.80 250 10000.0","09:32 39.85 300 12000.0"]}}}}"#;
        let k = parse_minute(body, "sz000651", Region::Sz).unwrap();
        assert_eq!(k.len(), 3);
        assert_eq!(k[0].t, "2026-12-11 09:30");
        assert!((k[0].close - 39.75).abs() < 1e-9);
        // 累计 100 / 250 / 300 手 → 增量 100 / 150 / 50，再 ×100 换股
        assert!((k[0].volume - 10_000.0).abs() < 1e-6);
        assert!((k[1].volume - 15_000.0).abs() < 1e-6);
        assert!((k[2].volume - 5_000.0).abs() < 1e-6);
    }

    #[test]
    fn minute_accepts_compact_time_and_old_array_shape() {
        let body = r#"{"data":{"sz000651":{"date":"20261211","data":["0930 39.75 100 4000.0","0931 39.80 250 10000.0"]}}}"#;
        let k = parse_minute(body, "sz000651", Region::Sz).unwrap();
        assert_eq!(k[0].t, "2026-12-11 09:30");
        assert_eq!(k[1].t, "2026-12-11 09:31");
    }
}
