//! 缓存 + 双源 failover。
//!
//! 设计口径：
//! - **缓存是给轮询做缓冲的**，不是「数据源」。TTL 内直接返回，过期的旧值在全部上游都
//!   失败时仍然可用（stale-on-error），只是会带上 `stale` 标记，客户端可以据此把卡片置灰。
//! - **failover 按标的而不是按请求**：新浪挂了不影响腾讯能报的那部分，美股没有腾讯兜底，
//!   就只剩新浪一条路——这时失败就是真失败，要报出来，不能拿旧值假装成功。

use crate::model::{Kline, Quote};
use crate::sources::QuoteSource;
use crate::symbol::Sym;
use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::RwLock;

#[derive(Debug, Clone, Default)]
pub struct SourceMetric {
    pub ok: u64,
    pub fail: u64,
    pub last_error: Option<String>,
    pub last_ok_ms: Option<i64>,
}

impl SourceMetric {
    fn snapshot(&self) -> serde_json::Value {
        serde_json::json!({
            "ok": self.ok,
            "fail": self.fail,
            "lastError": self.last_error,
            "lastOkAt": self.last_ok_ms,
        })
    }
}

pub struct Service {
    /// 顺序即优先级：新浪在前，腾讯兜底。
    sources: Vec<Arc<dyn QuoteSource>>,
    quote_cache: RwLock<HashMap<String, (Instant, Arc<Quote>)>>,
    kline_cache: RwLock<HashMap<String, (Instant, Kline)>>,
    quote_ttl: Duration,
    kline_ttl: Duration,
    metrics: RwLock<HashMap<&'static str, SourceMetric>>,
}

impl Service {
    pub fn new(
        _client: reqwest::Client,
        sources: Vec<Arc<dyn QuoteSource>>,
        quote_ttl: Duration,
        kline_ttl: Duration,
    ) -> Self {
        Self {
            sources,
            quote_cache: RwLock::new(HashMap::new()),
            kline_cache: RwLock::new(HashMap::new()),
            quote_ttl,
            kline_ttl,
            metrics: RwLock::new(HashMap::new()),
        }
    }

    pub async fn metrics_json(&self) -> serde_json::Value {
        let m = self.metrics.read().await;
        let mut out = serde_json::Map::new();
        for (k, v) in m.iter() {
            out.insert((*k).to_string(), v.snapshot());
        }
        serde_json::Value::Object(out)
    }

    async fn record(&self, source: &'static str, err: Option<String>) {
        let mut m = self.metrics.write().await;
        let entry = m.entry(source).or_default();
        match err {
            None => {
                entry.ok += 1;
                entry.last_ok_ms = Some(now_millis());
            }
            Some(e) => {
                entry.fail += 1;
                entry.last_error = Some(e);
            }
        }
    }

    /// 取一批行情。返回 `(按请求顺序的行情, 错误说明)`。
    ///
    /// - 缓存命中且未过期：不碰上游。
    /// - 缓存过期但上游全挂：返回旧值（`stale` 由调用方从 `ts` 判断），并附错误。
    pub async fn quotes(&self, syms: &[Sym]) -> (Vec<Quote>, Vec<String>) {
        let mut order: Vec<Sym> = Vec::with_capacity(syms.len());
        let mut seen = std::collections::HashSet::new();
        for s in syms {
            if seen.insert(s.key()) {
                order.push(s.clone());
            }
        }

        let now = Instant::now();
        let mut resolved: HashMap<String, Quote> = HashMap::new();
        let mut stale: HashMap<String, Quote> = HashMap::new();
        let mut want: Vec<Sym> = Vec::new();

        {
            let cache = self.quote_cache.read().await;
            for s in &order {
                match cache.get(&s.key()) {
                    Some((at, q)) if now.duration_since(*at) < self.quote_ttl => {
                        resolved.insert(s.key(), (**q).clone());
                    }
                    Some((_, q)) => {
                        stale.insert(s.key(), (**q).clone());
                        want.push(s.clone());
                    }
                    None => want.push(s.clone()),
                }
            }
        }

        let mut errors = Vec::new();
        for src in &self.sources {
            if want.is_empty() {
                break;
            }
            let batch: Vec<Sym> = want.iter().filter(|s| src.supports(s)).cloned().collect();
            if batch.is_empty() {
                continue;
            }
            match src.quotes(&batch).await {
                Ok(fetched) => {
                    self.record(src.name(), None).await;
                    let mut cache = self.quote_cache.write().await;
                    for q in fetched {
                        let key = format!("{}:{}", q.region, q.code);
                        cache.insert(key.clone(), (Instant::now(), Arc::new(q.clone())));
                        resolved.insert(key, q);
                    }
                    want.retain(|s| !resolved.contains_key(&s.key()));
                }
                Err(e) => {
                    self.record(src.name(), Some(e.clone())).await;
                    errors.push(format!("{}: {e}", src.name()));
                }
            }
        }

        // 全部上游都没救回来的，用过期值顶上，但要让调用方知道。
        for s in &want {
            if let Some(q) = stale.get(&s.key()) {
                errors.push(format!("{}: serving stale quote", s.key()));
                resolved.insert(s.key(), q.clone());
            } else {
                errors.push(format!("{}: no quote from any source", s.key()));
            }
        }

        let out = order
            .iter()
            .filter_map(|s| resolved.get(&s.key()).cloned())
            .collect();
        (out, errors)
    }

