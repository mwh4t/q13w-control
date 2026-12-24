<div align="center">

# q13w-control

dual audio (built-in speakers + yandex station mini 3), 20 russian federal tv channels and voice control via mcp for touyinger q13w

![android](https://img.shields.io/badge/android-10%2B%20(api%2029--31)-34d399)
![go](https://img.shields.io/badge/go-1.22%2B-00add8)
![license](https://img.shields.io/badge/license-mit-7d828c)

</div>

## how it works

```mermaid
flowchart LR
    A["youtube / kinopoisk / vlc"] --> B["q13w i2s0 (0-250 ms dsp delay)"]
    A --> C["AudioPlaybackCapture (48 khz pcm)"]
    C -- "udp :48001 (auth tag)" --> D["q13w-audio-rx on mini 3"]
    D --> E["alsa speakers"]
    F["quasar-bridge + gemini"] -- "mcp :8765/mcp (bearer)" --> G["q13w-control service"]
```

bluetooth a2dp is bypassed on purpose: touyinger q13w's stock `VnAudioManager` routes normal android apps straight to bluetooth and adds ~350-450 ms lag, past the 250 ms ceiling of the hisilicon `i2s0` hardware dsp. capturing playback pcm over lan keeps mini 3 latency around ~60-85 ms, so both outputs align cleanly with the hardware delay slider.

## features

- **three output modes** - `оба` (projector + mini 3), `алиса` (mini 3 only), `проектор` (projector only)
- **live sync tuning** - hardware `i2s0` delay (`0-250 ms`) via pure-java `HwBinder` to `vendor.huanglong.hardware.hwtvmw@1.0::IHwtvmw` (no root, no `libim_tv_jni.so`)
- **separate volumes** - projector speakers (`0-100`) and mini 3 stream (`0-100`)
- **built-in sync test** - 5 short 900 hz clicks through the same `USAGE_MEDIA` pipeline as youtube and kinopoisk
- **silent auto-start** - foreground service starts on boot; with `PROJECT_MEDIA allow` granted once over adb, capture starts without any popup
- **lan mcp server** - bearer-authenticated `streamable_http` endpoint on `:8765/mcp` for `quasar-bridge`:
  - `open_tv_channel` - 20 russian federal tv channels via `ru.kinopoisk.tv` (`kpatv://tv?channel_id=...`)
  - `open_app` - `youtube`, `kinopoisk`, `tv`, `vlc`, `airscreen`, `hdmi`, `bluetooth`, `light`, `keystone`, `home`, `control`
  - `set_dual_audio` - switch mode (`both` / `alice` / `projector`), delay and volumes
  - `set_volume` - projector media volume (`up`, `down`, `mute`, `unmute`, `set`)
  - `get_status` - live capture state, packet counter, `i2s0` delay and gain
- **lightweight receiver** - static go binary (`q13w-audio-rx`) on mini 3; opens `aplay` on demand and closes it after 3 s of silence so tts and `mini3-eq` keep working

## quick start

<details>
<summary><b>1. mini 3 receiver</b></summary>

```sh
cd mini3-rx
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o q13w-audio-rx .
```

copy `q13w-audio-rx` and `start.sh` to `/data/opt/q13w-audio-rx/`, put `S99zq13waudio` into `/etc/init.d/` (under `mount -o remount,rw /` then `sync` and `remount,ro /`), make sure `Q13W_MCP_TOKEN` is set in `/data/opt/quasar-bridge/runtime.env`, and run:

```sh
/etc/init.d/S99zq13waudio start
```
</details>

<details>
<summary><b>2. android apk</b></summary>

```sh
BT="$ANDROID_SDK_ROOT/build-tools/35.0.0" \
PLATFORM="$ANDROID_SDK_ROOT/platforms/android-35/android.jar" \
bash android/build.sh /tmp/Q13W-Control.apk
```

without `BT`, `build.sh` can use cached gradle jars (`aapt2`, `android.jar`, `r8.jar`, `apksig-*.jar`) and `RES_PLATFORM=/path/to/framework-res.apk`. the signing keystore is kept outside the repo in `~/Library/Application Support/hackalice/q13w-control/` (override with `KEY_DIR`).

install and grant one-time capture permissions over temporary adb:

```sh
adb install -r /tmp/Q13W-Control.apk
adb shell pm grant local.q13w.control android.permission.RECORD_AUDIO
adb shell appops set local.q13w.control PROJECT_MEDIA allow
adb shell am start -n local.q13w.control/.MainActivity
```

close adb after setup if you don't need it.
</details>

<details>
<summary><b>3. quasar-bridge mcp</b></summary>

add `Q13W_MCP_TOKEN=<token>` to `/data/opt/quasar-bridge/runtime.env`, then add this entry under `assistant_tools.mcp_servers` in `config.json`:

```json
{
  "name": "q13w",
  "transport": "streamable_http",
  "url": "http://192.168.1.239:8765/mcp",
  "bearer_token_env": "Q13W_MCP_TOKEN",
  "allowed_tools": [
    "open_tv_channel",
    "open_app",
    "set_dual_audio",
    "set_volume",
    "get_status"
  ],
  "timeout_ms": 10000,
  "max_result_chars": 4000
}
```

validate with `quasar-bridge -config config.json -check-mcp`.
</details>

## security

- mcp requires `Authorization: Bearer <token>` (constant-time compare); `/health` exposes no secrets
- udp audio packets carry a 4-byte `sha256(token)` tag; invalid packets are dropped
- no keys, tokens or mac addresses are stored in this repository

## license

mit - see [LICENSE](LICENSE)
