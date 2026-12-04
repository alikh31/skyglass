#!/bin/bash
# SteamVR launch option (install.sh prints the exact line). Steam starts SteamVR through this script: outside
# Steam's container, which the capture layer needs, and with the compositor wrapped.
HERE=$(dirname "$(readlink -f "$0")"); . "$HERE/common.sh"
B="$STEAMVR_DIR/bin/linux64"
# After a SteamVR update vrcompositor is the real program again: keep it as .real and put the wrapper back.
if [ -f "$B/vrcompositor" ] && [ ! -L "$B/vrcompositor" ]; then mv -f "$B/vrcompositor" "$B/vrcompositor.real"; fi
ln -sfn "$INSTALL_DIR/scripts/vrcompositor-wrapper.sh" "$B/vrcompositor"
SETTINGS="$STEAM_DIR/config/steamvr.vrsettings" python3 - <<'PY'
import json, os
p = os.environ["SETTINGS"]
try: s = json.load(open(p))
except Exception: s = {}
v = s.setdefault("steamvr", {})
# SteamVR's wait-for-present crashed inside the NVIDIA driver through the capture layer (SteamVR 2.19).
v["disableLinuxWaitForPresent"] = True
# A still head must not pause the compositor, and a slow game must not be throttled to a third of the rate.
v["pauseCompositorOnStandby"] = False; v["standbyAppRunningTimeout"] = 86400; v["standbyNoAppTimeout"] = 86400
v["framesToThrottle"] = 0; v["additionalFramesToPredict"] = 0; v["motionSmoothing"] = False
# SteamVR blocks a driver after a compositor crash; clear that so the next start works.
s.get("driver_skyglass", {}).pop("blocked_by_safe_mode", None)
json.dump(s, open(p, "w"), indent=3)
PY
nvidia_env
exec "$STEAMVR_DIR/bin/vrmonitor.sh"
