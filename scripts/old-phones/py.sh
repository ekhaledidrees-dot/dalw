#!/usr/bin/env bash
# يبني بايثون 3.13 لأندرويد 5 (API 21). الاستعمال: py.sh HOST
set -euo pipefail
HOST=$1; S=/build/old/src; NDK=/build/ffbuild/android-ndk-r27c; B=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
CT=${HOST/arm-linux/armv7a-linux}; P=$S/dep/$HOST; W=/build/old/b/py-$HOST; O=/build/old/o/$HOST
rm -rf $W $O; mkdir -p $W $O; cd $W
export CC=$B/${CT}21-clang CXX=$B/${CT}21-clang++ AR=$B/llvm-ar NM=$B/llvm-nm RANLIB=$B/llvm-ranlib READELF=$B/llvm-readelf STRIP=$B/llvm-strip
export CFLAGS="-D__BIONIC_NO_PAGE_SIZE_MACRO -I$P/include -ffunction-sections -fdata-sections" LDFLAGS="-L$P/lib -Wl,--no-rosegment -Wl,-z,max-page-size=16384 -Wl,--no-undefined -Wl,--gc-sections -lm"
[ $HOST = arm-linux-androideabi ] && CFLAGS="$CFLAGS -march=armv7-a -mthumb"
export PKG_CONFIG="pkg-config --define-prefix" PKG_CONFIG_LIBDIR=$P/lib/pkgconfig
$S/Python-3.13.11/configure --host=$HOST --build=$($S/Python-3.13.11/config.guess) --with-build-python=$(which python3) --without-ensurepip --enable-shared --without-static-libpython --with-openssl=$P --disable-test-modules --prefix=$O/usr ac_cv_file__dev_ptmx=no ac_cv_file__dev_ptc=no >c.log 2>&1
make -j2 >m.log 2>&1; make install >i.log 2>&1
cat > l.c <<'C'
#include <Python.h>
int main(int c,char**v){return Py_BytesMain(c,v);}
C
$CC -Os -fPIE -pie -I$O/usr/include/python3.13 l.c -o $O/libpython.so -L$O/usr/lib -lpython3.13 -Wl,-z,max-page-size=16384; $STRIP $O/libpython.so
echo "OK $HOST"; grep -A12 "The necessary bits\|Failed to build" m.log || true
