# FFmpeg

`driver_skyglass.so` contains FFmpeg (https://ffmpeg.org), version n8.1, linked statically and built without
GPL or non-free parts, so it is used under the GNU Lesser General Public License, version 2.1 or later.
FFmpeg's source is not modified except for the patches in `bridge/steamvr/third_party/ffmpeg/patches` of the
Sky Glass repository (taken from ALVR). To rebuild the library with a different FFmpeg, change `build-deps.sh`
in that directory and run the build again; it downloads the exact sources, applies the patches and links
them. Configure options are in `build-deps.sh`.
