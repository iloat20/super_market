//! 新浪财经。
//!
//! 两个端点，两种报文：
//! - 报价 `https://hq.sinajs.cn/list=<wire,...>` → `var hq_str_<wire>="f0,f1,...";`，**GBK**
//! - K 线 `https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData`
//!   → **裸 JSON 数组**（没有外层对象，没有 `data` 包装）
//!
//! 三个市场字段表完全不同、且**互不兼容**，所以 parse 里按市场分三条路，不做「统一偏移量」的抽象。

use super::{http_text, sanitize, QuoteSource, SourceResult};
use crate::model::{Candle, Quote};
use crate::symbol::{Region, Sym};
use crate::timeutil;
use futures::future::BoxFuture;
use serde_json::Value;

const QUOTE_BASE: &str = "https://hq.sinajs.cn/list=";
const KLINE_BASE: &str =
    "https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData";
const REFERER: &str = "https://finance.sina.com.cn";

pub struct SinaSource {
    client: reqwest::Client,
}

impl SinaSource {
    pub fn new(client: reqwest::Client) -> Self {
        Self { client }
    }

    async fn fetch_quotes(&self, syms: &[Sym]) -> SourceResult<Vec<Quote>> {
        if syms.is_empty() {
            return Ok(vec![]);
        }
        let list = syms.iter().map(|s| s.sina()).collect::<Vec<_>>().join(",");
        let url = format!("{QUOTE_BASE}{list}");
        let text = http_text(&self.client, &url, REFERER, true).await?;
        Ok(sanitize(parse_quotes(&text)))
    }

    async fn fetch_kline(&self, sym: &Sym, period: &str, n: usize) -> SourceResult<Vec<Candle>> {
        let scale = sina_scale(period)
            .ok_or_else(|| format!("sina does not support period `{period}`"))?;
        let url = format!(
            "{KLINE_BASE}?symbol={}&scale={scale}&datalen={}",
            sym.sina(),
            n.clamp(1, 1_024)
        );
        let text = http_text(&self.client, &url, REFERER, false).await?;
        parse_kline(&text)
    }
}

impl QuoteSource for SinaSource {
    fn name(&self) -> &'static str {
        "sina"
    }

    fn supports(&self, _sym: &Sym) -> bool {
        true
    }

    /// 实测：`symbol=hk00700` / `gb_aapl` 在这个接口上返回 `null`，只有沪深有数据。
    fn supports_kline(&self, sym: &Sym) -> bool {
        matches!(sym.region, Region::Sh | Region::Sz)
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

/// 新浪的 `scale` 是分钟数：日线 240。周/月线新浪这个接口不直接给，交回上层换源。
fn sina_scale(period: &str) -> Option<&'static str> {
    Some(match period {
        "1m" => "1",
        "5m" => "5",
        "15m" => "15",
        "30m" => "30",
        "60m" => "60",
        "day" => "240",
        _ => return None,
    })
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
        .filter(|s| !s.is_empty())
}

