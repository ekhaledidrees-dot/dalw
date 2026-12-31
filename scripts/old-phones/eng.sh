#!/usr/bin/env bash
set -uo pipefail
S=/build/old/src; export NDK=/build/ffbuild/android-ndk-r27c; B=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin; J=/build/old/jni
ABI=$1; case $ABI in armeabi-v7a) T=armv7a-linux-androideabi; H=arm-linux-androideabi;; x86_64) T=x86_64-linux-android; H=$T;; esac
INC=; [ $ABI = armeabi-v7a ] && INC="-D_FILE_OFFSET_BITS=64 -include /build/old/compat.h"; mkdir -p $J/$ABI; CC=$B/${T}21-clang; CXX=$B/${T}21-clang++
# quickjs
W=/build/old/b/qjs-$ABI; rm -rf $W; cmake -S $S/quickjs-0.11.0 -B $W -G Ninja -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake -DANDROID_ABI=$ABI -DANDROID_PLATFORM=android-21 -DCMAKE_BUILD_TYPE=MinSizeRel -DQJS_BUILD_LIBC=ON >$W.log 2>&1 && ninja -C $W qjs_exe >>$W.log 2>&1 && $B/llvm-strip $W/qjs -o $J/$ABI/libqjs.so && echo "qjs ok" || tail -15 $W.log
# aria2
W=/build/old/b/aria-$ABI; rm -rf $W; mkdir -p $W; D=$S/dep/$H
(cd $W && $S/aria2-1.37.0/configure --host=$H CC=$CC CXX=$CXX AR=$B/llvm-ar RANLIB=$B/llvm-ranlib CFLAGS="-Os -ffunction-sections -fdata-sections" CXXFLAGS="-Os -ffunction-sections -fdata-sections $INC" LDFLAGS="-static-libstdc++ -Wl,--gc-sections -Wl,-z,max-page-size=16384" OPENSSL_CFLAGS="-I$D/include" OPENSSL_LIBS="-L$D/lib -lssl_python -lcrypto_python" ZLIB_CFLAGS=" " ZLIB_LIBS="-lz" --with-openssl --without-gnutls --without-libnettle --without-libgmp --without-libgcrypt --without-libxml2 --without-libexpat --without-libcares --without-sqlite3 --without-libssh2 --disable-nls --disable-metalink --disable-websocket >c.log && make -j2 >m.log 2>&1) && $B/llvm-strip -o $J/$ABI/libaria2.so $W/src/aria2c && echo "aria ok" || { tail -5 $W/c.log; grep -m12 -iE "error" $W/m.log; }
