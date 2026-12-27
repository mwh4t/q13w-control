<div align="center">

# q13w-control

двойной звук (проектор + яндекс станция мини 3), 20 федеральных тв-каналов и голосовое управление через mcp для touyinger q13w

![android](https://img.shields.io/badge/android-10%2B%20(api%2029--31)-34d399)
![go](https://img.shields.io/badge/go-1.22%2B-00add8)
![license](https://img.shields.io/badge/license-mit-7d828c)

</div>

## как это работает

```mermaid
flowchart LR
    A["youtube / кинопоиск / vlc"] --> B["q13w i2s0 (задержка 0-250 мс)"]
    A --> C["AudioPlaybackCapture (pcm 48 кгц)"]
    C -- "udp :48001 (тег sha256)" --> D["q13w-audio-rx на мини 3"]
    D --> E["alsa speakers"]
    F["quasar-bridge + gemini"] -- "mcp :8765/mcp (bearer)" --> G["служба q13w-control"]
```

bluetooth a2dp здесь намеренно не используется: штатный `VnAudioManager` в touyinger q13w уводит звук обычных приложений в bluetooth с задержкой ~350-450 мс, что превышает предел аппаратного dsp `i2s0` (250 мс). перехват через `AudioPlaybackCapture` и отправка pcm по локальной сети дают задержку на мини 3 около ~60-85 мс, поэтому оба источника легко сводятся ползунком задержки.

## возможности

- **три режима вывода** - `оба` (проектор + мини 3), `алиса` (только мини 3), `проектор` (только проектор)
- **точная синхронизация** - аппаратная задержка `i2s0` (`0-250 мс`) через чистый java `HwBinder` к `vendor.huanglong.hardware.hwtvmw@1.0::IHwtvmw` (без root и без `libim_tv_jni.so`)
- **раздельные громкости** - встроенные динамики проектора (`0-100`) и поток на мини 3 (`0-100`)
- **встроенный тест** - 5 коротких щелчков 900 гц через тот же тракт `USAGE_MEDIA`, что и youtube с кинопоиском
- **тихий автозапуск** - foreground-сервис поднимается при загрузке; после однократной выдачи `PROJECT_MEDIA allow` и `SYSTEM_ALERT_WINDOW allow` по adb захват стартует без всплывающих окон
- **автовыбор профиля** - опциональный `AccessibilityService` (`ProfileAutoSelectService`) автоматически пропускает экран выбора профиля в кинопоиске (`SelectFamilyAccountActivity`) через `ACTION_CLICK` при старте приложения, не мешая ручному переключению профилей позже; при запуске тв-канала страхует переход, повторно открывая канал, если после выбора профиля кинопоиск ушёл на главную
- **mcp-сервер в локальной сети** - защищённый bearer-токеном `streamable_http` на `:8765/mcp` для `quasar-bridge`:
  - `open_tv_channel` - 20 федеральных тв-каналов через `ru.kinopoisk.tv` (`kpatv://tv?channel_id=...`), понимает названия, алиасы и номера `1-20`
  - `open_app` - `youtube`, `kinopoisk`, `tv`, `vlc`, `airscreen`, `hdmi`, `bluetooth`, `light`, `keystone`, `home`, `control`
  - `set_dual_audio` - переключение режима (`both` / `alice` / `projector`), задержки и громкостей
  - `set_volume` - громкость активного вывода (`up`, `down`, `mute`, `unmute`, `set`)
  - `get_status` - статус захвата, счётчик пакетов, задержка и усиление `i2s0`
- **лёгкий приёмник на мини 3** - статический go-бинарник `q13w-audio-rx`; открывает `aplay` по требованию и закрывает его по флагу остановки или через 3 с тишины, не мешая tts и `mini3-eq`

## быстрый старт

<details>
<summary><b>1. приёмник на мини 3</b></summary>

```sh
cd mini3-rx
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o q13w-audio-rx .
```

положите `q13w-audio-rx` и `start.sh` в `/data/opt/q13w-audio-rx/`, скопируйте `S99zq13waudio` в `/etc/init.d/` (через `mount -o remount,rw /` -> запись и `chmod 755` -> `sync` -> `mount -o remount,ro /`), добавьте `Q13W_MCP_TOKEN` в `/data/opt/quasar-bridge/runtime.env` и запустите:

```sh
/etc/init.d/S99zq13waudio start
```
</details>

<details>
<summary><b>2. apk для проектора</b></summary>

```sh
BT="$ANDROID_SDK_ROOT/build-tools/35.0.0" \
PLATFORM="$ANDROID_SDK_ROOT/platforms/android-35/android.jar" \
bash android/build.sh /tmp/Q13W-Control.apk
```

без `BT` скрипт `build.sh` ищет `aapt2`, `android.jar`, `r8*.jar` и `apksig-*.jar` в `$HOME/.gradle/caches` (для ресурсов можно передать `RES_PLATFORM=/path/to/framework-res.apk`). ключ подписи хранится вне репозитория в `~/Library/Application Support/hackalice/q13w-control/` (переопределяется через `KEY_DIR`).

установите apk и выдайте одноразовые права по adb:

```sh
adb install -r /tmp/Q13W-Control.apk
adb shell pm grant local.q13w.control android.permission.RECORD_AUDIO
adb shell appops set local.q13w.control PROJECT_MEDIA allow
adb shell appops set local.q13w.control SYSTEM_ALERT_WINDOW allow
adb shell settings put secure enabled_accessibility_services local.q13w.control/.ProfileAutoSelectService
adb shell settings put secure accessibility_enabled 1
adb shell am start -n local.q13w.control/.MainActivity
```

две команды `settings put secure ...` опциональны: они включают автовыбор профиля в кинопоиске. имя профиля по умолчанию можно задать через mcp (`set_dual_audio` с полем `default_profile`). после настройки временный adb можно закрыть.
</details>

<details>
<summary><b>3. подключение к quasar-bridge</b></summary>

пропишите `Q13W_MCP_TOKEN=<токен>` в `/data/opt/quasar-bridge/runtime.env` и добавьте сервер в `assistant_tools.mcp_servers` файла `config.json`:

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
  "timeout_ms": 1500,
  "max_result_chars": 4000
}
```

короткий `timeout_ms: 1500` нужен, чтобы при выключенном проекторе запросы к нейросети не ждали по 10 секунд. проверка: `quasar-bridge -config config.json -check-mcp`.
</details>

## безопасность

- mcp требует `Authorization: Bearer <токен>` (сравнение за постоянное время); `/health` не отдаёт секреты
- каждый udp-пакет звука содержит 4-байтовый тег `sha256(токен)`; пакеты с неверным тегом отбрасываются
- в репозитории нет токенов, ключей подписи и mac-адресов

## лицензия

mit - см. [LICENSE](LICENSE)
