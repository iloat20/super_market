//! 行情数字格式化 —— 与 Kotlin `ui/Format.kt` **逐字节对齐**。
//!
//! ## 为什么不是 `format!("{:.2}", v)`
//!
//! Kotlin 侧是 `BigDecimal(double).setScale(2, HALF_UP)`：先把 double 的**精确二进制值**
//! 变成十进制，再按 HALF_UP 进位。Rust 的 `{:.2}` 是按精确值做「四舍六入五成双」，
//! 在恰好是中点的值上会跟 Kotlin 分叉：
//!
//! - `0.125`：Kotlin HALF_UP → `0.13`；Rust `{:.2}` → `0.12`
//!
//! 钱和涨跌幅上差一分就是 bug，所以这里不复用格式化宏，而是把 double 拆成
//! `±m·2^e` 的整数形式，用整数除法 + 余数判半来做**精确** HALF_UP。

const POW10: [u128; 7] = [
    1,
    10,
    100,
    1_000,
    10_000,
    100_000,
    1_000_000,
];

/// `value` 的精确二进制分解：`value = (-1)^neg * m * 2^e`（m 为整数尾数）。
fn decompose(value: f64) -> (bool, u64, i32) {
    let bits = value.to_bits();
    let neg = (bits >> 63) != 0;
    let exp_bits = ((bits >> 52) & 0x7ff) as i32;
    let frac = bits & ((1u64 << 52) - 1);
    if exp_bits == 0 {
        // 次正规数：没有隐含的 1
        (neg, frac, -1074)
    } else {
        (neg, frac | (1u64 << 52), exp_bits - 1075)
    }
}

/// `value * 10^digits`，向零取整后再按 HALF_UP 进位，返回整数（含符号）。
fn round_scaled(value: f64, digits: u32) -> i128 {
    if !value.is_finite() {
        // 上层（解析层）已挡过 NaN/Inf；这里保守归零，绝不 panic 到 UI
        return 0;
    }
    let (neg, m, e) = decompose(value);
    let scale = POW10[digits as usize];
    let mut num = (m as u128) * scale;

    let mag: u128 = if e >= 0 {
        let k = e as u32;
        match num.checked_shl(k) {
            Some(v) if (v >> k) == num => {
                num = v;
                v
            }
            // 超出 u128：这种量级（>3e38）在行情里不存在，退回近似即可
            _ => return if neg { i128::MIN / 2 } else { i128::MAX / 2 },
        }
    } else {
        let k = (-e) as u32;
        if k > 127 {
            // 小于 2^-127 × 尾数：必然舍入到 0
            return 0;
        }
        let den = 1u128 << k;
        let q = num / den;
        let r = num % den;
        // HALF_UP：余数达到一半就进位（对绝对值进位，与 BigDecimal 一致）
        if r.saturating_mul(2) >= den {
            q + 1
        } else {
            q
        }
    };

    let mag = mag.min(i128::MAX as u128) as i128;
    if neg {
        -mag
    } else {
        mag
    }
}

/// 把「已放大 10^digits 的整数」还原成定点字符串（固定补零）。
fn render(scaled: i128, digits: u32) -> String {
    let neg = scaled < 0;
    let mag = scaled.unsigned_abs();
    let scale = POW10[digits as usize];
    let int_part = mag / scale;
    let frac_part = mag % scale;
    let mut out = String::with_capacity(24);
    if neg && mag != 0 {
        out.push('-');
    }
    out.push_str(&int_part.to_string());
    if digits > 0 {
        out.push('.');
        let frac = frac_part.to_string();
        for _ in 0..(digits as usize - frac.len()) {
            out.push('0');
        }
        out.push_str(&frac);
    }
    out
}

/// 价格：固定 2 位（`formatPrice`）。
pub fn format_price(value: f64) -> String {
    render(round_scaled(value, 2), 2)
}

/// 带符号变化额/幅（`formatSigned`）：`-0.00` 归零成 `0.00`。
pub fn format_signed(value: f64, suffix: &str) -> String {
    let scaled = round_scaled(value, 2);
    if scaled == 0 {
        return format!("0.00{suffix}");
    }
    let sign = if scaled > 0 { "+" } else { "" };
    format!("{sign}{}{suffix}", render(scaled, 2))
}

/// 大数压缩（`formatCompact`）：`16742235` → `1674.22万`。
pub fn format_compact(value: f64) -> String {
    let abs = value.abs();
    if abs >= 100_000_000.0 {
        format!("{}亿", render(round_scaled(value / 100_000_000.0, 2), 2))
    } else if abs >= 10_000.0 {
        format!("{}万", render(round_scaled(value / 10_000.0, 2), 2))
    } else if value == value.trunc() && abs < 1e15 {
        render(round_scaled(value, 0), 0)
    } else {
        render(round_scaled(value, 2), 2)
    }
}

/// `HH:mm:ss`（`formatClock` 的挂钟版，时区由调用方决定后传进来）。
pub fn format_clock(hour: u32, minute: u32, second: u32) -> String {
    format!("{:02}:{:02}:{:02}", hour, minute, second)
}
