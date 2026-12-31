#!/usr/bin/env bash
# يبني aria2 لتنزيل التورنت ويضعه في app/src/main/jniLibs/<abi>/libaria2.so
# يرتبط بـ OpenSSL الموجود داخل حزمة بايثون (libpython.xz.so) فلا يتكرر في التطبيق.
# الاستعمال: NDK=/path/to/ndk SRC=/path/to/sources scripts/build_aria2.sh arm64-v8a armeabi-v7a
# مجلد SRC يحوي: aria2-1.37.0 وopenssl-3.5.4.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
: "${NDK:?}" "${SRC:?}"
BIN=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
API=26
JOBS=$(nproc)

for ABI in "$@"; do
  case $ABI in
    arm64-v8a) TRIPLE=aarch64-linux-android; SSL=linux-aarch64 ;;
    armeabi-v7a) TRIPLE=armv7a-linux-androideabi; SSL=linux-armv4 ;;
    x86_64) TRIPLE=x86_64-linux-android; SSL=linux-x86_64 ;;
    *) echo "unknown abi $ABI" >&2; exit 1 ;;
  esac
  HOST=${TRIPLE/armv7a/arm}
  WORK=$SRC/build-$ABI
  rm -rf "$WORK"; mkdir -p "$WORK/openssl" "$WORK/aria2" "$WORK/lib"

  # رؤوس OpenSSL فقط؛ المكتبتان نفسهما من حزمة بايثون.
  (cd "$WORK/openssl" && "$SRC"/openssl-3.5.4/Configure $SSL no-tests >/dev/null && make build_generated >/dev/null)
  python3 -I "$ROOT/scripts/runtime_libs.py" "$ROOT/app/src/main/jniLibs/$ABI/libpython.xz.so" "$WORK/lib" libssl.so.3 libcrypto.so.3
  ln -s libssl.so.3 "$WORK/lib/libssl.so"; ln -s libcrypto.so.3 "$WORK/lib/libcrypto.so"

  (cd "$WORK/aria2" && "$SRC"/aria2-1.37.0/configure --host="$HOST" \
    CC="$BIN/${TRIPLE}${API}-clang" CXX="$BIN/${TRIPLE}${API}-clang++" AR="$BIN/llvm-ar" RANLIB="$BIN/llvm-ranlib" \
    CFLAGS="-Os -ffunction-sections -fdata-sections" CXXFLAGS="-Os -ffunction-sections -fdata-sections" \
    LDFLAGS="-static-libstdc++ -Wl,--gc-sections -Wl,-z,max-page-size=16384" \
    OPENSSL_CFLAGS="-I$WORK/openssl/include -I$SRC/openssl-3.5.4/include" OPENSSL_LIBS="-L$WORK/lib -lssl -lcrypto" \
    ZLIB_CFLAGS=" " ZLIB_LIBS="-lz" \
    --with-openssl --without-gnutls --without-libnettle --without-libgmp --without-libgcrypt \
    --without-libxml2 --without-libexpat --without-libcares --without-sqlite3 --without-libssh2 \
    --disable-nls --disable-metalink --disable-websocket >configure.log && make -j"$JOBS" >make.log 2>&1) || { tail -30 "$WORK"/aria2/make.log "$WORK"/aria2/configure.log; exit 1; }

  "$BIN/llvm-strip" -o "$ROOT/app/src/main/jniLibs/$ABI/libaria2.so" "$WORK/aria2/src/aria2c"
  ls -l "$ROOT/app/src/main/jniLibs/$ABI/libaria2.so"
done
