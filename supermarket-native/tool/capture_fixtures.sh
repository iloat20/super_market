#!/usr/bin/env bash
# 抓真实报文 fixture，供 G1.4 / G3.4「同刻 diff=0」比对用。
#
# 用法（连真机或同一网络的机器上跑）：
#   bash tool/capture_fixtures.sh [输出目录]
#
# 抓到的文件直接丢进 `app/src/test/resources/fixtures/`，
# Kotlin 测试吃同一份字节，和 Dart 版解析结果逐字段比对。
#
# ⚠️ 为什么需要真机抓：字段下标、单位、空位这些**协议事实**只有真报文能证明。
# 合成 fixture 测不出「新浪沪 34 / 深 33 不固定」「腾讯 29 号是空位」这类坑。

set -euo pipefail

OUT="${1:-fixtures-$(date +%Y%m%d-%H%M%S)}"
mkdir -p "$OUT"

# 与 Flutter / Kotlin 版一致的 Referer（新浪缺了就 403）
SINA_HEADERS="Referer: https://finance.sina.com.cn"
QQ_HEADERS="Referer: https://gu.qq.com"
EM_HEADERS="Referer: https://quote.eastmoney.com/"

echo "== 抓报价报文（G1.4）=="

# 新浪批量：A + 港 + 美各一只
curl -sS -H "$SINA_HEADERS" \
  "https://hq.sinajs.cn/list=sh600519,sz000651,rt_hk00700,gb_aapl" \
  > "$OUT/sina-quotes.txt"
echo "  sina-quotes.txt  ($(wc -c < "$OUT/sina-quotes.txt") bytes)"

# 腾讯批量
curl -sS -H "$QQ_HEADERS" \
  "https://qt.gtimg.cn/q=sh600519,sz000651,hk00700,usAAPL.OQ" \
  > "$OUT/tencent-quotes.txt"
echo "  tencent-quotes.txt  ($(wc -c < "$OUT/tencent-quotes.txt") bytes)"

# 东财美股补位
curl -sS -H "$EM_HEADERS" \
  "https://push2.eastmoney.com/api/qt/ulist.np/get?fltt=2&secids=105.AAPL,105.MSFT&fields=f2,f3,f12,f14" \
  > "$OUT/eastmoney-quotes.txt"
echo "  eastmoney-quotes.txt  ($(wc -c < "$OUT/eastmoney-quotes.txt") bytes)"

echo
echo "== 抓 K 线报文（G3.4）=="

# 新浪日 K（scale=240）+ 分时（scale=1）
curl -sS -H "$SINA_HEADERS" \
  "https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData?symbol=sh600519&scale=240&datalen=80" \
  > "$OUT/sina-daily.txt"
echo "  sina-daily.txt  ($(wc -c < "$OUT/sina-daily.txt") bytes)"

curl -sS -H "$SINA_HEADERS" \
  "https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData?symbol=sh600519&scale=1&datalen=250" \
  > "$OUT/sina-intraday.txt"
echo "  sina-intraday.txt  ($(wc -c < "$OUT/sina-intraday.txt") bytes)"

# 腾讯日 K + 分时
curl -sS -H "$QQ_HEADERS" \
  "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get?param=sh600519,day,,,80,qfq" \
  > "$OUT/tencent-daily.txt"
echo "  tencent-daily.txt  ($(wc -c < "$OUT/tencent-daily.txt") bytes)"

curl -sS -H "$QQ_HEADERS" \
  "https://web.ifzq.gtimg.cn/appstock/app/minute/query?code=sh600519" \
  > "$OUT/tencent-intraday.txt"
echo "  tencent-intraday.txt  ($(wc -c < "$OUT/tencent-intraday.txt") bytes)"

echo
echo "== 抓搜索建议（W4 订阅搜索用）=="
curl -sS -H "$EM_HEADERS" \
  "https://searchapi.eastmoney.com/api/suggest/get?input=茅台&type=14&token=D43BF722C8E33BDC906FB84D85E326E8&count=10" \
  > "$OUT/eastmoney-suggest.txt"
echo "  eastmoney-suggest.txt  ($(wc -c < "$OUT/eastmoney-suggest.txt") bytes)"

echo
echo "== 完成 =="
echo "输出目录：$OUT"
echo
echo "下一步："
echo "  1. 把这些文件拷进 app/src/test/resources/fixtures/"
echo "  2. 写 Kotlin 测试吃同一份字节，断言解析结果"
echo "  3. 跑 Flutter 版解析同一份，逐字段 diff（G1.4 / G3.4）"
