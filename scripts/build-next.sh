#!/usr/bin/env bash
# Build the same Russian prediction and swipe kernels for the JVM checks and the APK.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
abi="$1"
dest="$2"
mkdir -p "$dest"
common=(-std=c++17 -O3 -fPIC -fvisibility=hidden -fno-exceptions -fno-rtti
        -fno-math-errno -ffp-contract=off -Wall -Wextra -Werror)
sources=("$ROOT/app/src/main/cpp/russian_next.cpp" "$ROOT/app/src/main/cpp/russian_swipe.cpp")
case "$(uname -s)" in
    Darwin) system=darwin; suffix=dylib ;;
    Linux) system=linux; suffix=so ;;
    *) echo "Unsupported build host" >&2; exit 1 ;;
esac
if [[ "$abi" == host ]]; then
    jdk="${JAVA_HOME:-}"
    if [[ -z "$jdk" ]]; then
        jdk="$(javac -J-XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.home = //p')"
    fi
    exec "${CXX:-c++}" "${common[@]}" -shared -I"$jdk/include" -I"$jdk/include/$system" \
        "${sources[@]}" -o "$dest/libgiga-next.$suffix"
fi
case "$abi" in
    arm64-v8a) target=aarch64-linux-android26 ;;
    x86_64) target=x86_64-linux-android26 ;;
    *) echo "Unsupported ABI $abi" >&2; exit 1 ;;
esac
ndk="${ANDROID_NDK_HOME:-${ANDROID_HOME:-}/ndk/27.2.12479018}"
compiler="$ndk/toolchains/llvm/prebuilt/$system-x86_64/bin/$target-clang++"
if [[ ! -x "$compiler" ]]; then
    echo "Install NDK 27.2.12479018 in the Android SDK or set ANDROID_NDK_HOME." >&2
    exit 1
fi
exec "$compiler" "${common[@]}" -static-libstdc++ -shared -Wl,-z,max-page-size=16384 \
    -Wl,--exclude-libs,ALL -Wl,--strip-all "${sources[@]}" -o "$dest/libgiga-next.so"
