//! 指标口径：预热用 NaN、EMA 用 SMA 种子、MACD 的 hist 按 A 股习惯 ×2。

use supermarket_core::indicators::{ema, macd, sma};

fn approx(a: &[f64], b: &[f64], eps: f64) {
    assert_eq!(a.len(), b.len());
    for i in 0..a.len() {
        if b[i].is_nan() {
            assert!(a[i].is_nan(), "index {i} 应为 NaN，实际 {}", a[i]);
        } else {
            assert!((a[i] - b[i]).abs() < eps, "index {i}: {} vs {}", a[i], b[i]);
        }
    }
}

#[test]
fn sma_warmup_is_nan_not_zero() {
    let v = [1.0, 2.0, 3.0, 4.0, 5.0];
    approx(&sma(&v, 3), &[f64::NAN, f64::NAN, 2.0, 3.0, 4.0], 1e-12);
    // 不足窗口：全 NaN，不能返回 0 把线画到底
    assert!(sma(&v, 9).iter().all(|x| x.is_nan()));
    assert!(sma(&v, 0).iter().all(|x| x.is_nan()));
}

#[test]
fn ema_seeds_with_sma_of_first_window() {
    let v = [2.0, 4.0, 6.0, 8.0];
    // period=2 → alpha=2/3, seed=(2+4)/2=3 在下标 1
    let e = ema(&v, 2);
    assert!(e[0].is_nan());
    assert!((e[1] - 3.0).abs() < 1e-12);
    assert!((e[2] - (2.0 / 3.0 * 6.0 + 1.0 / 3.0 * 3.0)).abs() < 1e-12);
    assert!((e[3] - (2.0 / 3.0 * 8.0 + 1.0 / 3.0 * e[2])).abs() < 1e-12);
}

#[test]
fn macd_shape_and_first_valid_index() {
    let v: Vec<f64> = (1..=40).map(|i| i as f64).collect();
    let (dif, dea, hist) = macd(&v, 3, 6, 4);
    // dif 需要慢线 EMA 有值 → 下标 5 起
    assert!(dif[..5].iter().all(|x| x.is_nan()));
    assert!(dif[5].is_finite());
    // dea 是 dif 有效段再取 EMA(4) → 下标 8 起
    assert!(dea[..8].iter().all(|x| x.is_nan()));
    assert!(dea[8].is_finite());
    // hist = 2*(dif-dea)
    let i = 20;
    assert!((hist[i] - 2.0 * (dif[i] - dea[i])).abs() < 1e-12);
}

#[test]
fn monotonic_series_has_positive_dif() {
    let v: Vec<f64> = (1..=60).map(|i| i as f64).collect();
    let (dif, ..) = macd(&v, 12, 26, 9);
    assert!(dif[59] > 0.0, "单调上涨时快线应在慢线之上");
}

#[test]
fn flat_series_has_zero_dif() {
    let v = vec![10.0f64; 60];
    let (dif, dea, hist) = macd(&v, 12, 26, 9);
    assert!(dif[59].abs() < 1e-9);
    assert!(dea[59].abs() < 1e-9);
    assert!(hist[59].abs() < 1e-9);
}
