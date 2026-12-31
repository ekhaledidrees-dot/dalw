set -eu
HOST=$1; NDK=/build/ffbuild/android-ndk-r27c; B=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin; CT=${HOST/arm-linux/armv7a-linux}
W=/build/old/b/cr-$HOST; rm -rf $W; cp -r /build/old/src/pycryptodomex-*/ $W; cd $W
export CC=$B/${CT}21-clang; export LDSHARED="$CC -shared -Wl,-z,max-page-size=16384" CFLAGS="-Os -fPIC -I/build/old/o/$HOST/usr/include/python3.13" AR=$B/llvm-ar
python3 setup.py build >b.log 2>&1 || { tail -20 b.log; exit 1; }
D=$(ls -d build/lib*); find $D -name "*.so" | wc -l; find $D -name "_raw_aes*.so" | xargs file | cut -c1-160
for f in $(find $D -name "*.so"); do $B/llvm-strip $f; done; rm -rf ../../o/$HOST/cr; cp -r $D ../../o/$HOST/cr
