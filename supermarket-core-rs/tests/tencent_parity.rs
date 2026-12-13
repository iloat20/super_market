//! 腾讯解析与 Kotlin `TencentSource` 的语义对拍（同一组报文形态）。
//!
//! 最容易错的三件事各自有独立用例：`29` 空位不能跳过、A 股手/万元要换算、
//! 港股量额不换算且时间是斜杠格式。

use supermarket_core::sina::{RECORD_BYTES, STATUS_UNKNOWN};
use supermarket_core::tencent::parse_batch;

/// A 股 38 字段（含 [29] 空位）。`~` 分隔。
fn a_line(symbol: &str, price: &str, time: &str) -> String {
    let mut f = vec![
        "51".to_string(), "平安银行".into(), "000001".into(), price.into(), "11.54".into(),
        "11.56".into(), "651667".into(), "1".into(), "2".into(),
    ];
    // 9..=28 五档（20 个）
    for i in 0..20 {
        f.push(format!("{i}"));
    }
    f.push("".into()); // [29] 天然空位
    f.push(time.into()); // [30]
    f.push("-0.06".into()); // [31]
    f.push("-0.52".into()); // [32]
    f.push("11.70".into()); // [33] 高
    f.push("11.42".into()); // [34] 低
    f.push("11.48/651667/752453594".into()); // [35]
    f.push("651667".into()); // [36]
    f.push("75245".into()); // [37] 成交额（万元）
    assert_eq!(f.len(), 38, "合同字段数");
    format!("v_{symbol}=\"{}\";\n", f.join("~"))
}

fn hk_line(symbol: &str, price: &str, time: &str) -> String {
    let mut f = vec!["100".to_string(), "腾讯控股".into(), "00700".into(), price.into()];
    f.push("392.200".into()); // [4] 昨收
    f.push("393.200".into()); // [5] 今开
    f.push("13442881".into()); // [6] 量（股）
    for i in 0..22 {
        f.push(format!("{i}"));
    }
    f.push("".into()); // [29]
    f.push(time.into());
    f.push("3.800".into());
    f.push("0.969".into());
    f.push("402.600".into()); // 高
    f.push("391.800".into()); // 低
    f.push("396.000/13442881/5353940287".into());
    f.push("13442881".into());
    f.push("5353940287".into()); // [37] 成交额（HKD 元，不换算）
    format!("v_{symbol}=\"{}\";\n", f.join("~"))
}

#[test]
fn parses_a_share_with_units_and_empty_slot() {
    let body = a_line("sz000001", "11.48", "20261103100451");
    let recs = parse_batch(body.as_bytes(), &["sz000001"]);
    assert_eq!(recs.len(), 1);
    let r = recs[0];
    assert_eq!(r.status, STATUS_UNKNOWN);
    assert!((r.price - 11.48).abs() < 1e-9);
    assert!((r.prev_close - 11.54).abs() < 1e-9, "[4] 是昨收");
    assert!((r.open - 11.56).abs() < 1e-9, "[5] 是今开");
    assert!((r.high - 11.70).abs() < 1e-9);
    assert!((r.low - 11.42).abs() < 1e-9);
    // 手 → 股
    assert!((r.volume - 651_667.0 * 100.0).abs() < 1e-3);
    // 万元 → 元
    assert!((r.turnover - 75_245.0 * 10_000.0).abs() < 1e-3);
    assert_eq!(r.ts_compact, 2026_11_03_10_04_51);
}

#[test]
fn parses_hk_without_unit_conversion() {
    let body = hk_line("hk00700", "396.000", "2026/11/03 13:43:12");
    let recs = parse_batch(body.as_bytes(), &["hk00700"]);
    assert_eq!(recs.len(), 1);
    let r = recs[0];
    assert!((r.price - 396.0).abs() < 1e-9);
    // 港股：量是股、额是 HKD 元，都不换算
    assert!((r.volume - 13_442_881.0).abs() < 1e-3);
    assert!((r.turnover - 5_353_940_287.0).abs() < 1e-3);
    assert_eq!(r.ts_compact, 2026_11_03_13_43_12);
}

#[test]
fn empty_slot_must_not_be_skipped() {
    // 把 [29] 空位删掉（顺序变成 37 字段），整批必须丢弃——跳过空字段会整体错位
    let body = a_line("sz000001", "11.48", "20261103100451").replace("~~20261103100451", "~20261103100451");
    assert!(parse_batch(body.as_bytes(), &["sz000001"]).is_empty());
}

#[test]
fn drops_zero_price_empty_body_and_unknown_symbol() {
    let zero = a_line("sz000001", "0.00", "20261103100451");
    assert!(parse_batch(zero.as_bytes(), &["sz000001"]).is_empty());

    let empty = "v_sz000001=\"\";\n";
    assert!(parse_batch(empty.as_bytes(), &["sz000001"]).is_empty());

    // 美股端点是 v_pv_none_match，没有 hq 结构 —— 不该被当成行情
    let none = "v_pv_none_match=\"1\";\n";
    assert!(parse_batch(none.as_bytes(), &["usAAPL.OQ"]).is_empty());

    let ok = a_line("sz000001", "11.48", "20261103100451");
    assert!(parse_batch(ok.as_bytes(), &["sh600519"]).is_empty());
}

#[test]
fn drops_impossible_time() {
    let body = a_line("sz000001", "11.48", "20261303100451");
    assert!(parse_batch(body.as_bytes(), &["sz000001"]).is_empty());
    let body = a_line("sz000001", "11.48", "20261103250451");
    assert!(parse_batch(body.as_bytes(), &["sz000001"]).is_empty());
    // 港股整串时间缺失
    let body = hk_line("hk00700", "396.000", "2026/11/03");
    assert!(parse_batch(body.as_bytes(), &["hk00700"]).is_empty());
}

#[test]
fn record_width_is_shared_with_sina() {
    assert_eq!(RECORD_BYTES, 88);
}

#[test]
fn parses_mixed_batch_in_request_order() {
    let mut body = String::new();
    body.push_str(&a_line("sz000001", "11.48", "20261103100451"));
    body.push_str(&hk_line("hk00700", "396.000", "2026/11/03 13:43:12"));
    let recs = parse_batch(body.as_bytes(), &["sz000001", "hk00700"]);
    assert_eq!(recs.len(), 2);
    assert_eq!(recs[0].code_idx, 0);
    assert_eq!(recs[1].code_idx, 1);
}
