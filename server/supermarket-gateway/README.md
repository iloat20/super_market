# supermarket-gateway

把新浪、腾讯两套行情上游收敛成一套 JSON 的后端。**不是**为了替代 App 直连——
它是给「多端共用一份行情」「上游限频/挂掉时要兜底」「不想让每台设备各拉一遍」
这些场景准备的。App 里的 `SinaSource` / `TencentSource` 一行都没动。

## 端点

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/healthz` | 各上游成功/失败计数、最后错误、当前订阅数 |
| GET | `/v1/quote?codes=sz000651,hk00700,usPDD` | 批量报价，扇出 + TTL 缓存 + 逐标的 failover |
| GET | `/v1/kline?code=sz000651&period=day&n=240` | 日/周/月/1m/5m K 线；美股可加 `&exchange=NYSE` |
| GET | `/v1/stream?codes=sz000651,hk00700` | SSE，3 秒一轮，**只推有变化的标的** |

代码用 Android 侧的写法：`sh600519` / `sz000651` / `hk00700` / `usPDD`。
返回体不带市场前缀（`code` + `region`），与 `supermarket-native` 的 `Quote` 同名同义。

```json
{"quotes":[{"code":"000651","region":"SZ","name":"格力电器","price":39.75,
"prevClose":39.16,"open":39.08,"high":40.0,"low":39.05,"volume":70526752,
"turnover":2799343286.59,"change":0.59,"changePercent":1.5066,
"tsMillis":1796977785000,"source":"sina"}],"errors":[]}
```

## 配置（环境变量）

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `BIND` | `127.0.0.1:8787` | 监听地址，对局域网开就写 `0.0.0.0:8787` |
| `POLL_MS` | `3000` | 推送轮询间隔 |
| `QUOTE_TTL_MS` | `2500` | 报价缓存 TTL，**必须小于 POLL_MS**，否则推送永远看不到变化 |
| `KLINE_TTL_MS` | `5000` | K 线缓存 TTL |
| `SOURCES` | `sina,tencent` | 排障用：`SOURCES=tencent` 可以只留一家验证兜底 |
| `RUST_LOG` | `supermarket_gateway=info` | 日志级别 |

```bash
cargo build --release
BIND=0.0.0.0:8787 ./target/release/supermarket-gateway
```

## 设计口径

- **按标的 failover，不按请求**：新浪挂了不影响腾讯能报的那部分；美股没有腾讯兜底，
  失败就报失败，不拿旧值假装成功。
- **缓存兜底带标记**：TTL 过了、上游全挂，返回旧值并在 `errors` 里写明 `serving stale quote`。
- **单位在解析层就统一**：A 股「手」→ 股（×100）、腾讯「万元」→ 元（×1e4）、
  腾讯分时的**累计手**差分成分分钟增量。上层拿到的永远是股和元。
- **时区不引 tzdb**：上游给的都是北京时间钟面，直接按 +08:00 折算成 epoch 毫秒。
- **GBK 显式转码**：新浪和腾讯报价都是 GBK，按 UTF-8 解会把「格力电器」解成替换符。

## 上游事实（实测，2026-12）

- 新浪报价 `hq.sinajs.cn` 必须带 `Referer: https://finance.sina.com.cn`，否则 403。
- 新浪 K 线 `CN_MarketDataService.getKLineData` **只覆盖沪深**：`symbol=rt_hk00700` 回 `null`。
  `scale` 是分钟数，日线 = 240。
- 腾讯报价 `qt.gtimg.cn` 不支持美股（`v_pv_none_match`）；港股是 `hk00700`（**没有** `rt_` 前缀）。
- 腾讯 K 线 `web.ifzq.gtimg.cn` 支持全市场，美股要写 `usPDD.OQ`（NASDAQ）/ `usPDD.N`（NYSE），
  日 K 数组顺序是 **`[日期, 开, 收, 高, 低, 量]`**（O-C-H-L，不是 OHLC）。
- 腾讯分时 `data.<code>.data.data` 是 `"09:30 39.75 累计手 累计额"`，量必须差分。

> 注：`web.ifzq.gtimg.cn` 在部分机房 IP 上会被腾讯 WAF 拦成 501（本仓库的云主机就是如此），
> 手机/家宽正常。所以在这类机器上只有报价能跑通，K 线会退回「全部上游失败」。

## 验证记录

- `cargo test`：32 条，覆盖三个市场的报价字段表、裸数组/三层嵌套 K 线、分时差分、
  缓存命中、failover、美股跳过腾讯、全挂用旧值、SSE 只在变化时推送。
- 实跑（云主机，2026-12-12）：A 股/港股/美股三地报价同源同日返回；`SOURCES=tencent`
  只留腾讯时，000651 量 70,526,800 股、额 2,799,340,000 元，与新浪 70,526,752 股 /
  2,799,343,286 元在「手」的取整误差内一致；美股正确报 `no quote from any source`。
