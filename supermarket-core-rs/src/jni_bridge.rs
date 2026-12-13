//! JNI 桥 —— **每次网络响应 / 每次存档写入只跨一次边界**。
//!
//! 三个入口，全部「字节进、字节出」：
//!
//! ```text
//! int parseSina(byte[] response, String[] wireSymbols, ByteBuffer out)
//! int parseTencent(byte[] response, String[] wireSymbols, ByteBuffer out)
//!     -> >=0 写入 out 的记录条数（每条 RECORD_BYTES 字节）；<0 不可用，调用方退回 Kotlin
//!
//! int writeJsonMap(String finalPath, String tmpPath, String[] keys, String[] values)
//!     -> 0 成功；<0 失败（调用方退回 Kotlin 写文件）
//! ```
//!
//! `out` 必须是 **direct** ByteBuffer：Rust 直接写它的本地地址，Java 侧零拷贝读，
//! 全程不产生 `byte[]` 中介，也不产生每条记录的 Java 对象。

use crate::json_map;
use crate::sina::{parse_batch as parse_sina_batch, QuoteRec, RECORD_BYTES};
use crate::tencent::parse_batch as parse_tencent_batch;
use jni::objects::{JByteArray, JByteBuffer, JClass, JObject, JObjectArray, JString};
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
    match parse_into(&mut env, response, symbols, out, parse_sina_batch) {
        Ok(n) => n as jint,
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_supermarket_core_TencentNative_parseTencent(
    mut env: JNIEnv,
    _class: JClass,
    response: JByteArray,
    symbols: JObjectArray,
    out: JObject,
) -> jint {
    match parse_into(&mut env, response, symbols, out, parse_tencent_batch) {
        Ok(n) => n as jint,
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_supermarket_core_StoreNative_writeJsonMap(
    mut env: JNIEnv,
    _class: JClass,
    final_path: JString,
    tmp_path: JString,
    keys: JObjectArray,
    values: JObjectArray,
) -> jint {
    match write_map(&mut env, final_path, tmp_path, keys, values) {
        Ok(()) => 0,
        Err(_) => -1,
    }
}

fn parse_into(
    env: &mut JNIEnv,
    response: JByteArray,
    symbols: JObjectArray,
    out: JObject,
    parser: fn(&[u8], &[&str]) -> Vec<QuoteRec>,
) -> Result<usize, jni::errors::Error> {
    let bytes = env.convert_byte_array(&response)?;
    let symbols = read_string_array(env, &symbols)?;
    let refs: Vec<&str> = symbols.iter().map(|s| s.as_str()).collect();

    let records = parser(&bytes, &refs);

    let buf = JByteBuffer::from(out);
    let cap = env.get_direct_buffer_capacity(&buf)? as usize;
    let addr = env.get_direct_buffer_address(&buf)?;
    if cap < records.len() * RECORD_BYTES {
        return Ok(0); // 缓冲区不够：一条都不写，交给调用方退回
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

fn write_map(
    env: &mut JNIEnv,
    final_path: JString,
    tmp_path: JString,
    keys: JObjectArray,
    values: JObjectArray,
) -> Result<(), jni::errors::Error> {
    let final_path: String = env.get_string(&final_path)?.into();
    let tmp_path: String = env.get_string(&tmp_path)?.into();
    let keys = read_string_array(env, &keys)?;
    let values = read_string_array(env, &values)?;
    if keys.len() != values.len() {
        return Err(jni::errors::Error::JniCall(jni::errors::JniError::Unknown));
    }
    let krefs: Vec<&str> = keys.iter().map(|s| s.as_str()).collect();
    let vrefs: Vec<&str> = values.iter().map(|s| s.as_str()).collect();
    let json = json_map::encode_map(&krefs, &vrefs);
    json_map::write_atomic(&final_path, &tmp_path, json.as_bytes())
        .map_err(|_| jni::errors::Error::JniCall(jni::errors::JniError::Unknown))
}

fn read_string_array(env: &mut JNIEnv, array: &JObjectArray) -> Result<Vec<String>, jni::errors::Error> {
    let len = env.get_array_length(array)? as usize;
    let mut out: Vec<String> = Vec::with_capacity(len);
    for i in 0..len {
        let elem = env.get_object_array_element(array, i as jint)?;
        let js = JString::from(elem);
        out.push(env.get_string(&js)?.into());
    }
    Ok(out)
}
