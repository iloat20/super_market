//! 标的与「上游线格式」的换算。
//!
//! 三家上游、三个市场，写法互不相同，且**不能互相推导**：
//! - 新浪报价：A 股 `sz000651`，港股 `rt_hk00700`，美股 `gb_pdd`（小写）
//! - 腾讯报价：A 股 `sz000651`，港股 `hk00700`（无下划线），**不支持美股**
//! - 腾讯 K 线：A 股/H 股同上，美股 `usPDD.OQ`（要带交易所后缀）
//!
//! 这个模块是唯一允许出现这些前缀的地方。

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Region {
    Sh,
    Sz,
    Hk,
    Us,
}

impl Region {
    pub fn tag(self) -> &'static str {
        match self {
            Region::Sh => "SH",
            Region::Sz => "SZ",
            Region::Hk => "HK",
            Region::Us => "US",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct Sym {
    pub code: String,
    pub region: Region,
    /// 只对美股有意义：`NYSE` / `NASDAQ`。决定腾讯 K 线的 `.N` / `.OQ` 后缀。
    pub exchange: Option<String>,
}

impl Sym {
    /// 解析 `sz000651` / `sh600519` / `hk00700` / `usPDD`。
    pub fn parse(token: &str) -> Option<Sym> {
        let t = token.trim();
        if t.len() < 3 {
            return None;
        }
        let (head, rest) = t.split_at(2);
        let region = match head.to_ascii_lowercase().as_str() {
            "sh" => Region::Sh,
            "sz" => Region::Sz,
            "hk" => Region::Hk,
            "us" => Region::Us,
            _ => return None,
        };
        let code = rest.trim();
        if code.is_empty() {
            return None;
        }
        Some(Sym {
            code: code.to_string(),
            region,
            exchange: None,
        })
    }

    pub fn with_exchange(mut self, exchange: Option<&str>) -> Self {
        self.exchange = exchange
            .map(|s| s.trim().to_uppercase())
            .filter(|s| !s.is_empty());
        self
    }

    /// 身份键：**不含交易所后缀**，`usPDD` 与带 `NYSE` 的同一只票是同一个键。
    pub fn key(&self) -> String {
        format!("{}:{}", self.region.tag(), self.code)
    }

    /// 新浪报价线格式。
    pub fn sina(&self) -> String {
        match self.region {
            Region::Sh | Region::Sz => format!("{}{}", self.region.tag().to_lowercase(), self.code),
            Region::Hk => format!("rt_hk{}", self.code),
            Region::Us => format!("gb_{}", self.code.to_lowercase()),
        }
    }

    /// 腾讯报价线格式：不支持美股（`qt.gtimg.cn` 对美股回 `v_pv_none_match`）。
    pub fn tencent(&self) -> Option<String> {
        match self.region {
            Region::Sh | Region::Sz => {
                Some(format!("{}{}", self.region.tag().to_lowercase(), self.code))
            }
            Region::Hk => Some(format!("hk{}", self.code)),
            Region::Us => None,
        }
    }

    /// 腾讯 K 线线格式：**支持美股**，但必须带交易所后缀。
    pub fn tencent_kline(&self) -> String {
        match self.region {
            Region::Sh | Region::Sz => format!("{}{}", self.region.tag().to_lowercase(), self.code),
            Region::Hk => format!("hk{}", self.code),
            Region::Us => format!(
                "us{}{}",
                self.code.to_uppercase(),
                us_suffix(self.exchange.as_deref())
            ),
        }
    }

    /// 腾讯返回的 key 是 `v_sz000651` / `v_hk00700`（**没有** `rt_` 前缀）。
    pub fn from_tencent_key(key: &str) -> Option<Sym> {
        let lower = key.to_ascii_lowercase();
        if let Some(rest) = lower.strip_prefix("hk") {
            return Some(Sym {
                code: rest.to_string(),
                region: Region::Hk,
                exchange: None,
            });
        }
        if lower.starts_with("sh") || lower.starts_with("sz") {
            return Sym::from_sina_key(&lower);
        }
        None
    }

    /// 从新浪返回的 key（`sz000651` / `rt_hk00700` / `gb_pdd`）反解。
    pub fn from_sina_key(key: &str) -> Option<Sym> {
        let lower = key.to_ascii_lowercase();
        if let Some(rest) = lower.strip_prefix("rt_hk") {
            return Some(Sym {
                code: rest.to_string(),
                region: Region::Hk,
                exchange: None,
            });
        }
        if let Some(rest) = lower.strip_prefix("gb_") {
            return Some(Sym {
                code: rest.to_uppercase(),
                region: Region::Us,
                exchange: None,
            });
        }
        for (prefix, region) in [("sh", Region::Sh), ("sz", Region::Sz)] {
            if let Some(rest) = lower.strip_prefix(prefix) {
                return Some(Sym {
                    code: rest.to_string(),
                    region,
                    exchange: None,
                });
            }
        }
        None
    }
}

fn us_suffix(exchange: Option<&str>) -> &'static str {
    match exchange.map(|s| s.trim().to_uppercase()).as_deref() {
        Some("NYSE") => ".N",
        _ => ".OQ",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_tokens() {
        let s = Sym::parse("sz000651").unwrap();
        assert_eq!(s.code, "000651");
        assert_eq!(s.region, Region::Sz);
        assert_eq!(s.sina(), "sz000651");
        assert_eq!(s.tencent().as_deref(), Some("sz000651"));

        let hk = Sym::parse("HK00700").unwrap();
        assert_eq!(hk.region, Region::Hk);
        assert_eq!(hk.sina(), "rt_hk00700");
        assert_eq!(hk.tencent().as_deref(), Some("hk00700"));

        let us = Sym::parse("usPDD").unwrap();
        assert_eq!(us.region, Region::Us);
        assert_eq!(us.sina(), "gb_pdd");
        assert_eq!(us.tencent(), None);
    }

    #[test]
    fn us_kline_wire_carries_exchange_suffix() {
        let us = Sym::parse("usPDD").unwrap();
        // 默认 NASDAQ（.OQ），与 Android 侧 usSuffix 一致
        assert_eq!(us.tencent_kline(), "usPDD.OQ");
        assert_eq!(
            us.clone().with_exchange(Some("NYSE")).tencent_kline(),
            "usPDD.N"
        );
        assert_eq!(us.with_exchange(Some("nasdaq")).tencent_kline(), "usPDD.OQ");
    }

    #[test]
    fn rejects_junk() {
        assert!(Sym::parse("").is_none());
        assert!(Sym::parse("sz").is_none());
        assert!(Sym::parse("xx000001").is_none());
    }

    #[test]
    fn round_trips_tencent_keys() {
        assert_eq!(Sym::from_tencent_key("sz000651").unwrap().key(), "SZ:000651");
        assert_eq!(Sym::from_tencent_key("hk00700").unwrap().key(), "HK:00700");
        assert!(Sym::from_tencent_key("usPDD").is_none());
    }

    #[test]
    fn round_trips_sina_keys() {
        assert_eq!(Sym::from_sina_key("sz000651").unwrap().key(), "SZ:000651");
        assert_eq!(Sym::from_sina_key("rt_hk00700").unwrap().key(), "HK:00700");
        assert_eq!(Sym::from_sina_key("gb_pdd").unwrap().key(), "US:PDD");
        assert!(Sym::from_sina_key("pv_none_match").is_none());
    }
}
