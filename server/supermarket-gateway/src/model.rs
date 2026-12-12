//! 线上格式：一份 JSON 给所有客户端，字段名与 `supermarket-native` 的 `Quote` 对齐。

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Quote {
    /// 不带市场前缀的代码：`000651` / `00700` / `PDD`
    pub code: String,
    /// `SH` / `SZ` / `HK` / `US`，与 Android 侧 `Region` 同名
    pub region: String,
    pub name: Option<String>,
    pub price: f64,
    pub prev_close: f64,
    pub open: f64,
    pub high: f64,
    pub low: f64,
    /// **股**，不是手
    pub volume: f64,
    /// 成交额，本币元
    pub turnover: f64,
    pub change: f64,
    #[serde(rename = "changePercent")]
    pub change_pct: f64,
    /// 行情时间（上游给的时间，不是服务器时间），epoch 毫秒
    pub ts_millis: i64,
    pub source: String,
}

impl Quote {
    /// 5 个价格字段全有限才算一条可用行情。
    pub fn is_finite(&self) -> bool {
        [self.price, self.prev_close, self.open, self.high, self.low]
            .iter()
            .all(|v| v.is_finite())
    }

    /// SSE 只在「价格或时间变了」时推送：涨跌幅、量都跟着它们走。
    pub fn materially_differs(&self, other: &Quote) -> bool {
        self.price != other.price
            || self.ts_millis != other.ts_millis
            || self.volume != other.volume
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Candle {
    /// 日线是 `2026-12-11`，分钟线是 `2026-12-11 10:45`
    pub t: String,
    #[serde(rename = "o")]
    pub open: f64,
    #[serde(rename = "h")]
    pub high: f64,
    #[serde(rename = "l")]
    pub low: f64,
    #[serde(rename = "c")]
    pub close: f64,
    #[serde(rename = "v")]
    pub volume: f64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Kline {
    pub code: String,
    pub period: String,
    pub candles: Vec<Candle>,
    pub source: String,
}
