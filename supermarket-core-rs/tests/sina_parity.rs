//! 与 Kotlin `SinaSource` 的语义对拍。
//!
//! 三条报文样本与 `SinaSourceTest` 用的是同一组数字（钉死字段下标），
//! 两边各跑一遍，任何一侧改了字段表都会在这里或 Kotlin 侧炸出来。

use supermarket_core::sina::{parse_batch, RECORD_BYTES, STATUS_DELISTED, STATUS_NORMAL, STATUS_UNKNOWN};

/// A 股：沪 34 / 深 33，共 33 个字段（0..=32）。
fn a_line(symbol: &str, price: &str, prev: &str, date: &str, time: &str, status: &str) -> String {
    let mut f = vec!["格力电器".to_string()];
    f.extend(["39.100", prev, price, "39.900", "39.050", "39.740", "39.750"].map(String::from));
    f.push("65173875".into());
    f.push("752536297.040".into());
    for _ in 0..20 {
        f.push("0.000".into());
    }
    f.push(date.into());
    f.push(time.into());
    f.push(status.into());
    assert_eq!(f.len(), 33);
    format!("var hq_str_{symbol}=\"{}\";\n", f.join(","))
}

/// 港股：rt_hk，19 个字段。
fn hk_line(symbol: &str, price: &str) -> String {
    let f = vec![
        "TENCENT", "腾讯控股", "393.200", "392.200", "402.600", "391.800", price, "3.800",
        "0.969", "396.000", "396.200", "5610467382.400", "14089693", "0", "0", "0", "0",
        "2026/12/11", "13:58:18",
    ];
    assert_eq!(f.len(), 19);
    format!("var hq_str_{symbol}=\"{}\";\n", f.join(","))
}

/// 美股：gb_，31 个字段。
fn us_line(symbol: &str, price: &str) -> String {
    let mut f = vec![
        "拼多多".to_string(),
        price.into(),
        "4.64".into(),
        "2026-12-12 04:00:00".into(),
        "4.06".into(),
        "88.100".into(),
        "92.000".into(),
        "87.900".into(),
        "0".into(),
        "0".into(),
        "8963767".into(),
    ];
    for _ in 11..26 {
        f.push("0".into());
    }
    f.push("87.460".into()); // [26] 昨收
    f.push("0".into());
    f.push("0".into());
    f.push("0".into());
    f.push("820000000.1234".into()); // [30] 成交额
    assert_eq!(f.len(), 31);
    format!("var hq_str_{symbol}=\"{}\";\n", f.join(","))
}

#[test]
fn parses_a_share_with_exact_field_indexes() {
    let body = a_line("sz000651", "39.750", "39.160", "2026-12-11", "15:00:00", "00");
    let recs = parse_batch(body.as_bytes(), &["sz000651"]);
    assert_eq!(recs.len(), 1);
    let r = recs[0];
    assert_eq!(r.code_idx, 0);
    assert_eq!(r.status, STATUS_NORMAL);
    assert!((r.price - 39.75).abs() < 1e-9);
    assert!((r.prev_close - 39.16).abs() < 1e-9);
    assert!((r.change - 0.59).abs() < 1e-9, "change={}", r.change);
    assert!((r.change_pct - 1.5066394).abs() < 1e-4, "pct={}", r.change_pct);
    assert!((r.open - 39.10).abs() < 1e-9);
    assert!((r.high - 39.90).abs() < 1e-9);
    assert!((r.low - 39.05).abs() < 1e-9);
    assert!((r.volume - 65_173_875.0).abs() < 1e-3);
    assert!((r.turnover - 752_536_297.04).abs() < 1e-3);
    assert_eq!(r.ts_compact, 2026_12_11_15_00_00);
}

#[test]
fn parses_hk_with_given_change_fields() {
    let body = hk_line("rt_hk00700", "396.000");
    let recs = parse_batch(body.as_bytes(), &["rt_hk00700"]);
    assert_eq!(recs.len(), 1);
    let r = recs[0];
    assert_eq!(r.status, STATUS_UNKNOWN);
    assert!((r.price - 396.0).abs() < 1e-9);
    assert!((r.change - 3.8).abs() < 1e-9);
    assert!((r.change_pct - 0.969).abs() < 1e-9);
    assert!((r.prev_close - 392.2).abs() < 1e-9);
    assert!((r.volume - 14_089_693.0).abs() < 1e-3);
    assert!((r.turnover - 5_610_467_382.4).abs() < 1e-3);
    assert_eq!(r.ts_compact, 2026_12_11_13_58_18);
}

#[test]
fn parses_us_with_prev_close_at_26() {
    let body = us_line("gb_pdd", "91.520");
    let recs = parse_batch(body.as_bytes(), &["gb_pdd"]);
    assert_eq!(recs.len(), 1);
    let r = recs[0];
    assert!((r.price - 91.52).abs() < 1e-9);
    assert!((r.prev_close - 87.46).abs() < 1e-9);
    assert!((r.change - 4.06).abs() < 1e-9);
    assert!((r.change_pct - 4.64).abs() < 1e-9);
    assert!((r.open - 88.10).abs() < 1e-9);
    assert!((r.volume - 8_963_767.0).abs() < 1e-3);
    assert_eq!(r.ts_compact, 2026_12_12_04_00_00);
}

