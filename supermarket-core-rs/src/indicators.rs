//! 指标计算（纯函数，无 JNI、无状态）。
//!
//! 现在 App 里还没有 MACD 面板，`KlineChart` 画的是 120 根日线的 MA5/MA10
//! （`O(n·k)` ≈ 1200 次加法，在 draw 里做完全够），所以这里**没有接入点**。
//! 之所以先把它实现并且用单测钉住，是因为它的正确性可以脱离 UI 验证，
//! 等真要做 MACD 面板时不必再回头算一遍口径。
//!
//! 三条口径约定（错一条图就会「看起来像但不对」）：
//! 1. **预热期用 `NaN`**，而不是 0 —— 0 会在图上画出一条贴底的假线；
//! 2. EMA 的种子是**前 `period` 个值的 SMA**，放在下标 `period-1`（与常见终端一致）；
//! 3. MACD 的 `dif` 从 `slow-1` 起有值，`dea` 从 `dif` 的第一个有效点往后数 `signal` 个。

/// 简单移动平均。前 `window-1` 个位置是 `NaN`。
pub fn sma(values: &[f64], window: usize) -> Vec<f64> {
    let mut out = vec![f64::NAN; values.len()];
    if window == 0 || values.len() < window {
        return out;
    }
    let mut sum: f64 = values[..window].iter().sum();
    out[window - 1] = sum / window as f64;
    for i in window..values.len() {
        sum += values[i] - values[i - window];
        out[i] = sum / window as f64;
    }
    out
}

/// 指数移动平均：种子为前 `period` 个值的 SMA，之后 `ema = α·x + (1-α)·ema`。
pub fn ema(values: &[f64], period: usize) -> Vec<f64> {
    let mut out = vec![f64::NAN; values.len()];
    if period == 0 || values.len() < period {
        return out;
    }
    let alpha = 2.0 / (period as f64 + 1.0);
    let seed: f64 = values[..period].iter().sum::<f64>() / period as f64;
    out[period - 1] = seed;
    let mut prev = seed;
    for i in period..values.len() {
        let v = alpha * values[i] + (1.0 - alpha) * prev;
        out[i] = v;
        prev = v;
    }
    out
}

/// MACD：`dif = ema(fast) - ema(slow)`，`dea = ema(dif 的有效段, signal)`，`hist = 2·(dif - dea)`。
///
/// 返回 `(dif, dea, hist)`，三个数组等长，预热期 `NaN`。
/// `hist` 乘 2 是 A 股终端的习惯口径；不用的话把调用方那一处改掉即可，别在这里偷偷改。
pub fn macd(values: &[f64], fast: usize, slow: usize, signal: usize) -> (Vec<f64>, Vec<f64>, Vec<f64>) {
    let n = values.len();
    let mut dif = vec![f64::NAN; n];
    if n == 0 || fast == 0 || slow == 0 || fast >= slow {
        return (dif.clone(), vec![f64::NAN; n], vec![f64::NAN; n]);
    }
    let ef = ema(values, fast);
    let es = ema(values, slow);
    let mut first = None;
    for i in 0..n {
        if ef[i].is_finite() && es[i].is_finite() {
            dif[i] = ef[i] - es[i];
            if first.is_none() {
                first = Some(i);
            }
        }
    }
    let mut dea = vec![f64::NAN; n];
    if let Some(start) = first {
        let tail = &dif[start..];
        let d = ema(tail, signal);
        for (k, v) in d.iter().enumerate() {
            dea[start + k] = *v;
        }
    }
    let mut hist = vec![f64::NAN; n];
    for i in 0..n {
        if dif[i].is_finite() && dea[i].is_finite() {
            hist[i] = 2.0 * (dif[i] - dea[i]);
        }
    }
    (dif, dea, hist)
}