/// 一条 `var hq_str_xxx="...";`
fn parse_one(line: &str) -> Option<(Sym, Quote)> {
    let start = line.find("hq_str_")? + "hq_str_".len();
    let rest = &line[start..];
    let eq = rest.find('=')?;
    let key = &rest[..eq];
    let raw = rest[eq + 1..].trim();
    let raw = raw.strip_prefix('"')?;
    let body = raw
        .strip_suffix("\";")
        .or_else(|| raw.strip_suffix('"'))
        .or_else(|| raw.strip_suffix(";\""))?;
    let fields: Vec<&str> = body.split(',').collect();
    let sym = Sym::from_sina_key(key)?;

    let (name, open, prev_close, price, high, low, volume, turnover, ts) = match sym.region {
        // A 股：沪 34 / 深 33 字段，开-收-现 的顺序是「今开, 昨收, 现价」
        Region::Sh | Region::Sz => {
            if fields.len() < 33 {
                return None;
            }
            let ts = timeutil::ymd_hms(fields[30], fields[31])?;
            (
                text(&fields, 0),
                num(&fields, 1),
                num(&fields, 2),
                num(&fields, 3),
                num(&fields, 4),
                num(&fields, 5),
                num(&fields, 8),
                num(&fields, 9),
                ts,
            )
        }
        // 港股：19 个有效字段，涨跌额/幅由上游直接给
        Region::Hk => {
            if fields.len() < 19 {
                return None;
            }
            let ts = timeutil::slash_ymd_hms(fields[17], fields[18])?;
            (
                text(&fields, 1),
                num(&fields, 2),
                num(&fields, 3),
                num(&fields, 6),
                num(&fields, 4),
                num(&fields, 5),
                num(&fields, 12),
                num(&fields, 11),
                ts,
            )
        }
        // 美股：≥31 字段，时间整串就在 f3
        Region::Us => {
            if fields.len() < 31 {
                return None;
            }
            let ts = timeutil::full_stamp(fields[3])?;
            (
                text(&fields, 0),
                num(&fields, 5),
                num(&fields, 26),
                num(&fields, 1),
                num(&fields, 6),
                num(&fields, 7),
                num(&fields, 10),
                num(&fields, 30),
                ts,
            )
        }
    };

    if price <= 0.0 {
        return None;
    }
    let change = match sym.region {
        Region::Hk => num(&fields, 7),
        Region::Us => num(&fields, 4),
        _ => price - prev_close,
    };
    let change_pct = match sym.region {
        Region::Hk => num(&fields, 8),
        Region::Us => num(&fields, 2),
        _ => {
            if prev_close > 0.0 {
                (price - prev_close) / prev_close * 100.0
            } else {
                0.0
            }
        }
    };

    Some((
        sym.clone(),
        Quote {
            code: sym.code.clone(),
            region: sym.region.tag().to_string(),
            name,
            price,
            prev_close,
            open,
            high,
            low,
            volume,
            turnover,
            change,
            change_pct,
            ts_millis: ts,
            source: "sina".into(),
        },
    ))
}

pub fn parse_quotes(text: &str) -> Vec<Quote> {
    text.lines().filter_map(parse_one).map(|(_, q)| q).collect()
}

