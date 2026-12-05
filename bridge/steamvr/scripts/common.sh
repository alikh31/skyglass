# Shared by the connector's scripts. Settings come from ~/.config/skyglass/bridge.conf (key = value).
CONF="${XDG_CONFIG_HOME:-$HOME/.config}/skyglass/bridge.conf"
conf() { [ -f "$CONF" ] || return 0; sed -n "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*//p" "$CONF" | tail -1 | sed 's/[[:space:]]*$//'; }
STEAM_DIR="$(conf steam_dir)"; STEAM_DIR="${STEAM_DIR/#\~/$HOME}"; : "${STEAM_DIR:=$HOME/.steam/steam}"
STEAMVR_DIR="$STEAM_DIR/steamapps/common/SteamVR"
INSTALL_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/skyglass/steamvr"
GPU="$(conf gpu)"
nvidia_env() {
  # On machines with two graphics chips SteamVR must be told to use the NVIDIA one.
  if [ "$GPU" = nvidia ]; then
    export __GLX_VENDOR_LIBRARY_NAME=nvidia __NV_PRIME_RENDER_OFFLOAD=1 VK_DRIVER_FILES=/usr/share/vulkan/icd.d/nvidia_icd.json
  fi
}
