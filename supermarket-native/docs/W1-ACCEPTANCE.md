# W1 数据层 · 集成验收清单

> 四路子代理并行产出：解析 / 日历 / 网络存储 / 轮询。本清单是**收口标准**，
> 全绿才算 W1–W2 阶段过（G1 门）。对照 Flutter 版 `test/` 的语义，不求 1:1 case。

---

## G1 门：数据层通过条件

| # | 验收项 | 通过标准 | 状态 |
| --- | --- | --- | --- |
| G1.1 | 全量编译 | `:app:assembleDebug` 绿 | ✅ |
| G1.2 | 全量单测 | `:app:testDebugUnitTest` 绿，0 failed | ✅ 197 条 |
| G1.3 | 协议解析 | 三源表驱动测试全过（沪 34/深 33、腾讯 29 空位、港美分支、单位换算、脏值） | ✅ |
| G1.4 | 三源同刻 diff=0 | 同一批标的、同一时刻，三源解析结果与 Flutter 版**逐字段一致** | ⬜ 需真机抓报文 fixture |
| G1.5 | 交易日历 | DST 边界 / 美股跨日 / 半日市 / 节假日表全过 | ✅ |
| G1.6 | 轮询状态机 | 单飞 / 退避序列 / 切源 / 防倒退 / 棘轮 / 生命周期暂停 | ✅ |
| G1.7 | 存储 | 原子写 / 损坏 .bak / 写失败回滚 / 并发串行 | ✅ |
| G1.8 | 网络 | https 闸门 / 512KB 截断 / rate limit 判定 / 重定向拒 | ✅ |
| G1.9 | 零 UI 依赖 | `core`/`source`/`net`/`store`/`feed`/`common`/`model` 包不得 import Compose | ✅（accentColor 已挪出 model） |

**G1 除 G1.4 全绿。** G1.4 需要真机（OPPO PLJ110）跑 Flutter 版抓一份真实报文 fixture，
然后 Kotlin 吃同一份字节逐字段比对。

---

## 三源同刻 diff=0 怎么做（G1.4）

这是 G1 里最关键、也最容易被跳过的一条。

1. 真机上跑 Flutter 版，用 `tool/` 探针抓一份真实报文（新浪 + 腾讯 + 东财），
   存成 `app/src/test/resources/fixtures/<source>-<date>.txt`
2. Kotlin 解析器吃同一份字节，输出 `List<Quote>`
3. Dart 版解析同一份，输出 JSON
4. 逐字段 diff：`code/price/change/changePercent/open/high/low/volume/turnover/timestamp`

**不允许**「差不多对」：字段下标差一位、单位差 100 倍，都是这个测试要抓的。

---

## 协议事实红线（改这些 = 必须重跑 G1.4）

| 事实 | 值 |
| --- | --- |
| 新浪 Referer | `https://finance.sina.com.cn`（缺 → 403） |
| 腾讯 Referer | `https://gu.qq.com` |
| GBK | **ISO-8859-1 逐字节透传**，不用 `charset("GBK")` |
| 新浪 A 股字段 | `3` 现价 · `2` 昨收 · `30` 日期 · `31` 时间 · `32` 状态；≥33 字段 |
| 新浪 US | 昨收在 `[26]`；≥31 字段 |
| 新浪 HK | `rt_hk` 分支；≥19 字段 |
| 腾讯字段 | `3` 现价 · `4` 昨收 · `5` 今开 · `30` 时间 · `31` 涨跌额 · `32` 涨跌幅 · `33` 最高 · `34` 最低 · `37` 成交额；≥38 字段 |
| 腾讯空位 | **`29` 号是天然空位**，不能跳过空字段 |
| 腾讯单位 | A 股 手×100、万元×1e4；港股不换算 |
| 轮询间隔 | **3s**，不许更快（服务端缓存） |
| 订阅上限 | 30 |
| REST 超时 | 10s |
| 响应上限 | 512KB 截断 |
| K 线增量 | **2 根拼 1 根**（`datalen=1` 证不了连续性） |

---

## 常量对照（`AppConfig.kt` vs Flutter `app_config.dart`）

| 常量 | 值 | 一致？ |
| --- | --- | --- |
| `POLL_INTERVAL` | 3s | ⬜ |
| `POLL_FAILOVER_AFTER` | 3 | ⬜ |
| `POLL_BACKOFF_MAX` | 30s | ⬜ |
| `REST_TIMEOUT` | 10s | ⬜ |
| `MAX_RAW_BYTES` | 512KB | ⬜ |
| `PUBLIC_SOURCE_MAX_STOCKS` | 30 | ⬜ |
| `SYMBOL_CACHE_TTL` | 30d | ⬜ |
| `CATALOG_REQUEST_GAP` | 400ms | ⬜ |
| `CATALOG_MAX_PAGES` | 200 | ⬜ |
| `CATALOG_PAGE_SIZE` | 100 | ⬜ |
| `CATALOG_CONCURRENCY` | 6 | ⬜ |
| `SYMBOL_RETRY_COOLDOWN` | 10min | ⬜ |
| `SEARCH_DEBOUNCE` | 250ms | ⬜ |
| `KLINE_CACHE_TTL` | 30s | ⬜ |
| `KLINE_DELTA_PROBE` | 2 | ⬜ |
| `KLINE_LRU_MAX` | 12 | ⬜ |

---

## 优雅约定自查（提交前过一遍）

- [ ] 没有裸 String 传身份键（用 `value class` 或 `StockConfig.key`）
- [ ] 错误用 `sealed interface`，不用魔法 Int
- [ ] 解析器纯函数：`ByteArray in → List<Quote> out`，不抛
- [ ] 没有 `GlobalScope`、没有隐式调度器
- [ ] 测试用假实现（FakeClock/FakeHttp），不是 mock
- [ ] `core`/`source`/`net`/`store`/`feed` 包零 Compose import
