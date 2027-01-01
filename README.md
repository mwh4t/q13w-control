<div align="center">

# q13w-control

двойной звук (проектор + яндекс станция мини 3), 20 федеральных тв-каналов, bluetooth hid пульт и единый mcp для touyinger q13w

![android](https://img.shields.io/badge/android-10%2B%20(api%2029--31)-34d399)
![go](https://img.shields.io/badge/go-1.22%2B-00add8)
![license](https://img.shields.io/badge/license-mit-7d828c)

</div>

## как это работает

```mermaid
flowchart LR
    A["youtube / кинопоиск / vlc"] --> B["q13w i2s0 (задержка 0-250 мс)"]
    A --> C["AudioPlaybackCapture (pcm 48 кгц)"]
    C -- "udp :48001 (тег sha256)" --> D["q13w-mini3 на мини 3"]
    D --> E["alsa speakers"]
    F["quasar-bridge + gemini"] -- "единый mcp :8766/mcp (bearer)" --> D
    D -- "прокси :8765/mcp (1.5 с)" --> G["apk q13w-control"]
    D -- "classic hid 0x1124 (l2cap)" --> H["пульт в android q13w"]
```

bluetooth a2dp здесь намеренно не используется: штатный `VnAudioManager` в touyinger q13w уводит звук обычных приложений в bluetooth с задержкой ~350-450 мс, что превышает предел аппаратного dsp `i2s0` (250 мс). перехват через `AudioPlaybackCapture` и отправка pcm по локальной сети дают задержку на мини 3 около ~60-85 мс, поэтому оба источника легко сводятся ползунком задержки.

кнопки пульта тоже идут не через android accessibility (на android 12 нет `INJECT_EVENTS`, а `dispatchGesture()` прошивка q13w отменяет за `0 мс`) и не через ble hogp (баг `amlogic w1` `0x3D`), а по **bluetooth classic hid (`0x1124`)** с проактивным переподключением и per-device фильтром аудиопрофилей (включая `0000110d` avdtp), чтобы проектор не цеплялся по a2dp.

## возможности

- **три режима вывода** - `оба` (проектор + мини 3), `алиса` (только мини 3), `проектор` (только проектор)
- **точная синхронизация** - аппаратная задержка `i2s0` (`0-250 мс`) через чистый java `HwBinder` к `vendor.huanglong.hardware.hwtvmw@1.0::IHwtvmw` (без root и без `libim_tv_jni.so`)
- **связанная громкость с пульта** - в режиме `оба` баланс `(проектор, алиса)` сохраняется при `Vol+`/`Vol-`, на `0`/`mute` поток на мини 3 останавливается; в режиме `алиса` пульт напрямую меняет `alice_volume`, а динамики проектора остаются заглушенными
- **авто-задержка `0 мс`** - в режимах `проектор` и `алиса` аппаратная задержка `i2s0` сбрасывается в `0 мс` и ползунок показывает `0 мс · авто` (настроенная задержка для `оба` сохраняется и возвращается при переключении обратно)
- **тихий автозапуск** - foreground-сервис поднимается при загрузке; после однократной выдачи `PROJECT_MEDIA allow` и `SYSTEM_ALERT_WINDOW allow` по adb захват стартует без всплывающих окон
- **автовыбор профиля в кинопоиске и автовозврат после airscreen/miracast** - опциональный `AccessibilityService` (`ProfileAutoSelectService`) пропускает `SelectFamilyAccountActivity` через `ACTION_CLICK` при запуске (включая повторный ручной вход), не сбиваясь на системные диалоги, страхует повторное открытие тв-канала и возвращает предыдущее открытое приложение (`FLAG_ACTIVITY_REORDER_TO_FRONT`) после завершения фоновой трансляции в airscreen или сессии системного miracast (с чистым закрытием `SettingActivity` через `GLOBAL_ACTION_BACK` для выключения `p2p0`; ручное открытие airscreen/ожидание подключения в miracast не затрагиваются)
- **единый демон `q13w-mini3`** - один статический `arm64` go-бинарник вместо двух процессов:
  - udp-приёмник звука (`:48001` → `aplay` по требованию, `100000/20000 мкс`, `prebuf=6`, окно `seq` 200 пакетов для быстрого восстановления после рестарта apk, `FLAG_START` дублируется на первых 3 пакетах)
  - опциональный bluetooth classic hid пульт (`0x1124`, l2cap `psm 0x0011`/`0x0013`) с авто-перерегистрацией при рестарте `bluetoothd` (`NameOwnerChanged`), таймаутом `dial` через `epoll` и per-device блокировкой a2dp/avrcp/hfp для проектора
  - единый локальный mcp-фасад (`127.0.0.1:8766/mcp`): `tools/list` отвечает мгновенно даже при выключенном проекторе, `get_status` объединяет проектор + `audio_rx` + `remote`
- **встроенный экран «свет и шум»** - вместо перехода в системное меню прямо внутри приложения настраиваются яркость led-лампы (шаг `5%`), программное затемнение экрана (`0-80%`, оверлей `SYSTEM_ALERT_WINDOW` поверх всех приложений), динамическая подсветка и `hdr`, а также выводятся режим шума, обороты вентиляторов и температуры. в тихом режиме (`quiet`, `bright_model=4`) шум вентиляторов зафиксирован заводом, а яркость led безопасно снижается в пределах `1-30%` через 5-точечную плоскую nla-кривую подсветки (`Factory.setNLAPoint(36869, 5, ...)`) с жёстким термопредохранителем (`<= 76/255`) и автоматическим возвратом заводской кривой `[0, 64, 128, 192, 255]` при выходе из `quiet`
- **8 mcp-инструментов**:
  - `open_tv_channel` - 20 федеральных тв-каналов через `ru.kinopoisk.tv` (`kpatv://tv?channel_id=...`), понимает названия, цифры `1-20` и русские числительные (`первый канал`, `второй канал` ... `двадцатый канал`)
  - `open_app` - `youtube`, `kinopoisk`, `tv`, `vlc`, `airscreen`, `miracast`, `hdmi`, `bluetooth`, `light`, `light_system`, `keystone`, `home`, `control`
  - `set_dual_audio` - режим (`both` / `alice` / `projector`), задержка, громкости, `auto_profile`, `default_profile` и `auto_return_after_cast`
  - `set_volume` - громкость активного вывода (`up`, `down`, `mute`, `unmute`, `set`) с шагом `delta` (`1-100`, по умолчанию `5`)
  - `set_light` - яркость led-лампы (`brightness 1-100`, `action=up/down/min/max/reset`, `delta`), программное затемнение экрана (`screen_dim 0-80`), `pq_brightness`, `contrast`, `dynamic_bl` и `hdr` (в `quiet` ограничено `1-30%`, `dynamic_bl` заблокирован)
  - `press_remote` - любая кнопка родного пульта q13w (включая `settings`, `source`, `bluetooth`, `focus_plus`, `focus_minus`, медиа-клавиши) и серии нажатий (`count` до 30, `sequence` до 50)
  - `power_off` - безопасное выключение проектора (сначала проверяет `/health`, чтобы не включить уже выключенный проектор, затем шлёт `power -> 1000 мс -> ok`)
  - `get_status` - объединённый статус проектора, приёмника звука, пульта и блока `light` (режим шума, `led_pwm`, `nla_points`, вентиляторы, температуры)

## быстрый старт

<details>
<summary><b>1. единый демон на мини 3</b></summary>

```sh
cd mini3
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o q13w-mini3 .
```

положите `q13w-mini3` и `start.sh` в `/data/opt/q13w-mini3/`, создайте `/data/opt/q13w-mini3/local.env` (`chmod 600`):

```sh
Q13W_URL=http://<Q13W_IP>:8765/mcp
Q13W_TIMEOUT_MS=1500
Q13W_AUDIO_ENABLED=true
Q13W_REMOTE_ENABLED=false
```

добавьте `Q13W_MCP_TOKEN=<токен>` в `/data/opt/quasar-bridge/runtime.env`, скопируйте `S95q13w` в `/etc/init.d/` (через `mount -o remount,rw /` -> запись и `chmod 755` -> `sync` -> `mount -o remount,ro /`) и запустите:

```sh
/etc/init.d/S95q13w start
```

проверка: `wget -qO- http://127.0.0.1:8766/health`.
</details>

<details>
<summary><b>2. apk для проектора</b></summary>

```sh
BT="$ANDROID_SDK_ROOT/build-tools/35.0.0" \
PLATFORM="$ANDROID_SDK_ROOT/platforms/android-35/android.jar" \
bash android/build.sh /tmp/Q13W-Control.apk
```

без `BT` скрипт `build.sh` ищет `aapt2`, `android.jar`, `r8*.jar` и `apksig-*.jar` в `$HOME/.gradle/caches` (можно переопределить через `D8_JAR` и `RES_PLATFORM`). ключ подписи хранится вне репозитория в `~/Library/Application Support/hackalice/q13w-control/` (`KEY_DIR`).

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

две команды `settings put secure ...` опциональны (автовыбор профиля в кинопоиске). сам apk продолжает слушать `:8765/mcp` и может работать напрямую без `q13w-mini3`.
</details>

<details>
<summary><b>3. подключение к quasar-bridge</b></summary>

добавьте **один** mcp-сервер в `assistant_tools.mcp_servers` файла `config.json`:

```json
{
  "name": "q13w",
  "transport": "streamable_http",
  "url": "http://127.0.0.1:8766/mcp",
  "bearer_token_env": "Q13W_MCP_TOKEN",
  "allowed_tools": [
    "open_tv_channel",
    "open_app",
    "set_dual_audio",
    "set_volume",
    "set_light",
    "press_remote",
    "power_off",
    "get_status"
  ],
  "timeout_ms": 8000,
  "max_result_chars": 4000
}
```

локальный фасад всегда отвечает мгновенно и сам ограничивает запросы к проектору таймаутом `1500 мс`, поэтому выключенный проектор не тормозит ответы нейросети. проверка: `quasar-bridge -config config.json -check-mcp`.
</details>

<details>
<summary><b>4. опционально: bluetooth classic hid пульт</b></summary>

чтобы освободить l2cap `psm 0x0011`/`0x0013` на мини 3, добавьте `-P input` в запуск `bluetoothd` (в `/etc/init.d/S51bluetoothd` и `/usr/share/dbus-1/system-services/org.bluez.service`, предварительно сделав бэкап и выполняя правки с циклом `remount,rw` -> `sync` -> `remount,ro`).

перезапустите `bluetoothd`, спарьте проектор с мини 3 через штатные настройки bluetooth на q13w (на мини 3 проектор должен остаться `Trusted: no`, чтобы срабатывал `AuthorizeService`) и допишите в `/data/opt/q13w-mini3/local.env`:

```sh
Q13W_REMOTE_ENABLED=true
Q13W_BT_MAC=<Q13W_BT_MAC>
Q13W_BLOCK_A2DP_MAC=<Q13W_BT_MAC>
```

после `/etc/init.d/S95q13w restart` все аудиопрофили (включая `0000110d` avdtp) будут отклоняться только для mac проектора, а телефоны и ноутбуки продолжат подключаться к мини 3 по a2dp sink.
</details>

## карта кнопок пульта q13w

| кнопка | ключ | report | hid usage |
| --- | --- | --- | --- |
| вверх / вниз / влево / вправо | `up` / `down` / `left` / `right` | kb (1) | `0x52` / `0x51` / `0x50` / `0x4F` |
| ok / ввод | `ok` / `enter` | consumer (2) / kb (1) | `0x0041` / `0x28` |
| назад / домой / меню | `back` / `home` / `menu` | consumer (2) | `0x0224` / `0x0223` / `0x0040` |
| настройки (шестерёнка) | `settings` | consumer (2) | `0x00CD` (`TV_SETTING` в `Generic.kl`) |
| источник / bluetooth | `source` / `bluetooth` | kb (1) | `0x55` / `0x6E` |
| фокус- / фокус+ | `focus_minus` / `focus_plus` | kb (1) | `0x6F` / `0x6B` |
| громче / тише / mute / питание | `vol_up` / `vol_down` / `mute` / `power` | consumer (2) | `0x00E9` / `0x00EA` / `0x00E2` / `0x0030` |
| медиа | `play` / `pause` / `stop` / `next` / `prev` / `rewind` / `fast_forward` | consumer (2) | `0x00B0` / `0x00B1` / `0x00B7` / `0x00B5` / `0x00B6` / `0x00B4` / `0x00B3` |

## безопасность

- mcp на проекторе и мини 3 требует `Authorization: Bearer <токен>` (сравнение за постоянное время); `/health` не отдаёт секреты и mac-адреса
- каждый udp-пакет звука содержит 4-байтовый тег `sha256(токен)`; пакеты с неверным тегом отбрасываются
- в репозитории нет токенов, ключей подписи и mac-адресов

## лицензия

mit - см. [LICENSE](LICENSE)