    pub async fn kline(
        &self,
        sym: &Sym,
        period: &str,
        n: usize,
    ) -> Result<Kline, Vec<String>> {
        let key = format!(
            "{}:{}:{}:{}",
            sym.key(),
            sym.exchange.as_deref().unwrap_or(""),
            period,
            n
        );
        if let Some((at, k)) = self.kline_cache.read().await.get(&key) {
            if at.elapsed() < self.kline_ttl {
                return Ok(k.clone());
            }
        }

        let mut errors = Vec::new();
        for src in &self.sources {
            if !src.supports_kline(sym) {
                continue;
            }
            match src.kline(sym, period, n).await {
                Ok(candles) if !candles.is_empty() => {
                    self.record(src.name(), None).await;
                    let k = Kline {
                        code: sym.code.clone(),
                        period: period.to_string(),
                        candles,
                        source: src.name().to_string(),
                    };
                    self.kline_cache
                        .write()
                        .await
                        .insert(key, (Instant::now(), k.clone()));
                    return Ok(k);
                }
                Ok(_) => {
                    let e = "empty kline".to_string();
                    self.record(src.name(), Some(e.clone())).await;
                    errors.push(format!("{}: {e}", src.name()));
                }
                Err(e) => {
                    self.record(src.name(), Some(e.clone())).await;
                    errors.push(format!("{}: {e}", src.name()));
                }
            }
        }
        Err(errors)
    }
}

