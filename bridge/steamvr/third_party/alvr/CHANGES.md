# Code taken from ALVR

Source: https://github.com/alvr-org/ALVR, commit 4401c90e11bc73bd115bde46a198892f93cf7829 (v21.0.0-dev17 nightly). Licence: MIT (see LICENSE;
the capture layer also carries Arm's copyright, see layer/LICENSE).

Copied: `alvr/server_openvr/cpp` (as `driver/`, without the Windows and macOS platform code and AMF) and the
C++ of `alvr/vulkan_layer` (as `layer/`). ALVR's Rust code is not used; `src/core.cpp` takes its place.

Changes made here:
- `layer/util/pose.cpp`: replaced. The original finds the frame's head pose by looking for a function name in
  SteamVR's compositor; SteamVR 2.19 ships without those names. Ours scans the calling thread's stack instead.
- `layer/layer/layer.cpp`: layer name `VK_LAYER_SKYGLASS_capture` (so an installed ALVR does not clash).
- `layer/wsi/headless/swapchain.cpp`, `driver/platform/linux/CEncoder.cpp`: socket name `skyglass-ipc`.
- `driver/platform/linux/EncodePipeline.cpp`: software fallback removed together with `EncodePipelineSW.*`
  (it needs x264, which is GPL).
- `layer/layer/alvr_x86_64.json` removed; our manifest is `layer_manifest.json`.

`third_party/ffmpeg/patches` are ALVR's FFmpeg patches (`alvr/xtask/patches`), applied by `build-deps.sh`.
