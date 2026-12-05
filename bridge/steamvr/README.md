# Sky Glass SteamVR connector (experimental)

Shows SteamVR on the glasses: SteamVR sees a virtual headset, and the picture goes to the Sky Glass app on the
phone as a viewport source (see `docs/SOURCE-CONTRACT.md`). One SteamVR driver and one Vulkan capture layer;
no other program runs.

**Status: experimental. Linux only. Verified on one machine** (Ubuntu 24.04, X11, NVIDIA RTX 5090 with driver
580 next to an AMD integrated GPU, SteamVR 2.19.6). The AMD/Intel encoder path (VAAPI) has never been run.

## What you need

- Linux with SteamVR installed and started once.
- A GPU with hardware H.264 encoding: NVIDIA (NVENC) or VAAPI. There is no software encoder.
- A display connected to the machine. With no monitor attached, Steam and SteamVR crashed on the test machine.
- Phone and PC on the same network.

## Install

Download `skyglass-steamvr-<version>-linux-x86_64.tar.gz` from the releases page, unpack it, then:

```
./scripts/install.sh install
```

It copies the files to `~/.local/share/skyglass/steamvr`, registers the driver with SteamVR and prints one line to
paste into Steam (Library > SteamVR > Properties > General > Launch Options). Start SteamVR from Steam.

On a machine with two graphics chips, set `gpu = nvidia` in `~/.config/skyglass/bridge.conf`.

In the app: Sources > enter address, `<PC address>:8797`, with the pairing code shown by
`./scripts/install.sh status`. Set 3D output to Full SBS.

To remove: `./scripts/install.sh uninstall`, then delete the launch option.

## What the launch option changes

SteamVR is started outside Steam's container (the capture layer cannot work inside it), its `vrcompositor` is
replaced by a wrapper that loads the capture layer (the original is kept as `vrcompositor.real` and restored
by uninstall), and these SteamVR settings are written on every start: wait-for-present off, no pause on
standby, no frame throttling, no motion smoothing.

## Controls

The phone is the right-hand controller: point it to aim, press the pad for the trigger. With "Controller
buttons" turned on in the app's settings the phone shows a thumbstick and Trigger, Grip, Menu, A, B and
Stick click instead of the pad (Menu is the right controller's system button, which opens the SteamVR
dashboard). The on-screen controller has been checked with a test client but not yet in a game. A gamepad keeps working as a plain gamepad in games that support
one. Optionally `gamepad = /dev/input/js0` maps an Xbox-style gamepad onto both VR controllers' buttons and
sticks; this is untested beyond one short trial.

## Known limits

- Head rotation only; the head's position is fixed.
- The app draws its own pointer beam on top of SteamVR's laser.
- Pairing is a short code over plain WebSocket on the local network. It is not a security boundary.
- A SteamVR update restores the stock compositor until SteamVR is next started through the launch option.
- Steam can count SteamVR as still running after a crash; quit Steam fully if SteamVR will not start again.

## Settings and log

`~/.config/skyglass/bridge.conf` (see `bridge.conf.example`); log in `~/.local/state/skyglass/bridge.log`.

## Build

```
bridge/steamvr/build-in-container.sh        # from the repository root; needs Docker
```

or, on Ubuntu 24.04 with `build-essential pkg-config xxd nasm curl unzip patch libvulkan-dev libdrm-dev
libva-dev libx11-dev libxrandr-dev`: `cd bridge/steamvr && ./build-deps.sh && make`. The result is
`bridge/steamvr/dist/skyglass`.

## Where the code comes from

The virtual headset and controllers, the capture layer and the encoder come from
[ALVR](https://github.com/alvr-org/ALVR) (MIT); see `third_party/alvr/CHANGES.md` for the commit and our changes.
`src/core.cpp` replaces ALVR's own core and network protocol. Also included: the OpenVR SDK's headers and
client library (BSD-3-Clause) and a statically linked FFmpeg (LGPL 2.1 or later, see
`third_party/ffmpeg/NOTICE.md`).
