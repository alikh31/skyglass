#!/bin/bash
# Stands in for SteamVR's vrcompositor (bin/linux64/vrcompositor becomes a symlink to this file; the real
# program is kept as vrcompositor.real). Loads the capture layer, then runs the real compositor.
HERE=$(dirname "$(readlink -f "$0")"); . "$HERE/common.sh"
export VK_LAYER_PATH="$INSTALL_DIR/layer"
export VK_INSTANCE_LAYERS=VK_LAYER_SKYGLASS_capture
export VK_LOADER_LAYERS_ENABLE=VK_LAYER_SKYGLASS_capture
export VK_LOADER_LAYERS_DISABLE='*'
export DISABLE_VK_LAYER_VALVE_steam_fossilize_1=1 DISABLE_MANGOHUD=1 DISABLE_VKBASALT=1 DISABLE_OBS_VKCAPTURE=1
nvidia_env
# SteamVR 2.19 waits for a process whose kernel name is exactly "vrcompositor", and that name comes from the
# file that is executed: run the real compositor through a symlink carrying the name.
mkdir -p "$INSTALL_DIR/comm" && ln -sfn "$STEAMVR_DIR/bin/linux64/vrcompositor.real" "$INSTALL_DIR/comm/vrcompositor"
exec -a "$0" "$INSTALL_DIR/comm/vrcompositor" "$@"
