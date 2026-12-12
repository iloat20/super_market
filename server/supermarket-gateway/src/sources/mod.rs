//! 上游适配层：两边**只负责把报文翻译成 [`crate::model`]**，不做缓存、不做重试、
//! 不做调度。失败一律返回 `Err(String)`，由 [`crate::service`] 决定要不要换源。

pub mod sina;
pub mod tencent;

use crate::model::{Candle, Quote};
use crate::symbol::Sym;
use futures::future::BoxFuture;
use std::time::Duration;

pub type SourceResult<T> = Result<T, String>;

/// 一家上游。
///
/// 用 `BoxFuture` 而不是 `async_trait`：少一个依赖，而且这些实现都不含借用生命
/// 周期之外的状态，手写返回类型更清楚。
pub trait QuoteSource: Send + Sync {
    fn name(&self) -> &'static str;

    /// 这家上游能不能报这个标的。腾讯报价不支持美股，靠它把请求分给新浪。
    fn supports(&self, sym: &Sym) -> bool;

    /// K 线的覆盖面**和报价不一样**：新浪 K 线只有沪深，腾讯 K 线连美股都给。
    /// 默认与报价一致，两家各自覆盖。
    fn supports_kline(&self, sym: &Sym) -> bool {
        self.supports(sym)
    }

    fn quotes<'a>(&'a self, syms: &'a [Sym]) -> BoxFuture<'a, SourceResult<Vec<Quote>>>;

    /// `period`：`day` / `week` / `month` / `1m` / `5m` / `15m` / `30m` / `60m`
    fn kline<'a>(
        &'a self,
        sym: &'a Sym,
        period: &'a str,
        n: usize,
    ) -> BoxFuture<'a, SourceResult<Vec<Candle>>>;
}

/// 带 `Referer` 的 GET，可选 GBK 解码。
///
/// 新浪的 A 股/港股报文是 **GBK**：按 UTF-8 解会把「格力电器」解成替换符，
/// 名字就废了。这里用 `encoding_rs` 显式转码，而不是让 reqwest 猜。
pub async fn http_text(
    client: &reqwest::Client,
    url: &str,
    referer: &str,
    gbk: bool,
) -> SourceResult<String> {
    let resp = client
        .get(url)
        .header(reqwest::header::REFERER, referer)
        .header(
            reqwest::header::USER_AGENT,
            "Mozilla/5.0 (Linux; Android 14) supermarket-gateway/0.1",
        )
        .timeout(Duration::from_millis(4_000))
        .send()
        .await
        .map_err(|e| format!("request failed: {e}"))?;

    if !resp.status().is_success() {
        return Err(format!("http {}", resp.status().as_u16()));
    }
    let bytes = resp
        .bytes()
        .await
        .map_err(|e| format!("body failed: {e}"))?;
    if bytes.is_empty() {
        return Err("empty body".into());
    }

    if gbk {
        let (text, _, had_errors) = encoding_rs::GBK.decode(&bytes);
        if had_errors {
            // 不是致命：GBK 里偶有非法字节，替换符比整批丢弃好，但要说出来。
            tracing::debug!("gbk decode had errors");
        }
        Ok(text.into_owned())
    } else {
        Ok(String::from_utf8_lossy(&bytes).into_owned())
    }
}

/// 上游报价的通用清洗：丢掉非有限数、丢掉 0 价（停牌/退市不该覆盖上一笔）。
pub fn sanitize(mut quotes: Vec<Quote>) -> Vec<Quote> {
    quotes.retain(|q| q.is_finite() && q.price > 0.0);
    quotes
}
