#!/usr/bin/env bash
set -euo pipefail

FFMPEG_VERSION=7.1.6
FFMPEG_SHA256=d1406dea139dba8b99409d78222272fe25fe30cc5dad7e11c70874f45e4ed17f
LAME_VERSION=3.100
LAME_SHA256=ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e
NDK_VERSION=29.0.14206865
API=24

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$ROOT/android/app/src/main/jniLibs/arm64-v8a"
WORK="${WORK:-$(mktemp -d)}"
JOBS="${JOBS:-$(($(nproc) > 4 ? $(nproc) - 4 : 1))}"
NDK="${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/$NDK_VERSION}"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CC="$BIN/aarch64-linux-android$API-clang"

[[ -x "$CC" ]] || { echo "NDK $NDK_VERSION not found. Install it with: sdkmanager 'ndk;$NDK_VERSION'" >&2; exit 1; }

echo "Work: $WORK"
mkdir -p "$WORK" "$OUT"
cd "$WORK"

fetch() {
  [[ -f "$2" ]] || curl -sSfL "$1" -o "$2"
  echo "$3  $2" | sha256sum -c -
}
fetch "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.xz" "ffmpeg-$FFMPEG_VERSION.tar.xz" "$FFMPEG_SHA256"
fetch "https://downloads.sourceforge.net/project/lame/lame/$LAME_VERSION/lame-$LAME_VERSION.tar.gz" "lame-$LAME_VERSION.tar.gz" "$LAME_SHA256"
[[ -d "lame-$LAME_VERSION" ]] || tar xf "lame-$LAME_VERSION.tar.gz"
[[ -d "ffmpeg-$FFMPEG_VERSION" ]] || tar xf "ffmpeg-$FFMPEG_VERSION.tar.xz"

if [[ ! -f "$WORK/prefix/lib/libmp3lame.a" ]]; then
  (
    cd "lame-$LAME_VERSION"
    AR="$BIN/llvm-ar" RANLIB="$BIN/llvm-ranlib" CFLAGS="-O2 -fPIC" ./configure -q \
      --host=arm-linux --prefix="$WORK/prefix" \
      --disable-shared --enable-static --disable-frontend --disable-decoder --disable-gtktest
    make -s -j"$JOBS" install
  )
fi

SRC="$WORK/ffmpeg-$FFMPEG_VERSION"
AUDIO_DECODERS="$(
  sed -n '/\/\* audio codecs \*\//,/\/\* subtitles \*\//p' "$SRC/libavcodec/allcodecs.c" |
    sed -n 's/^extern const FFCodec ff_\(.*\)_decoder;.*/\1/p' | paste -sd,
)"

build() {
  local tool="$1"
  shift
  mkdir -p "$WORK/build-$tool"
  cd "$WORK/build-$tool"
  "$SRC/configure" \
    --target-os=android --arch=aarch64 --enable-cross-compile \
    --cc="$CC" --ar="$BIN/llvm-ar" --nm="$BIN/llvm-nm" --ranlib="$BIN/llvm-ranlib" --strip="$BIN/llvm-strip" \
    --extra-cflags="-I$WORK/prefix/include" --extra-ldflags="-L$WORK/prefix/lib" \
    --enable-pic --enable-static --disable-shared \
    --disable-autodetect --disable-doc --disable-debug --disable-network \
    --disable-programs --enable-"$tool" --disable-avdevice --disable-everything \
    --enable-zlib --enable-demuxers --enable-parsers \
    --enable-protocol=file,pipe,fd,concat,data \
    "$@"
  make -s -j"$JOBS" "$tool"
  "$BIN/llvm-strip" -o "$OUT/lib$tool.so" "$tool"
}

build ffprobe --disable-avfilter --disable-swscale --disable-swresample

build ffmpeg \
  --enable-libmp3lame \
  --enable-decoder="$AUDIO_DECODERS,mjpeg,png,webp,gif,bmp" \
  --enable-encoder=libmp3lame,flac,pcm_s16le,png,mjpeg \
  --enable-muxers \
  --enable-bsf=aac_adtstoasc,mjpeg2jpeg,null,setts \
  --enable-filter=aresample,aformat,anull,atrim,volume,scale,format,null,trim,crop,copy

ls -l "$OUT"
