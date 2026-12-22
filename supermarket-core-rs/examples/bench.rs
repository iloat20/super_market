//! 粗粒度吞吐测量（不是严谨 benchmark）：看一眼纯逻辑下沉之后的数量级。
//!
//! `cargo run --release --example bench`

use std::hint::black_box;
use std::time::Instant;
use supermarket_core::{format_signed, session_at, Market};

fn main() {
    const N: u32 = 5_000_000;
    let mut price = 9.876_543_f64;

    let t0 = Instant::now();
    let mut acc = 0usize;
    for i in 0..N {
        price += 0.001;
        let s = format_signed(price, "%");
        acc += s.len() + (i as usize & 1);
    }
    let fmt_ns = t0.elapsed().as_nanos() as f64 / N as f64;

    let t1 = Instant::now();
    let mut sessions = 0usize;
    for i in 0..N {
        let minutes = 8 * 60 + (i % 480);
        let s = session_at(Market::Sh, false, false, false, minutes);
        sessions += if s.is_live() { 1 } else { 0 };
    }
    let sess_ns = t1.elapsed().as_nanos() as f64 / N as f64;

    println!("format_signed : {fmt_ns:.1} ns/op (acc={acc})");
    println!("session_at    : {sess_ns:.2} ns/op (live={sessions})");
    black_box(price);
}
