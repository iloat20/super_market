# W9 全市场目录（离线搜索底座）· 落地记录

> W3 起 `AppModule.provideSymbolFetcher` 一直是个桩（`SymbolFetcher { emptyList() }`），
> 所以「本地目录搜索」永远是空的，只能靠东财联想。这一步把新浪翻页协议接上，
> 目录缓存 30 天，之后搜索完全离线、零延迟。
> 2026-12-11 · 状态：**代码完成、246 条单测全绿；真机网络未验**。

---

## 1. 交付

| # | 内容 | 文件 |
| --- | --- | --- |
| 1 | `SymbolCatalog` 能力 + `CatalogPage`（`raw` / `valid` / `isEnd`）+ `SymbolFetchException(rateLimited)` | `source/SymbolCatalog.kt` |
| 2 | 新浪目录：总数 → 分批并发 → 串行兜底 → 单页重试 | `source/SinaCatalog.kt` |
| 3 | DI 接线：`SymbolCatalog` → `SymbolFetcher` 适配，替换空桩 | `di/AppModule.kt` |
| 4 | `CATALOG_RETRIES = 3`（与 Flutter 同值） | `AppConfig.kt` |

---

## 2. 协议

```
总数  GET .../Market_Center.getHQNodeStockCount?node=hs_a   → "5577"（带引号的字符串）
单页  GET .../Market_Center.getHQNodeData?page=1&num=100&sort=symbol&asc=1&node=hs_a
      → [{"symbol":"sh600519","code":"600519","name":"贵州茅台",...}, ...]
```

---

## 3. 五条判据（照抄 Flutter，全部有单测）

1. **先拿总数，再按 6 路分批并发**。56 个请求一次打过去容易 429；批与批之间不留
   间隔（实测 6 路跑完 56 页 0 失败）。
2. **总数拿不到就退化串行扫到底**。慢，但不会漏票——目录少一半比慢严重得多：
   用户搜不到自己持有的票，界面只会显示「没找到」。
3. **用 `raw`（过滤前条数）判到头**，不是过滤后条数。`node=hs_a` 里含北交所，
   按字母序 `bj` 在前三页，按「过滤后为空」判会直接拿到 0 条。
4. **HTTP 200 但内容不是数组 = 无效页，必须重试**，绝不能当成「没有更多了」：
   一次网关抖动就会把目录静默截断，还会被缓存 30 天。
5. **4xx / 429 不重试，5xx 重试**：前者是参数错或限流，等多久都没用。

并发批次里任一页失败（`supervisorScope` 保证不连坐），整批退避 400ms 后
**串行重试一次**；串行还失败就抛——残缺目录比没有更糟。

---

## 4. 验证

```
:app:assembleDebug       BUILD SUCCESSFUL
:app:testDebugUnitTest   246 条 / 0 失败（本步新增 11 条）
```

`SinaCatalogTest` 覆盖：前缀/号段过滤、无效页 vs 空数组、总数三种形态、并发分页
去重排序、总数失败退化串行、5xx 重试、429 快速失败、4xx 不重试、空目录抛错、
以及「目录 → SymbolDirectory → 离线搜索」的整链（断网后仍能搜到缓存里的票）。

---

## 5. 已知限制

- **只覆盖 A 股（SH/SZ）**：港股 / 美股目录仍靠东财联想搜索（Flutter 版同样
  只对 A 股建全量目录）。
- **首次抓取在打开订阅弹层时触发**（约 56 页 / 首次 30–60 秒，之后 30 天走缓存）。
  抓取期间搜索照常可用（远端联想），只是「本地结果」要等它完成。
- **未在真机网络下验证**：本机无 adb 设备，56 页并发在移动网络 / 弱网下的表现
  待测；失败路径已有单测，但真实网关抖动（502）只做过假网络模拟。
- 目录缓存文件名仍是 `symbols_state.json`（未带源 id）。目前只有一个源，不影响；
  将来加第二个目录源时必须改名（否则换源会读到上一个源格式的缓存）。