pub fn now_millis() -> i64 {
    use std::time::{SystemTime, UNIX_EPOCH};
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sources::SourceResult;
    use futures::future::BoxFuture;
    use std::sync::atomic::{AtomicUsize, Ordering};

    struct Fake {
        name: &'static str,
        us: bool,
        fail: bool,
        calls: Arc<AtomicUsize>,
        price: f64,
    }

    impl QuoteSource for Fake {
        fn name(&self) -> &'static str {
            self.name
        }
        fn supports(&self, s: &Sym) -> bool {
            self.us || s.tencent().is_some()
        }
        fn quotes<'a>(&'a self, syms: &'a [Sym]) -> BoxFuture<'a, SourceResult<Vec<Quote>>> {
            self.calls.fetch_add(1, Ordering::SeqCst);
            let fail = self.fail;
            let price = self.price;
            let src = self.name;
            Box::pin(async move {
                if fail {
                    return Err("boom".into());
                }
                Ok(syms
                    .iter()
                    .map(|s| Quote {
                        code: s.code.clone(),
                        region: s.region.tag().to_string(),
                        name: Some("x".into()),
                        price,
                        prev_close: 10.0,
                        open: 10.0,
                        high: 11.0,
                        low: 9.0,
                        volume: 100.0,
                        turnover: 1000.0,
                        change: price - 10.0,
                        change_pct: 0.0,
                        ts_millis: 1,
                        source: src.into(),
                    })
                    .collect())
            })
        }
        fn kline<'a>(
            &'a self,
            _sym: &'a Sym,
            _period: &'a str,
            _n: usize,
        ) -> BoxFuture<'a, SourceResult<Vec<Candle>>> {
            let fail = self.fail;
            Box::pin(async move {
                if fail {
                    return Err("boom".into());
                }
                Ok(vec![Candle {
                    t: "2026-12-11".into(),
                    open: 1.0,
                    high: 2.0,
                    low: 0.5,
                    close: 1.5,
                    volume: 9.0,
                }])
            })
        }
    }

    fn client() -> reqwest::Client {
        reqwest::Client::new()
    }

    fn sym() -> Sym {
        Sym::parse("sz000651").unwrap()
    }

    fn us_sym() -> Sym {
        Sym::parse("usPDD").unwrap()
    }

    #[tokio::test]
    async fn caches_within_ttl() {
        let calls = Arc::new(AtomicUsize::new(0));
        let s = Arc::new(Service::new(
            client(),
            vec![Arc::new(Fake {
                name: "primary",
                us: true,
                fail: false,
                calls: calls.clone(),
                price: 11.0,
            })],
            Duration::from_secs(60),
            Duration::from_secs(60),
        ));
        let (a, _) = s.quotes(&[sym()]).await;
        let (b, _) = s.quotes(&[sym()]).await;
        assert_eq!(a.len(), 1);
        assert_eq!(b.len(), 1);
        assert_eq!(calls.load(Ordering::SeqCst), 1, "第二次必须命中缓存");
    }

    #[tokio::test]
    async fn fails_over_to_secondary() {
        let bad = Arc::new(AtomicUsize::new(0));
        let good = Arc::new(AtomicUsize::new(0));
        let s = Service::new(
            client(),
            vec![
                Arc::new(Fake {
                    name: "primary",
                    us: true,
                    fail: true,
                    calls: bad.clone(),
                    price: 1.0,
                }),
                Arc::new(Fake {
                    name: "secondary",
                    us: true,
                    fail: false,
                    calls: good.clone(),
                    price: 12.0,
                }),
            ],
            Duration::from_secs(60),
            Duration::from_secs(60),
        );
        let (q, errs) = s.quotes(&[sym()]).await;
        assert_eq!(q.len(), 1);
        assert_eq!(q[0].source, "secondary");
        assert!((q[0].price - 12.0).abs() < 1e-9);
        assert!(errs.iter().any(|e| e.contains("primary")));
        assert_eq!(bad.load(Ordering::SeqCst), 1);
        assert_eq!(good.load(Ordering::SeqCst), 1);
    }

    #[tokio::test]
    async fn us_skips_tencent_like_source() {
        let us_calls = Arc::new(AtomicUsize::new(0));
        let strict = Arc::new(AtomicUsize::new(0));
        let s = Service::new(
            client(),
            vec![
                // 不支持美股的上游：不应被调用
                Arc::new(Fake {
                    name: "tencent",
                    us: false,
                    fail: false,
                    calls: strict.clone(),
                    price: 1.0,
                }),
                Arc::new(Fake {
                    name: "sina",
                    us: true,
                    fail: false,
                    calls: us_calls.clone(),
                    price: 110.0,
                }),
            ],
            Duration::from_secs(60),
            Duration::from_secs(60),
        );
        let (q, _) = s.quotes(&[us_sym()]).await;
        assert_eq!(q.len(), 1);
        assert_eq!(q[0].source, "sina");
        assert_eq!(strict.load(Ordering::SeqCst), 0);
    }

    #[tokio::test]
    async fn all_sources_down_uses_stale() {
        struct Flaky {
            fail: std::sync::atomic::AtomicBool,
        }
        impl QuoteSource for Flaky {
            fn name(&self) -> &'static str {
                "flaky"
            }
            fn supports(&self, _s: &Sym) -> bool {
                true
            }
            fn quotes<'a>(&'a self, syms: &'a [Sym]) -> BoxFuture<'a, SourceResult<Vec<Quote>>> {
                let fail = self.fail.load(Ordering::SeqCst);
                Box::pin(async move {
                    if fail {
                        return Err("down".into());
                    }
                    Ok(syms
                        .iter()
                        .map(|s| Quote {
                            code: s.code.clone(),
                            region: s.region.tag().to_string(),
                            name: None,
                            price: 5.0,
                            prev_close: 5.0,
                            open: 5.0,
                            high: 5.0,
                            low: 5.0,
                            volume: 1.0,
                            turnover: 1.0,
                            change: 0.0,
                            change_pct: 0.0,
                            ts_millis: 1,
                            source: "flaky".into(),
                        })
                        .collect())
                })
            }
            fn kline<'a>(
                &'a self,
                _s: &'a Sym,
                _p: &'a str,
                _n: usize,
            ) -> BoxFuture<'a, SourceResult<Vec<Candle>>> {
                Box::pin(async { Ok(vec![]) })
            }
        }

        let flaky = Arc::new(Flaky {
            fail: std::sync::atomic::AtomicBool::new(false),
        });
        let s = Service::new(
            client(),
            vec![flaky.clone()],
            Duration::from_millis(1),
            Duration::from_millis(1),
        );
        let (q, _) = s.quotes(&[sym()]).await;
        assert_eq!(q.len(), 1);

        flaky.fail.store(true, Ordering::SeqCst);
        tokio::time::sleep(Duration::from_millis(5)).await;
        let (q2, errs) = s.quotes(&[sym()]).await;
        assert_eq!(q2.len(), 1, "过期值要顶上");
        assert!(errs.iter().any(|e| e.contains("stale")));
    }

    #[tokio::test]
    async fn kline_falls_through_to_next_source() {
        let s = Service::new(
            client(),
            vec![
                Arc::new(Fake {
                    name: "bad",
                    us: true,
                    fail: true,
                    calls: Arc::new(AtomicUsize::new(0)),
                    price: 1.0,
                }),
                Arc::new(Fake {
                    name: "good",
                    us: true,
                    fail: false,
                    calls: Arc::new(AtomicUsize::new(0)),
                    price: 1.0,
                }),
            ],
            Duration::from_secs(60),
            Duration::from_secs(60),
        );
        let k = s.kline(&sym(), "day", 240).await.unwrap();
        assert_eq!(k.source, "good");
        assert_eq!(k.candles.len(), 1);
    }
}
