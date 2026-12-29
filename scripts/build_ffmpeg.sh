#!/usr/bin/env bash
# يبني ffmpeg صغيرًا فيه ما يستعمله دلو فقط، ويضعه في app/src/main/jniLibs/<abi>/libffmpeg.so
# الاستعمال: NDK=/path/to/ndk SRC=/path/to/sources scripts/build_ffmpeg.sh arm64-v8a armeabi-v7a
# مجلد SRC يحوي: FFmpeg-n7.1.2 وx264-stable وlame (3.99 أو 3.100) وdav1d (1.6.0). يلزم meson وninja.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
: "${NDK:?}" "${SRC:?}"
BIN=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
API=26
JOBS=$(nproc)
LAME=$(ls -d "$SRC"/*lame*/ | head -1)

for ABI in "$@"; do
  case $ABI in
    arm64-v8a) TRIPLE=aarch64-linux-android; ARCH=aarch64; CPU=armv8-a; EXTRA="" ;;
    armeabi-v7a) TRIPLE=armv7a-linux-androideabi; ARCH=arm; CPU=armv7-a; EXTRA="--enable-neon --enable-thumb" ;;
    x86_64) TRIPLE=x86_64-linux-android; ARCH=x86_64; CPU=x86-64; EXTRA="" ;;
    *) echo "unknown abi $ABI" >&2; exit 1 ;;
  esac
  HOST=${TRIPLE/armv7a/arm}
  OUT=$SRC/out/$ABI
  rm -rf "$OUT" "$SRC/build-$ABI"
  mkdir -p "$OUT" "$SRC/build-$ABI"
  export CC=$BIN/${TRIPLE}${API}-clang AR=$BIN/llvm-ar RANLIB=$BIN/llvm-ranlib STRIP=$BIN/llvm-strip NM=$BIN/llvm-nm
  SECTIONS="-ffunction-sections -fdata-sections -fPIC"

  cp -r "$LAME" "$SRC/build-$ABI/lame"
  # ملفات config القديمة في LAME لا تعرف أندرويد.
  cp "$SRC/x264-stable/config.sub" "$SRC/x264-stable/config.guess" "$SRC/build-$ABI/lame/"
  (cd "$SRC/build-$ABI/lame" && ./configure --host="$HOST" --prefix="$OUT" --enable-static --disable-shared --disable-frontend --disable-decoder CFLAGS="-O2 $SECTIONS" >/dev/null && make -j"$JOBS" >/dev/null 2>&1 && make install >/dev/null 2>&1)

  cp -r "$SRC/x264-stable" "$SRC/build-$ABI/x264"
  (cd "$SRC/build-$ABI/x264" && AS="$CC" && [ "$ARCH" = x86_64 ] && AS=nasm; AS="$AS" ./configure --host="$HOST" --prefix="$OUT" --enable-static --enable-pic --disable-cli --disable-opencl --bit-depth=8 --chroma-format=420 --extra-cflags="$SECTIONS" >/dev/null && make -j"$JOBS" >/dev/null 2>&1 && make install >/dev/null 2>&1)

  # مفكّ AV1 برمجي: الهواتف القديمة بلا مفكّ عتادي تحتاجه لتصغير الفيديو.
  case $ARCH in aarch64) FAMILY=aarch64 ;; arm) FAMILY=arm ;; *) FAMILY=x86_64 ;; esac
  cat > "$SRC/build-$ABI/cross.ini" <<INI