/// 裸数组：`[{"day":"2026-12-11","open":"39.1",...}, ...]`
pub fn parse_kline(text: &str) -> SourceResult<Vec<Candle>> {
    let trimmed = text.trim();
    if trimmed.is_empty() || trimmed == "null" {
        return Err("empty kline body".into());
    }
    let v: Value = serde_json::from_str(trimmed).map_err(|e| format!("bad json: {e}"))?;
    let arr = v.as_array().ok_or_else(|| "kline is not an array".to_string())?;
    let mut out = Vec::with_capacity(arr.len());
    for row in arr {
        let pick = |k: &str| -> Option<f64> {
            row.get(k)
                .and_then(|x| x.as_str().map(|s| s.trim().to_string()).or_else(|| x.as_f64().map(|f| f.to_string())))
                .and_then(|s| s.parse::<f64>().ok())
        };
        let day = row.get("day").and_then(|x| x.as_str()).unwrap_or("");
        if day.is_empty() {
            continue;
        }
        let (Some(open), Some(high), Some(low), Some(close)) =
            (pick("open"), pick("high"), pick("low"), pick("close"))
        else {
            continue;
        };
        out.push(Candle {
            t: day.to_string(),
            open,
            high,
            low,
            close,
            volume: pick("volume").unwrap_or(0.0),
        });
    }
    if out.is_empty() {
        return Err("kline had no usable rows".into());
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn a_share_line() -> String {
        // 33 字段：0 名 1 开 2 昨收 3 现价 4 高 5 低 6 买一 7 卖一 8 量 9 额
        // 10..29 五档, 30 日期 31 时间 32 状态
        let mut f = vec!["0"; 33];
        f[0] = "格力电器";
        f[1] = "39.700";
        f[2] = "39.750";
        f[3] = "39.900";
        f[4] = "40.100";
        f[5] = "39.500";
        f[6] = "39.890";
        f[7] = "39.900";
        f[8] = "12345678";
        f[9] = "493838585.000";
        f[30] = "2026-11-03";
        f[31] = "15:00:03";
        f[32] = "00";
        format!("var hq_str_sz000651=\"{}\";", f.join(","))
    }

    #[test]
    fn parses_a_share_fields() {
        let q = &parse_quotes(&a_share_line())[0];
        assert_eq!(q.code, "000651");
        assert_eq!(q.region, "SZ");
        assert_eq!(q.name.as_deref(), Some("格力电器"));
        assert!((q.open - 39.7).abs() < 1e-9);
        assert!((q.prev_close - 39.75).abs() < 1e-9);
        assert!((q.price - 39.9).abs() < 1e-9);
        assert!((q.volume - 12_345_678.0).abs() < 1e-9);
        assert!((q.turnover - 493_838_585.0).abs() < 1e-6);
        assert!((q.change - 0.15).abs() < 1e-9);
        assert!((q.change_pct - (0.15 / 39.75 * 100.0)).abs() < 1e-9);
        assert_eq!(q.ts_millis, timeutil::ymd_hms("2026-11-03", "15:00:03").unwrap());
        assert_eq!(q.source, "sina");
    }

    #[test]
    fn parses_hk_fields() {
        let mut f = vec!["0"; 19];
        f[0] = "TENCENT";
        f[1] = "腾讯控股";
        f[2] = "390.000";
        f[3] = "388.000";
        f[4] = "392.000";
        f[5] = "387.000";
        f[6] = "391.000";
        f[7] = "3.000";
        f[8] = "0.773";
        f[11] = "8123456789.000";
        f[12] = "20987654";
        f[17] = "2026/11/03";
        f[18] = "13:58:18";
        let line = format!("var hq_str_rt_hk00700=\"{}\";", f.join(","));
        let q = &parse_quotes(&line)[0];
        assert_eq!(q.code, "00700");
        assert_eq!(q.region, "HK");
        assert_eq!(q.name.as_deref(), Some("腾讯控股"));
        assert!((q.price - 391.0).abs() < 1e-9);
        assert!((q.change - 3.0).abs() < 1e-9);
        assert!((q.change_pct - 0.773).abs() < 1e-9);
        assert!((q.turnover - 8_123_456_789.0).abs() < 1e-3);
    }

    #[test]
    fn parses_us_fields() {
        let mut f = vec!["0"; 31];
        f[0] = "拼多多";
        f[1] = "110.670";
        f[2] = "-0.850";
        f[3] = "2026-11-05 18:16:10";
        f[4] = "-0.950";
        f[5] = "111.500";
        f[6] = "112.000";
        f[7] = "109.800";
        f[10] = "9876543";
        f[26] = "111.620";
        f[30] = "1087654321";
        let line = format!("var hq_str_gb_pdd=\"{}\";", f.join(","));
        let q = &parse_quotes(&line)[0];
        assert_eq!(q.code, "PDD");
        assert_eq!(q.region, "US");
        assert!((q.price - 110.67).abs() < 1e-9);
        assert!((q.prev_close - 111.62).abs() < 1e-9);
        assert!((q.change - (-0.95)).abs() < 1e-9);
        assert_eq!(q.ts_millis, timeutil::full_stamp("2026-11-05 18:16:10").unwrap());
    }

    #[test]
    fn drops_suspended_and_malformed() {
        // 停牌：价格 0
        let mut f = vec!["0"; 33];
        f[0] = "某某";
        f[30] = "2026-11-03";
        f[31] = "15:00:03";
        let line = format!("var hq_str_sh600000=\"{}\";", f.join(","));
        assert!(parse_quotes(&line).is_empty());

        // 字段不足
        let line = "var hq_str_sz000651=\"格力电器,39.7\";";
        assert!(parse_quotes(line).is_empty());

        // 腾讯那种不匹配的报文
        assert!(parse_quotes("v_pv_none_match=\"1\";").is_empty());
    }

    #[test]
    fn parses_multiple_lines_and_ignores_noise() {
        let text = format!("{}\n\n{}\n", a_share_line(), a_share_line());
        assert_eq!(parse_quotes(&text).len(), 2);
    }

    #[test]
    fn parses_bare_array_kline() {
        let body = r#"[{"day":"2026-12-10","open":"39.10","high":"39.80","low":"39.00","close":"39.50","volume":"1234567"},{"day":"2026-12-11","open":"39.50","high":"40.10","low":"39.40","close":"40.00","volume":"2234567"}]"#;
        let k = parse_kline(body).unwrap();
        assert_eq!(k.len(), 2);
        assert_eq!(k[1].t, "2026-12-11");
        assert!((k[1].close - 40.0).abs() < 1e-9);
        assert!((k[0].volume - 1_234_567.0).abs() < 1e-6);
    }

    #[test]
    fn kline_rejects_object_wrapper_and_empty() {
        assert!(parse_kline(r#"{"data":[]}"#).is_err());
        assert!(parse_kline("null").is_err());
        assert!(parse_kline("[]").is_err());
    }

    #[test]
    fn scale_table() {
        assert_eq!(sina_scale("day"), Some("240"));
        assert_eq!(sina_scale("1m"), Some("1"));
        assert_eq!(sina_scale("week"), None);
    }
}
