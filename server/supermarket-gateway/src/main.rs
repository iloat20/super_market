//! 行情网关入口。
//!
//! ```text
//! GET /healthz                       → 各上游的成功/失败计数
//! GET /v1/quote?codes=sz000651,hk00700,usPDD
//! GET /v1/kline?code=sz000651&period=day&n=240
//! GET /v1/stream?codes=sz000651      → SSE，只推有变化的标的
//! ```
//!
//! 所有端点都**不阻塞在一个上游上**：`Service` 内部按「新浪 → 腾讯」的顺序对每个标的
//! 单独 failover，全部失败才报错（过期缓存可用时会顶上并标注）。

mod hub;
mod model;
mod service;
mod sources;
mod symbol;
mod timeutil;

use axum::{
    extract::{Query, State},
    http::StatusCode,
    response::{
        sse::{Event, KeepAlive, Sse},
        IntoResponse, Response,
    },
    routing::get,
    Json, Router,
};
use futures::StreamExt;
use hub::Hub;
use serde::Deserialize;
use service::Service;
use sources::{sina::SinaSource, tencent::TencentSource, QuoteSource};
use std::collections::HashSet;
use std::convert::Infallible;
use std::sync::Arc;
use std::time::Duration;
use symbol::Sym;
use tokio_stream::wrappers::BroadcastStream;

#[derive(Clone)]
struct App {
    service: Arc<Service>,
    hub: Arc<Hub>,
}

fn env_ms(key: &str, default_ms: u64) -> Duration {
    Duration::from_millis(
        std::env::var(key)
            .ok()
            .and_then(|v| v.parse::<u64>().ok())
            .filter(|v| *v > 0)
            .unwrap_or(default_ms),
    )
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "supermarket_gateway=info".into()),
        )
        .init();

    let bind = std::env::var("BIND").unwrap_or_else(|_| "127.0.0.1:8787".to_string());
    let poll = env_ms("POLL_MS", 3_000);
    let quote_ttl = env_ms("QUOTE_TTL_MS", 2_500);
    // K 线变更慢，缓存可以长一点；但也不能长到跨过一个收盘。
    let kline_ttl = env_ms("KLINE_TTL_MS", 5_000);

    let client = reqwest::Client::builder()
        .pool_max_idle_per_host(4)
        .timeout(Duration::from_millis(5_000))
        .build()?;

    // `SOURCES=sina,tencent` 可以裁掉某一家：排障时用，默认两家都在、新浪优先。
    let enabled: Vec<String> = std::env::var("SOURCES")
        .unwrap_or_else(|_| "sina,tencent".into())
        .split(',')
        .map(|s| s.trim().to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .collect();
    let mut sources: Vec<Arc<dyn QuoteSource>> = Vec::new();
    if enabled.iter().any(|s| s == "sina") {
        sources.push(Arc::new(SinaSource::new(client.clone())));
    }
    if enabled.iter().any(|s| s == "tencent") {
        sources.push(Arc::new(TencentSource::new(client.clone())));
    }
    if sources.is_empty() {
        return Err("SOURCES selected no upstream (expected sina and/or tencent)".into());
    }
    let service = Arc::new(Service::new(client, sources, quote_ttl, kline_ttl));
    let hub = Arc::new(Hub::new(256));

    tokio::spawn({
        let hub = hub.clone();
        let service = service.clone();
        async move { hub.run(service, poll).await }
    });

    let app = App { service, hub };
    let router = Router::new()
        .route("/healthz", get(healthz))
        .route("/v1/quote", get(quote))
        .route("/v1/kline", get(kline))
        .route("/v1/stream", get(stream))
        .with_state(app);

    let listener = tokio::net::TcpListener::bind(&bind).await?;
    tracing::info!("listening on http://{bind} (poll={poll:?})");
    axum::serve(listener, router).await?;
    Ok(())
}

async fn healthz(State(app): State<App>) -> Json<serde_json::Value> {
    Json(serde_json::json!({
        "ok": true,
        "watched": app.hub.watched_count().await,
        "sources": app.service.metrics_json().await,
        "ts": service::now_millis(),
    }))
}

