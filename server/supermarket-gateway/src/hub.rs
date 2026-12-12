//! 推送：一个后台 tick 把「谁在看什么」拉一遍，只把**真的变了**的行情广播出去。
//!
//! 为什么是 SSE 而不是 WebSocket：客户端只需要单向推送，SSE 是纯 HTTP、能过代理、
//! 断线浏览器/OkHttp 自己会重连，服务端不需要心跳状态机。要反向控制再开一条 HTTP 就行。
//!
//! 订阅关系用 **(标的, 最后活跃时间)** 而不是引用计数：客户端断线时不一定有干净的
//! `Drop`（进程被杀、网络断），靠 120s 不活跃自然过期比泄漏一个计数器安全。

use crate::model::Quote;
use crate::service::Service;
use crate::symbol::Sym;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::{broadcast, Mutex};

/// 订阅超过这么久没续期就丢掉，不再为它轮询。
const WATCH_TTL: Duration = Duration::from_secs(120);

pub struct Hub {
    tx: broadcast::Sender<Arc<Vec<Quote>>>,
    watch: Mutex<HashMap<String, (Sym, Instant)>>,
    /// 上一轮广播出去的值，用来做「变了才推」的比较。
    last: Mutex<HashMap<String, Quote>>,
}

impl Hub {
    pub fn new(capacity: usize) -> Self {
        let (tx, _) = broadcast::channel(capacity.max(16));
        Self {
            tx,
            watch: Mutex::new(HashMap::new()),
            last: Mutex::new(HashMap::new()),
        }
    }

    pub fn subscribe(&self) -> broadcast::Receiver<Arc<Vec<Quote>>> {
        self.tx.subscribe()
    }

    /// 客户端每连一次（或每重连一次）就续期这批标的。
    pub async fn watch(&self, syms: &[Sym]) {
        let now = Instant::now();
        let mut w = self.watch.lock().await;
        for s in syms {
            w.insert(s.key(), (s.clone(), now));
        }
    }

    pub async fn watched_count(&self) -> usize {
        self.watch.lock().await.len()
    }

    /// 跑一轮：拉所有活跃订阅，比上一轮，推差异。返回本轮推出去的条数。
    pub async fn tick(&self, service: &Service) -> usize {
        let syms: Vec<Sym> = {
            let mut w = self.watch.lock().await;
            w.retain(|_, (_, at)| at.elapsed() < WATCH_TTL);
            let mut seen = HashSet::new();
            w.values()
                .filter(|(s, _)| seen.insert(s.key()))
                .map(|(s, _)| s.clone())
                .collect()
        };
        if syms.is_empty() {
            return 0;
        }

        let (quotes, errors) = service.quotes(&syms).await;
        for e in &errors {
            tracing::debug!("tick: {e}");
        }

        let mut changed = Vec::new();
        {
            let mut last = self.last.lock().await;
            for q in quotes {
                let key = format!("{}:{}", q.region, q.code);
                let is_new = match last.get(&key) {
                    Some(prev) => q.materially_differs(prev),
                    None => true,
                };
                if is_new {
                    last.insert(key, q.clone());
                    changed.push(q);
                }
            }
        }

        if changed.is_empty() {
            return 0;
        }
        let n = changed.len();
        // 没人订阅时 send 会失败，这不是错误：客户端刚好都走了。
        let _ = self.tx.send(Arc::new(changed));
        n
    }

    /// 后台循环。`interval` 是两轮之间「至少」隔多久，拉取耗时不计入。
    pub async fn run(self: Arc<Self>, service: Arc<Service>, poll: Duration) {
        let mut ticker = tokio::time::interval(poll);
        ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        loop {
            ticker.tick().await;
            let n = self.tick(&service).await;
            if n > 0 {
                tracing::debug!("pushed {n} quotes");
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::Candle;
    use crate::sources::{QuoteSource, SourceResult};
    use futures::future::BoxFuture;
    use std::sync::atomic::{AtomicU64, Ordering};

    struct Bump {
        price: AtomicU64,
    }

    impl QuoteSource for Bump {
        fn name(&self) -> &'static str {
            "bump"
        }
        fn supports(&self, _s: &Sym) -> bool {
            true
        }
        fn quotes<'a>(&'a self, syms: &'a [Sym]) -> BoxFuture<'a, SourceResult<Vec<Quote>>> {
            let p = self.price.load(Ordering::SeqCst) as f64 / 100.0;
            Box::pin(async move {
                Ok(syms
                    .iter()
                    .map(|s| Quote {
                        code: s.code.clone(),
                        region: s.region.tag().to_string(),
                        name: None,
                        price: p,
                        prev_close: p,
                        open: p,
                        high: p,
                        low: p,
                        volume: 1.0,
                        turnover: 1.0,
                        change: 0.0,
                        change_pct: 0.0,
                        ts_millis: 1,
                        source: "bump".into(),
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

    #[tokio::test]
    async fn pushes_only_on_change() {
        let src = Arc::new(Bump {
            price: AtomicU64::new(1000),
        });
        let svc = Arc::new(Service::new(
            reqwest::Client::new(),
            vec![src.clone()],
            Duration::from_millis(1),
            Duration::from_millis(1),
        ));
        let hub = Arc::new(Hub::new(8));
        let mut rx = hub.subscribe();
        hub.watch(&[Sym::parse("sz000651").unwrap()]).await;

        assert_eq!(hub.tick(&svc).await, 1, "首轮必推");
        tokio::time::sleep(Duration::from_millis(3)).await;
        assert_eq!(hub.tick(&svc).await, 0, "价格没变不推");

        src.price.store(1010, Ordering::SeqCst);
        tokio::time::sleep(Duration::from_millis(3)).await;
        assert_eq!(hub.tick(&svc).await, 1, "价格变了要推");
        // 第一轮已经推过 10.00，这一轮推的是 10.10，队列里排队的两条都要收掉。
        let first = rx.recv().await.unwrap();
        assert!((first[0].price - 10.00).abs() < 1e-9);
        let got = rx.recv().await.unwrap();
        assert!((got[0].price - 10.10).abs() < 1e-9);
    }

    #[tokio::test]
    async fn no_watchers_no_work() {
        let svc = Arc::new(Service::new(
            reqwest::Client::new(),
            vec![Arc::new(Bump {
                price: AtomicU64::new(1),
            })],
            Duration::from_secs(1),
            Duration::from_secs(1),
        ));
        let hub = Hub::new(8);
        assert_eq!(hub.tick(&svc).await, 0);
    }
}
