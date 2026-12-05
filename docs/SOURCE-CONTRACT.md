# Sky Glass remote source contract, version 1

A *source* is a program on the same network that gives the glasses something to show. The phone app
(the *client*) connects to the source; the source pushes content and receives pointer and head-pose
events. Reference implementation: `tools/source/test_source.py` (Python, standard library only).
Client implementation: `RemoteSource`, `SourceProtocol`, `WsClient`.

Status: **kinds `pano` and `viewport` are implemented** (viewport as JPEG/PNG frames or H.264 video).
Kind `scene` is planned and described at the end; its messages are not final.

## Address and pairing

```
ws://HOST:PORT/PATH?code=PAIRING_CODE&name=DISPLAY_NAME
```

- Plain WebSocket (RFC 6455), no TLS. The client only connects to addresses on the local network
  (private IPv4 ranges, link-local, loopback, IPv6 unique-local) and refuses anything else.
- `code`: a short pairing code chosen by the source and shown to the user. The client sends it in `hello`;
  the source must refuse a wrong code. `name`: the title shown in the app's source list.
- A QR code carries the same address, either as `ws://...` or as `skyglass://HOST:PORT/...`.
  Typed by hand, `HOST:PORT` is enough; the app asks for the code separately.

## Messages

Text messages are JSON objects with a `type`. Binary messages carry image data and are always announced by
the text message before them. Unknown types and unknown fields must be ignored by both sides.

### Client → source

`hello`, first message after connecting:

```json
{"type":"hello","protocol":1,"client":"skyglass","code":"4821",
 "display":{"width":1920,"height":1080,"fovH":47.4,"fovV":27.4,"refreshHz":120,"stereo":false},
 "accepts":["pano","viewport"]}
```

`display` describes one eye's view. `stereo` says whether the app currently shows a separate image per eye
(the user's "3D output" setting); otherwise both eyes get the left-eye image of stereo content.

`pointer`, when the user moves or presses the pointer (moves are sent at most 30 times a second):

```json
{"type":"pointer","event":"move|down|up|click","yaw":31.2,"pitch":4.5,"down":false,"u":0.5867,"v":0.475}
```

`yaw` and `pitch` are the pointer's direction in degrees: yaw clockwise seen from above, pitch up from the
horizon, in the same frame as `pose`. `u`,`v` are the position in the current panorama image (0,0 = top
left) and are absent when the pointer is outside it.

`pose`, the head orientation, sent only if the source asked for it with `poseHz`:

```json
{"type":"pose","t":1764690000000,"q":[0.7071,0.7071,0,0],"yaw":28.0,"pitch":-3.1,"roll":0.4}
```

`q` is the head orientation as a unit quaternion (w, x, y, z) that turns camera axes (x right, y up,
z backwards) into world axes (x east, y north, z up); the camera looks along its −z. `yaw`, `pitch`, `roll`
are the same orientation in degrees for convenience (`roll` positive with the right ear down). `t` is the
phone's clock in milliseconds.

`input`, the phone's on-screen controller, sent when the user has turned it on and something changed (at most
as often as poses). It always carries the whole state:

```json
{"type":"input","stick":[0.42,-0.8],"buttons":["a","grip"]}
```

`stick` is the thumbstick, x then y, from -1 to 1 with right and up positive. `buttons` lists what is held:
`a`, `b`, `grip`, `menu`, `stick` (the thumbstick pressed in). The controller's trigger is not in here: it
arrives as `pointer` `down` and `up`, as before.

`prefer` (viewport sources, optional to honour): the horizontal angle the client would like the picture to cover.

```json
{"type":"prefer","fovH":85}
```

The client sends poses at a variable rate, so a source should keep rendering the last pose it received.
While the head stays inside a zone of the picture, a new pose goes out 2, 8 or 20 times a second depending
on how much of the zone has been used (under 40%, 40-75%, 75-100%); when the head leaves the zone, at once.
An unchanged pose is repeated every 0.5 s. The client derives the zone from the picture's spare angle and its measured latency:
zone = (picture angle − display angle) / 2 − head speed × latency, with 90°/s across and 60°/s up and down,
and asks with `prefer` for the angle that gives a zone of about ±8° × ±5°.

### Source → client

`welcome`, the answer to an accepted `hello`:

```json
{"type":"welcome","protocol":1,"name":"Test grid","kind":"pano","poseHz":0}
```

`error`, then close, when the source refuses (wrong code, unsupported protocol). The client shows the
reason and does not retry:

```json
{"type":"error","reason":"wrong pairing code"}
```

`pano`, followed by exactly one binary message with the image file:

```json
{"type":"pano","id":"room-3","projection":"equirect","stereo":"mono","format":"jpeg",
 "bytes":812345,"yaw":"view","fovH":360,"fovV":180}
```

| Field | Meaning |
|---|---|
| `projection` | `equirect` (the only one in version 1). |
| `stereo` | `mono`, `top-bottom` (left eye on top) or `left-right`. On a mono display the left eye's half is shown. |
| `format` | `jpeg` or `png`. Informational; the client detects the format from the data. |
| `bytes` | Length of the binary message that follows. |
| `yaw` | Where the image centre goes. `"view"`: where the user is looking when it arrives. `"keep"`: where the previous image was. A number: that heading in degrees. |
| `fovH`, `fovV` | Angle the image covers, degrees. 360 × 180 is a full sphere; smaller values give a partial panorama centred on `yaw` at the horizon. |

Black pixels are transparent on the glasses (the display adds light), so a source that wants the real
world to show through leaves those areas black. Images larger than the phone's texture limit (4096 or
8192 pixels on a side) are scaled down. A new `pano` replaces the previous one.

`frame` (kind `viewport`), followed by exactly one binary message with the image file:

```json
{"type":"frame","projection":"rect","stereo":"left-right","format":"jpeg","bytes":73543,
 "q":[0.7071,0.7071,0,0],"t":1764690000000,"fovH":70,"fovV":47.27}
```

Video: with `"format":"h264"` the binary message is one H.264 access unit in Annex B form (start codes), and
`"key":true` marks frames that carry the parameter sets and can be decoded without earlier ones (send one
at least every 2 s; the phone starts and recovers on key frames). No B-frames. The phone announces what it
can decode in `hello` as `"video":["h264"]`. Reference: `examples/unity/SkySource` (Unity + ffmpeg `h264_nvenc`).

The source renders its scene for a head pose it received and sends the picture with that pose's `q`
echoed back. `fovH`/`fovV` are the angles the picture covers (rectilinear projection, optical axis in the
centre) and should be wider than the glasses' view, because the phone keeps the picture fixed in the world
at pose `q` and lets the head move over it until the next frame arrives. `stereo` as for `pano`; for
stereo, render each eye from its own position (half the eye distance to each side along the camera's x
axis) with parallel axes. Set `poseHz` in `welcome` (30 is a good value) to receive poses.

## Connection rules

- The client reconnects with a growing delay (0.7 s to 5 s) after a lost connection, and sends `hello` again.
- Either side may send WebSocket pings; pongs are answered automatically.
- One client per connection; a source may serve several connections.

## Planned kinds (not final)

- **`scene`**: the source sends geometry, textures and shaders once, then small updates; the phone renders
  each eye itself at the display's rate, so head movement never waits for the network.
- **Stereo display**: today the user chooses "3D output" in Settings. Half SBS works on any phone (the
  glasses' own 3D Mode: Half SBS must be on). Full SBS (3840×1080) needs a phone that outputs that size.