fn parse_codes(raw: &str) -> Result<Vec<Sym>, String> {
    let mut out = Vec::new();
    let mut bad = Vec::new();
    for token in raw.split(',').map(|s| s.trim()).filter(|s| !s.is_empty()) {
        match Sym::parse(token) {
            Some(s) => out.push(s),
            None => bad.push(token.to_string()),
        }
    }
    if !bad.is_empty() {
        return Err(format!("bad code(s): {}", bad.join(",")));
    }
    if out.len() > 200 {
        return Err("at most 200 codes per request".into());
    }
    Ok(out)
}

#[derive(Deserialize)]
struct QuoteQuery {
    codes: String,
}

async fn quote(State(app): State<App>, Query(q): Query<QuoteQuery>) -> Response {
    let syms = match parse_codes(&q.codes) {
        Ok(s) if !s.is_empty() => s,
        Ok(_) => return (StatusCode::BAD_REQUEST, "codes is empty").into_response(),
        Err(e) => return (StatusCode::BAD_REQUEST, e).into_response(),
    };
    let (quotes, errors) = app.service.quotes(&syms).await;
    let status = if quotes.is_empty() {
        StatusCode::BAD_GATEWAY
    } else {
        StatusCode::OK
    };
    (
        status,
        Json(serde_json::json!({ "quotes": quotes, "errors": errors })),
    )
        .into_response()
}

#[derive(Deserialize)]
struct KlineQuery {
    code: String,
    period: Option<String>,
    n: Option<usize>,
    /// 只对美股有效：`NYSE` 会让腾讯 K 线用 `.N` 后缀，缺省按 NASDAQ `.OQ`。
    exchange: Option<String>,
}

async fn kline(State(app): State<App>, Query(q): Query<KlineQuery>) -> Response {
    let sym = match Sym::parse(&q.code) {
        Some(s) => s.with_exchange(q.exchange.as_deref()),
        None => return (StatusCode::BAD_REQUEST, "bad code").into_response(),
    };
    let period = q.period.unwrap_or_else(|| "day".into());
    let n = q.n.unwrap_or(240).clamp(1, 640);
    match app.service.kline(&sym, &period, n).await {
        Ok(k) => Json(k).into_response(),
        Err(errors) => (
            StatusCode::BAD_GATEWAY,
            Json(serde_json::json!({ "error": "all sources failed", "details": errors })),
        )
            .into_response(),
    }
}

#[derive(Deserialize)]
struct StreamQuery {
    codes: String,
}

async fn stream(State(app): State<App>, Query(q): Query<StreamQuery>) -> Response {
    let syms = match parse_codes(&q.codes) {
        Ok(s) if !s.is_empty() => s,
        Ok(_) => return (StatusCode::BAD_REQUEST, "codes is empty").into_response(),
        Err(e) => return (StatusCode::BAD_REQUEST, e).into_response(),
    };
    app.hub.watch(&syms).await;

    let wanted: HashSet<String> = syms.iter().map(|s| s.key()).collect();

    // 首帧给一份当前快照：否则客户端要等到下一轮 tick 才有数据，白屏 3 秒。
    let snapshot = {
        let service = app.service.clone();
        let syms = syms.clone();
        futures::stream::once(async move { service.quotes(&syms).await })
            .filter_map(|(quotes, _)| async move { sse_event(quotes) })
    };

    let rx = app.hub.subscribe();
    let wanted_for_live = wanted.clone();
    let live = BroadcastStream::new(rx).filter_map(move |msg| {
        let wanted = wanted_for_live.clone();
        async move {
            let quotes = msg.ok()?;
            let filtered: Vec<model::Quote> = quotes
                .iter()
                .filter(|q| wanted.contains(&format!("{}:{}", q.region, q.code)))
                .cloned()
                .collect();
            if filtered.is_empty() {
                None
            } else {
                sse_event(filtered)
            }
        }
    });

    Sse::new(snapshot.chain(live))
        .keep_alive(KeepAlive::new().interval(Duration::from_secs(15)))
        .into_response()
}

fn sse_event(quotes: Vec<model::Quote>) -> Option<Result<Event, Infallible>> {
    if quotes.is_empty() {
        return None;
    }
    Event::default().event("quotes").json_data(quotes).ok().map(Ok)
}