#[test]
fn drops_zero_price_instead_of_overwriting() {
    let body = a_line("sz000651", "0.000", "39.160", "2026-12-11", "15:00:00", "02");
    assert!(parse_batch(body.as_bytes(), &["sz000651"]).is_empty());
}

#[test]
fn maps_status_codes() {
    let body = a_line("sz000651", "39.750", "39.160", "2026-12-11", "15:00:00", "02");
    assert_eq!(parse_batch(body.as_bytes(), &["sz000651"])[0].status, STATUS_DELISTED);
    let body = a_line("sz000651", "39.750", "39.160", "2026-12-11", "15:00:00", "77");
    assert_eq!(parse_batch(body.as_bytes(), &["sz000651"])[0].status, STATUS_UNKNOWN);
}

#[test]
fn drops_empty_body_and_unknown_symbol() {
    let body = "var hq_str_sz000001=\"\";\nvar hq_str_sz000651=\"";
    assert!(parse_batch(body.as_bytes(), &["sz000001", "sz000651"]).is_empty());

    let real = a_line("sz000651", "39.750", "39.160", "2026-12-11", "15:00:00", "00");
    // 没在 symbols 里：丢弃，不分配下标
    assert!(parse_batch(real.as_bytes(), &["sh600519"]).is_empty());
}

#[test]
fn drops_short_field_bodies() {
    // 只有 32 个字段：读不到 [32] 状态，必须整行丢
    let mut f: Vec<String> = (0..32).map(|i| format!("{i}")).collect();
    f[3] = "39.750".into();
    f[2] = "39.160".into();
    f[30] = "2026-12-11".into();
    f[31] = "15:00:00".into();
    let body = format!("var hq_str_sz000651=\"{}\";\n", f.join(","));
    assert_eq!(f.len(), 32);
    assert!(parse_batch(body.as_bytes(), &["sz000651"]).is_empty());
}

#[test]
fn drops_impossible_timestamps() {
    // 13 月：日历会「归一化」成次年 1 月 —— 必须在这里判死
    let body = a_line("sz000651", "39.750", "39.160", "2026-13-11", "15:00:00", "00");
    assert!(parse_batch(body.as_bytes(), &["sz000651"]).is_empty());

    // 25 点
    let body = a_line("sz000651", "39.750", "39.160", "2026-12-11", "25:00:00", "00");
    assert!(parse_batch(body.as_bytes(), &["sz000651"]).is_empty());

    // 美股整串时间缺秒
    let body = us_line("gb_pdd", "91.520").replace("2026-12-12 04:00:00", "2026-12-12 04:00");
    assert!(parse_batch(body.as_bytes(), &["gb_pdd"]).is_empty());
}

#[test]
fn keeps_multiple_lines_and_ignores_garbage() {
    let mut body = String::new();
    body.push_str(&a_line("sz000651", "39.750", "39.160", "2026-12-11", "15:00:00", "00"));
    body.push_str("garbage line without protocol\n");
    body.push_str(&hk_line("rt_hk00700", "396.000"));
    body.push_str(&us_line("gb_pdd", "91.520"));
    let recs = parse_batch(
        body.as_bytes(),
        &["sz000651", "rt_hk00700", "gb_pdd"],
    );
    assert_eq!(recs.len(), 3);
    assert_eq!(recs[0].code_idx, 0);
    assert_eq!(recs[1].code_idx, 1);
    assert_eq!(recs[2].code_idx, 2);
}

#[test]
fn record_layout_is_stable_and_roundtrips() {
    let body = a_line("sz000651", "39.750", "39.160", "2026-12-11", "15:00:00", "00");
    let r = parse_batch(body.as_bytes(), &["sz000651"])[0];
    let mut buf = [0u8; RECORD_BYTES];
    r.write_to(&mut buf);
    assert_eq!(i32::from_le_bytes(buf[0..4].try_into().unwrap()), 0);
    assert_eq!(i32::from_le_bytes(buf[4..8].try_into().unwrap()), STATUS_NORMAL);
    assert!((f64::from_le_bytes(buf[8..16].try_into().unwrap()) - 39.75).abs() < 1e-9);
    assert_eq!(
        i64::from_le_bytes(buf[80..88].try_into().unwrap()),
        2026_12_11_15_00_00
    );
    assert_eq!(RECORD_BYTES % 8, 0, "记录宽度必须是 8 的倍数，Kotlin 侧按 long 对齐读");
}

#[test]
fn derives_change_when_prev_close_missing() {
    let mut f: Vec<String> = (0..33).map(|_| "0.000".to_string()).collect();
    f[0] = "X".into();
    f[3] = "10.000".into(); // 现价
    f[2] = "".into(); // 昨收缺失
    f[30] = "2026-12-11".into();
    f[31] = "10:00:00".into();
    f[32] = "00".into();
    let body = format!("var hq_str_sh600519=\"{}\";\n", f.join(","));
    let r = parse_batch(body.as_bytes(), &["sh600519"])[0];
    assert!((r.price - 10.0).abs() < 1e-9);
    assert_eq!(r.change, 0.0);
    assert_eq!(r.change_pct, 0.0);
}
