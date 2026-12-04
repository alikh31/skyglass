#!/bin/bash
# Sky Glass SteamVR connector:  install.sh install | uninstall | status
# install: copies this folder to ~/.local/share/skyglass/steamvr and registers it with SteamVR as a driver.
# Nothing needs root. SteamVR's own files are only touched when SteamVR starts through the launch option.
set -e
HERE=$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd); . "$HERE/scripts/common.sh"
VRPATH="${XDG_CONFIG_HOME:-$HOME/.config}/openvr/openvrpaths.vrpath"
B="$STEAMVR_DIR/bin/linux64"
register() { # $1 = add | remove
  [ -f "$VRPATH" ] || { echo "SteamVR has not been started yet on this account ($VRPATH is missing). Start it once, close it, then run this again."; exit 1; }
  ACTION=$1 DIR="$INSTALL_DIR" VRPATH="$VRPATH" python3 - <<'PY'
import json, os
p, d = os.environ["VRPATH"], os.environ["DIR"]
s = json.load(open(p)); e = [x for x in (s.get("external_drivers") or []) if x != d]
if os.environ["ACTION"] == "add": e.append(d)
s["external_drivers"] = e or None
json.dump(s, open(p, "w"), indent=2)
PY
}
case "$1" in
  install)
    [ -d "$STEAMVR_DIR" ] || { echo "SteamVR not found in $STEAMVR_DIR. Install it in Steam, or set steam_dir in $CONF."; exit 1; }
    pgrep -x vrserver >/dev/null && { echo "SteamVR is running. Close it first."; exit 1; }
    mkdir -p "$INSTALL_DIR" "$(dirname "$CONF")"
    for d in bin layer scripts; do rm -rf "$INSTALL_DIR/$d"; cp -r "$HERE/$d" "$INSTALL_DIR/"; done
    cp "$HERE"/driver.vrdrivermanifest "$HERE"/*.md "$HERE"/*.txt "$INSTALL_DIR/" 2>/dev/null || true
    [ -f "$CONF" ] || cp "$HERE/bridge.conf.example" "$CONF"
    register add
    echo "Installed in $INSTALL_DIR"
    echo "Settings: $CONF"
    echo
    echo "Last step, in Steam: Library > SteamVR > Properties > General > Launch Options, enter:"
    echo "    $INSTALL_DIR/scripts/steamvr-launch.sh %command%"
    ;;
  uninstall)
    pgrep -x vrserver >/dev/null && { echo "SteamVR is running. Close it first."; exit 1; }
    if [ -L "$B/vrcompositor" ] && [ -f "$B/vrcompositor.real" ]; then rm "$B/vrcompositor"; mv "$B/vrcompositor.real" "$B/vrcompositor"; echo "SteamVR's compositor restored"; fi
    [ -f "$VRPATH" ] && register remove
    rm -rf "$INSTALL_DIR"
    echo "Removed. Now delete the SteamVR launch option in Steam. Settings in $CONF and SteamVR's steamvr.vrsettings are left as they are."
    ;;
  status)
    if [ -d "$INSTALL_DIR/bin" ]; then echo "installed: $INSTALL_DIR"; else echo "not installed"; fi
    if [ -L "$B/vrcompositor" ]; then echo "compositor: wrapped -> $(readlink "$B/vrcompositor")"; else echo "compositor: stock"; fi
    if grep -q "$INSTALL_DIR" "$VRPATH" 2>/dev/null; then echo "driver: registered with SteamVR"; else echo "driver: not registered"; fi
    L="${XDG_STATE_HOME:-$HOME/.local/state}/skyglass"
    if [ -f "$L/pairing-code" ]; then echo "pairing code: $(cat "$L/pairing-code")  (log: $L/bridge.log)"; fi
    ;;
  *) sed -n 2,4p "$0" ;;
esac
