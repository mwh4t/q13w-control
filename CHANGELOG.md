# changelog

## v1.1.0 - 2026-12-24

- added `AudioPlaybackCapture` + udp streaming (`AudioStreamer`, `ProjectionActivity`) so youtube, kinopoisk, vlc and airscreen play simultaneously on q13w speakers and yandex station mini 3
- added `mini3-rx/` static go receiver (`q13w-audio-rx`) with on-demand `aplay` and 3 s silence close
- added 3 audio modes (`both`, `alice`, `projector`) and separate `alice_volume` control in ui and mcp
- redesigned tv ui into a minimalist two-column obsidian panel with live telemetry and d-pad sliders
- lowered default `i2s0` sync delay to `75 ms` to match lan pcm latency

## v1.0.0 - 2026-12-24

- initial release: pure-java `HwBinder` wrapper for `IHwtvmw` (`delay_ms`, `volume`, `soft_mute`)
- bearer-protected `streamable_http` mcp server (`:8765/mcp`) with 5 tools and 20 russian federal tv channels
- foreground service with boot auto-start
