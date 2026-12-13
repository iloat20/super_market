//! 存档编码 / 原子写的格式契约（必须与 kotlinx 紧凑输出逐字节一致）。

use supermarket_core::json_map::{encode_map, write_atomic};

#[test]
fn encodes_compact_object_in_input_order() {
    let json = encode_map(&["b", "a"], &["1", "2"]);
    assert_eq!(json, r#"{"b":"1","a":"2"}"#);
}

#[test]
fn escapes_only_what_kotlinx_escapes() {
    let json = encode_map(&["k"], &["他说:\"涨\"\\ \n\t\u{1}"]);
    assert_eq!(json, "{\"k\":\"他说:\\\"涨\\\"\\\\ \\n\\t\\u0001\"}");
}

#[test]
fn keeps_non_ascii_raw() {
    let json = encode_map(&["自选股"], &["{\"code\":\"000651\",\"name\":\"格力电器\"}"]);
    assert!(json.contains("格力电器"), "中文不应被转成 \\u 转义");
    assert!(json.starts_with("{\"自选股\":\"{\\\"code\\\""));
}

#[test]
fn empty_map_is_empty_object() {
    assert_eq!(encode_map(&[], &[]), "{}");
}

#[test]
fn write_atomic_replaces_target() {
    let dir = std::env::temp_dir().join(format!("sm-core-{}-{}", std::process::id(), 42));
    std::fs::create_dir_all(&dir).unwrap();
    let target = dir.join("store.json");
    let tmp = dir.join("store.json.tmp");
    std::fs::write(&target, b"{\"old\":\"1\"}").unwrap();

    write_atomic(target.to_str().unwrap(), tmp.to_str().unwrap(), b"{\"new\":\"2\"}").unwrap();
    assert_eq!(std::fs::read_to_string(&target).unwrap(), "{\"new\":\"2\"}");
    assert!(!tmp.exists(), "临时文件应已被 rename 掉");
    std::fs::remove_dir_all(&dir).ok();
}
