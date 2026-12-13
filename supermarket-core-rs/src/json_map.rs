//! 存档批量写入：把这台机器上「键值对存档」的**编码 + 落盘**一次做完。
//!
//! 为什么是写入而不是解码：`JsonFileStore` 的写入路径每次改动都会把**整张表**
//! 重新编码成 JSON，再整文件重写（K 线缓存也在同一张表里，几十只股票 × 上百根 K 线）。
//! 这条路径上的 Java 侧成本是「为每个值建一个 String 再拼起来」，数据越大越疼；
//! 读只在启动时发生一次，留在 Kotlin 更好调试。
//!
//! 编码格式必须与 kotlinx 的紧凑输出**逐字节一致**（文件格式是兼容契约）：
//! - 转义只有 `"`、`\`、`\b`、`\f`、`\n`、`\r`、`\t` 和 `< 0x20` 的 `\u00XX`；
//! - 非 ASCII 原样输出（中文不进 `\u` 转义）；
//! - 键的**顺序就是入参顺序**（Kotlin 侧传的是有序 map），不做字典序重排。
//!
//! 落盘沿用 Kotlin 的策略：写临时文件 → `fsync` → `rename` 原子替换。
//! `fsync` 不能省：省了之后掉电可能得到「改名成功但内容为空」的文件，
//! 而这个文件里装的是用户自选股。

use std::fs::File;
use std::io::Write;

/// 编码成 `{"k":"v",...}`。`keys` 与 `values` 必须等长。
pub fn encode_map(keys: &[&str], values: &[&str]) -> String {
    let mut out = String::with_capacity(64 + keys.len() * 32);
    out.push('{');
    for (i, (k, v)) in keys.iter().zip(values.iter()).enumerate() {
        if i > 0 {
            out.push(',');
        }
        push_escaped(&mut out, k);
        out.push(':');
        push_escaped(&mut out, v);
    }
    out.push('}');
    out
}

fn push_escaped(out: &mut String, s: &str) {
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            '\u{08}' => out.push_str("\\b"),
            '\u{0C}' => out.push_str("\\f"),
            c if (c as u32) < 0x20 => {
                out.push_str(&format!("\\u{:04x}", c as u32));
            }
            c => out.push(c),
        }
    }
    out.push('"');
}

/// 写临时文件 → fsync → 原子替换。返回错误让调用方决定是否退回 Kotlin 路径。
pub fn write_atomic(final_path: &str, tmp_path: &str, bytes: &[u8]) -> std::io::Result<()> {
    {
        let mut f = File::create(tmp_path)?;
        f.write_all(bytes)?;
        f.flush()?;
        f.sync_all()?;
    }
    std::fs::rename(tmp_path, final_path)
}
