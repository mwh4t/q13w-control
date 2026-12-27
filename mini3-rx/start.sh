#!/bin/sh
set -eu
umask 077
ENV_FILE=/data/opt/quasar-bridge/runtime.env
if [ -f "$ENV_FILE" ]; then
  set -a
  # shellcheck disable=SC1090
  . "$ENV_FILE"
  set +a
fi
export Q13W_AUDIO_LISTEN="${Q13W_AUDIO_LISTEN:-:48001}"
export Q13W_AUDIO_DEVICE="${Q13W_AUDIO_DEVICE:-speakers}"
export Q13W_AUDIO_BUFFER_US="${Q13W_AUDIO_BUFFER_US:-80000}"
export Q13W_AUDIO_PERIOD_US="${Q13W_AUDIO_PERIOD_US:-20000}"
export Q13W_AUDIO_PREBUF="${Q13W_AUDIO_PREBUF:-5}"
export Q13W_AUDIO_IDLE_MS="${Q13W_AUDIO_IDLE_MS:-3000}"
export GOMAXPROCS=1
export GOMEMLIMIT=16MiB
exec /data/opt/q13w-audio-rx/q13w-audio-rx
