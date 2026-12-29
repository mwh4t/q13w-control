#!/bin/sh
set -eu
umask 077

for f in /data/opt/quasar-bridge/runtime.env /data/opt/q13w-mini3/local.env; do
  if [ -f "$f" ]; then
    set -a
    # shellcheck disable=SC1090
    . "$f"
    set +a
  fi
done

export Q13W_MCP_LISTEN="${Q13W_MCP_LISTEN:-127.0.0.1:8766}"
export Q13W_AUDIO_LISTEN="${Q13W_AUDIO_LISTEN:-:48001}"
export Q13W_AUDIO_DEVICE="${Q13W_AUDIO_DEVICE:-speakers}"
export Q13W_AUDIO_BUFFER_US="${Q13W_AUDIO_BUFFER_US:-100000}"
export Q13W_AUDIO_PERIOD_US="${Q13W_AUDIO_PERIOD_US:-20000}"
export Q13W_AUDIO_PREBUF="${Q13W_AUDIO_PREBUF:-6}"
export Q13W_AUDIO_IDLE_MS="${Q13W_AUDIO_IDLE_MS:-3000}"
export GOMAXPROCS=1
export GOMEMLIMIT=16MiB

exec /data/opt/q13w-mini3/q13w-mini3