[binaries]
c = '$CC'
ar = '$AR'
strip = '$STRIP'
nasm = 'nasm'
[host_machine]
system = 'android'
cpu_family = '$FAMILY'
cpu = '$CPU'
endian = 'little'
INI
  meson setup "$SRC/build-$ABI/dav1d" "$SRC/dav1d" --cross-file "$SRC/build-$ABI/cross.ini" --prefix="$OUT" --libdir=lib --buildtype=release --default-library=static -Denable_tools=false -Denable_tests=false -Db_staticpic=true >/dev/null
  ninja -C "$SRC/build-$ABI/dav1d" install >/dev/null

  LINK="-Wl,--gc-sections -Wl,-z,max-page-size=16384"
  # نسخة x86_64 ساكنة تعمل على حاسوب البناء، فتُجرّب أوامر التطبيق نفسها دون هاتف.
  [ "$ABI" = x86_64 ] && LINK="$LINK -static"
  mkdir -p "$SRC/build-$ABI/ffmpeg"
  (cd "$SRC/build-$ABI/ffmpeg" && PKG_CONFIG_LIBDIR="$OUT/lib/pkgconfig" "$SRC"/FFmpeg-n7.1.2/configure \
    --pkg-config=pkg-config --pkg-config-flags=--static --target-os=android --arch=$ARCH --cpu=$CPU --enable-cross-compile --cc="$CC" --ar="$AR" --ranlib="$RANLIB" --strip="$STRIP" --nm="$NM" \
    --prefix="$OUT" --enable-pic --enable-small $EXTRA \
    --extra-cflags="-I$OUT/include $SECTIONS" --extra-ldflags="-L$OUT/lib $LINK" --extra-libs="-lm" \
    --disable-autodetect --enable-zlib --disable-network --disable-doc --disable-debug --disable-ffplay --disable-ffprobe \
    --disable-avdevice --disable-postproc --disable-everything \
    --enable-gpl --enable-libx264 --enable-libmp3lame --enable-libdav1d \
    --enable-protocol=file,pipe,fd,concat,crypto,data \
    --enable-demuxer=mov,matroska,mpegts,mpegps,mp3,aac,ogg,flac,wav,flv,avi,asf,amr,ac3,eac3,h264,hevc,m4v,concat,hls,image2,image_webp_pipe,image_jpeg_pipe,image_png_pipe,gif,srt,webvtt,ass,ffmetadata \
    --enable-muxer=mp4,mov,ipod,matroska,matroska_audio,webm,mp3,ogg,opus,flac,wav,adts,segment,mpegts,image2,mjpeg,srt,webvtt,ass,gif,null,ffmetadata,avi,flv,tgp,asf \
    --enable-decoder=libdav1d,wmav1,wmav2,wmapro,wmv1,wmv2,wmv3,vc1,msmpeg4v3,h264,hevc,vp8,vp9,mpeg4,mpeg2video,h263,flv,mjpeg,png,webp,gif,aac,aac_latm,mp3,mp3float,opus,vorbis,flac,ac3,eac3,alac,amrnb,amrwb,pcm_s16le,pcm_s16be,pcm_u8,pcm_f32le,srt,subrip,webvtt,ass,ssa,movtext \
    --enable-encoder=libx264,libmp3lame,aac,mjpeg,png,gif,movtext,srt,subrip,webvtt,ass,pcm_s16le,wrapped_avframe \
    --enable-parser=h264,hevc,vp8,vp9,av1,aac,aac_latm,mpegaudio,opus,vorbis,flac,ac3,mpeg4video,mpegvideo,mjpeg,png,webp,h263,gif \
    --enable-bsf=aac_adtstoasc,h264_mp4toannexb,hevc_mp4toannexb,vp9_superframe,vp9_superframe_split,extract_extradata,av1_frame_split,null,setts \
    --enable-filter=scale,format,aformat,aresample,anull,null,copy,fps,transpose,hflip,vflip,rotate,crop,trim,atrim,setpts,asetpts,volume,split,palettegen,paletteuse,overlay,concat \
    >configure.log && make -j"$JOBS" >make.log 2>&1) || { tail -n 30 "$SRC/build-$ABI/ffmpeg/ffbuild/config.log"; grep -m5 -iE "error" "$SRC/build-$ABI/ffmpeg/make.log"; exit 1; }
  mkdir -p "$ROOT/app/src/main/jniLibs/$ABI"
  "$STRIP" "$SRC/build-$ABI/ffmpeg/ffmpeg" -o "$ROOT/app/src/main/jniLibs/$ABI/libffmpeg.so"
  ls -l "$ROOT/app/src/main/jniLibs/$ABI/libffmpeg.so"
done
