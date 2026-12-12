package app.supermarket.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.supermarket.common.QuoteFreshness
import app.supermarket.model.Quote
import kotlinx.coroutines.delay

/**
 * 「这条报价什么时候从实时变成快照」——到点自动重组一次（Flutter `FreshnessTicker` 的等价物）。
 *
 * ## 为什么必须有它
 *
 * 新鲜度是**时间**的函数，不是数据的函数。14:59 打开的界面，行情在 15:00 停更，
 * 之后再没有新帧进来——如果只在「有报价变化」时重组，界面会一直停在「最新价」，
 * 时间过去了、话没跟上。这正是「说错话」那一类缺陷。
 *
 * ## 为什么是单次定时器而不是 `while(true) { delay(1s) }`
 *
 * 翻转只发生一次：过了判决线就永远陈旧，直到有新的行情进来。按剩余时间睡一次
 * （还剩 4 分 12 秒就睡 4 分 12 秒）比每秒轮询省得多，也不会在息屏时白醒。
 *
 * @param now 可注入时钟（测试传固定值；生产默认墙钟）
 */
@Composable
fun rememberQuoteStale(
    quote: Quote,
    now: () -> Long = { System.currentTimeMillis() },
): Boolean {
    // 每来一帧新报价就重新判一次（key 用「时刻 + 价格」：重复帧不该重建状态）
    var stale by remember(quote.code, quote.timestampMillis, quote.price) {
        mutableStateOf(QuoteFreshness.isStale(quote, now()))
    }
    LaunchedEffect(quote.code, quote.timestampMillis, quote.price) {
        // 重复帧（epoch 不变）时不要在 effect 里重置——它本来就还是原来的判断
        while (!stale) {
            val remaining = QuoteFreshness.staleInMillis(quote, now()) ?: break
            // +50ms 余量：isStale 是开区间，正好睡到边界会「醒来发现还没过期」
            delay(remaining + 50L)
            stale = QuoteFreshness.isStale(quote, now())
        }
    }
    return stale
}
