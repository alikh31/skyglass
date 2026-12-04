#!/bin/bash
# Builds the connector's FFmpeg into build/deps (run inside the build container, from bridge/steamvr).
# A private, patched FFmpeg is needed: handing Vulkan frames to NVENC fails with stock FFmpeg (patch 0001),
# and the VAAPI patches are needed for the AMD/Intel path. Same recipe as ALVR's, minus the GPL options, so
# the result is LGPL. Pinned versions: FFmpeg n8.1, nv-codec-headers n12.1.14.0, Vulkan-Headers 1.4.338.
set -e
HERE=$(cd "$(dirname "$0")" && pwd); DEPS=$HERE/build/deps; PREFIX=$DEPS/prefix
[ -f "$PREFIX/lib/libavcodec.a" ] && { echo "deps already built"; exit 0; }
mkdir -p "$DEPS" "$PREFIX/lib/pkgconfig" && cd "$DEPS"
get() { [ -d "$2" ] || { curl -sSL --fail -o dl.zip "$1" && unzip -q dl.zip && rm dl.zip; }; }
get https://github.com/KhronosGroup/Vulkan-Headers/archive/refs/tags/v1.4.338.zip Vulkan-Headers-1.4.338
mkdir -p "$PREFIX/include" && cp -r Vulkan-Headers-1.4.338/include/* "$PREFIX/include/"
printf 'prefix=%s\nincludedir=${prefix}/include\nName: vulkan\nDescription: Vulkan headers\nVersion: 1.4.338\nCflags: -I${includedir}\nLibs: -lvulkan\n' "$PREFIX" > "$PREFIX/lib/pkgconfig/vulkan.pc"
get https://github.com/FFmpeg/nv-codec-headers/archive/refs/tags/n12.1.14.0.zip nv-codec-headers-n12.1.14.0
make -s -C nv-codec-headers-n12.1.14.0 install PREFIX="$PREFIX" >/dev/null
get https://codeload.github.com/FFmpeg/FFmpeg/zip/n8.1 FFmpeg-n8.1
cd FFmpeg-n8.1
[ -f .patched ] || { for p in "$HERE"/third_party/ffmpeg/patches/*.patch; do patch -s -p1 < "$p"; done; touch .patched; }
PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig" ./configure --prefix="$PREFIX" --enable-static --disable-shared --enable-pic \
  --disable-programs --disable-doc --disable-avdevice --disable-avformat --disable-swresample --disable-swscale \
  --disable-network --disable-everything --enable-vulkan --enable-libdrm \
  --enable-encoder=h264_vaapi --enable-encoder=hevc_vaapi --enable-hwaccel=h264_vaapi --enable-hwaccel=hevc_vaapi \
  --enable-filter=scale_vaapi --enable-encoder=h264_nvenc --enable-encoder=hevc_nvenc >/dev/null
make -s -j"${JOBS:-8}" >/dev/null && make -s install >/dev/null
echo "deps built in $PREFIX"
