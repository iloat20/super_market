//! JNI 桥 —— **每次网络响应只跨一次边界**。
//!
//! 契约（必须与 Kotlin `core/SinaNative.kt` 双向对齐）：
//!
//! ```text
//! int parseSina(byte[] response, String[] wireSymbols, ByteBuffer out)
//!   -> >=0 : 写入 out 的记录条数，每条 `RECORD_BYTES` 字节
//!   ->  -1 : 参数非法 / 缓冲区不够（调用方退回 Kotlin 实现）
//! ```
//!
//! `out` 必须是 **direct** ByteBuffer：Rust 直接写它的本地地址，Java 侧零拷贝读，
//! 全程不产生 `byte[]` 中介，也不产生每条记录的 Java 对象。

use crate::sina::{parse_batch, RECORD_BYTES};
use jni::objects::{JByteArray, JByteBuffer, JClass, JObject, JObjectArray};
use jni::sys::jint;
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_app_supermarket_core_SinaNative_parseSina(
    mut env: JNIEnv,
    _class: JClass,
    response: JByteArray,
    symbols: JObjectArray,
    out: JObject,
) -> jint {
    match parse_into(&mut env, response, symbols, out) {
        Ok(n) => n as jint,
        Err(_) => -1,
    }
}

fn parse_into(
    env: &mut JNIEnv,
    response: JByteArray,
    symbols: JObjectArray,
    out: JObject,
) -> Result<usize, jni::errors::Error> {
    let bytes = env.convert_byte_array(&response)?;
    let count = env.get_array_length(&symbols)? as usize;

    // 取 String[]：一次分配一个 Vec<String>，随后全部借用，不再跨边界
    let mut owned: Vec<String> = Vec::with_capacity(count);
    for i in 0..count {
        let elem = env.get_object_array_element(&symbols, i as jint)?;
        let js = jni::objects::JString::from(elem);
        owned.push(env.get_string(&js)?.into());
    }
    let refs: Vec<&str> = owned.iter().map(|s| s.as_str()).collect();

    let records = parse_batch(&bytes, &refs);

    let buf = JByteBuffer::from(out);
    let cap = env.get_direct_buffer_capacity(&buf)? as usize;
    let addr = env.get_direct_buffer_address(&buf)?;
    if cap < records.len() * RECORD_BYTES {
        return Ok(0); // 缓冲区不够：不写半截，交给调用方退回
    }

    // SAFETY: `get_direct_buffer_capacity` 已保证长度；调用方保证 ByteBuffer 在本调用期间
    // 不被其他线程读写（Kotlin 侧每个线程独占一个缓冲）。
    let dst = unsafe { std::slice::from_raw_parts_mut(addr, cap) };
    for (i, rec) in records.iter().enumerate() {
        let at = i * RECORD_BYTES;
        rec.write_to(&mut dst[at..at + RECORD_BYTES]);
    }
    Ok(records.len())
}
