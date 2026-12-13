#!/usr/bin/env bash
# 打 Android 原生库，并直接把产物摆进 App 的 jniLibs。
#
# 为什么保留这个脚本而不是把路径写进 .cargo/config.toml：
# 绝对路径写进仓库，换机器就失效；这里只依赖 `ANDROID_NDK_HOME`（或 ANDROID_NDK_ROOT），
# 谁都能一条命令复现同一个 .so。
#
# 用法：
#   ANDROID_NDK_HOME=/path/to/android-ndk-r27c ./scripts/build-android.sh
#
# 前置：rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CRATE_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
JNI_ROOT="${JNI_ROOT:-$CRATE_DIR/../supermarket-native/app/src/main/jniLibs}"

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$NDK" ]]; then
  echo "ANDROID_NDK_HOME 未设置：原生库必须用 NDK 的 clang 链接，缺了会链到宿主 glibc。" >&2
  exit 1
fi
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
[[ -d "$TOOLCHAIN" ]] || TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin"
[[ -d "$TOOLCHAIN" ]] || { echo "找不到 NDK 工具链: $NDK" >&2; exit 1; }

# API 26：与 App 的 minSdk 24 兼容，且 NDK r27 已不再提供低于 21 的 clang wrapper。
API=26

build() {
  local target="$1" abi="$2" clang="$3"
  echo "==> $target"

  case "$target" in
    aarch64-linux-android)      export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN/$clang" ;;
    armv7-linux-androideabi)    export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$TOOLCHAIN/$clang" ;;
    x86_64-linux-android)       export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$TOOLCHAIN/$clang" ;;
  esac

  cargo build --release --target "$target" --features android-jni --manifest-path "$CRATE_DIR/Cargo.toml"

  local so="$CRATE_DIR/target/$target/release/libsupermarket_core.so"
  mkdir -p "$JNI_ROOT/$abi"
  cp "$so" "$JNI_ROOT/$abi/libsupermarket_core.so"
  echo "    $(stat -c%s "$so" 2>/dev/null || stat -f%z "$so") bytes -> $JNI_ROOT/$abi/"
}

build aarch64-linux-android   arm64-v8a     "aarch64-linux-android${API}-clang"
build armv7-linux-androideabi armeabi-v7a   "armv7a-linux-androideabi${API}-clang"
build x86_64-linux-android    x86_64        "x86_64-linux-android${API}-clang"

echo "完成。核对符号："
for abi in arm64-v8a armeabi-v7a x86_64; do
  printf '  %-11s ' "$abi"
  "$TOOLCHAIN/llvm-nm" -D --defined-only "$JNI_ROOT/$abi/libsupermarket_core.so" | grep -c 'Java_app_supermarket_core_SinaNative_parseSina' || true
done
