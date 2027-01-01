# история изменений

## v2.3.1 - 2027-01-01

- `ProfileAutoSelectService`, `McpServer`, `mini3/`: добавлен автовозврат после завершения трансляции системного miracast (`com.huanglong.miracast/.activity.DisplayActivity` -> `SettingActivity`): через `400 мс` сервис отправляет `GLOBAL_ACTION_BACK`, чтобы `SettingActivity` штатно закрылся и погасил `p2p0`, а через `650 мс` при необходимости страхует возврат к предыдущему приложению через `AppLauncher.returnToApp`
- `ProfileAutoSelectService`: в `last_cast_return` теперь пишется источник (`airscreen -> <pkg>`, `airscreen -> home` или `miracast -> <pkg>/back`)
- `ProfileAutoSelectService`: исправлена гонка `pendingMiracastFallback` (промежуточные окна вроде лаунчера больше не отменяют отложенный возврат и не перезаписывают `lastExternalPkg`) и инициализация `lastExternalPkg` через `getRootInActiveWindow()` в `onServiceConnected()` (убран пропуск автовозврата после первого запуска или обновления, для airscreen с пустым `lastExternalPkg` выполняется `GLOBAL_ACTION_HOME`)
- `AppLauncher`: в `returnToApp()` для `com.coolux.source` (`BrightActivity`/`KeystoneActivity`) результат теперь проверяется по отсутствию префикса ошибки, а не на `!= null`

## v2.3.0 - 2027-01-01

- `AppLauncher`, `McpServer`, `mini3/mcp.go`, `AndroidManifest.xml`: добавлено открытие системного miracast-приёмника (`com.huanglong.miracast`) через `open_app("miracast")` (алиасы `миракаст`, `трансляция`, `трансляция экрана`, `беспроводной экран`, `cast`, `wfd`), чтобы android-устройства с miracast (включая poco x7 pro / hyperos) видели проектор напрямую без сторонних приложений
- `ProfileAutoSelectService`, `AppLauncher`, `ControlPrefs`, `McpServer`, `profile_accessibility.xml`: добавлен автовозврат к последнему открытому приложению после завершения фоновой трансляции в airscreen (`ScreenMirrorActivity`/`VideoPlayActivity`/`CastAppActivity` и др. -> `MainActivity` с дебаунсом `400 мс`), без закрытия airscreen при ручном запуске; добавлены `<queries>` для `LAUNCHER`/`LEANBACK_LAUNCHER`, разрешение `REORDER_TASKS`, опция `auto_return_after_cast` в `set_dual_audio` и поля `auto_return_after_cast`/`last_cast_return` в `get_status`
- `mini3/hid.go`, `mini3/mcp.go`: добавлены 3 попытки `dialL2CAP` с паузой `600 мс` при временных ошибках (`ECONNREFUSED`/`EHOSTDOWN`/`ENOTCONN`/`EAGAIN`/`EBUSY`/`ETIMEDOUT`), один повтор `ok` в `power_off` и честное сообщение об ошибке при онлайн-проекторе, когда bluetooth-пульт не смог подключиться (вместо ложного «возможно, проектор выключен»)
- `mini3/main_test.go`: добавлены проверки `miracast`, `auto_return_after_cast` и текста ошибки `power_off` при онлайн-проекторе и недоступном пульте

## v2.2.2 - 2026-12-30

- `mini3/hid.go`, `mini3/mcp.go`: увеличена пауза готовности `uhid`/`InputReader` после холодного подключения classic hid с `150 мс` до `850 мс` (`proactiveSettleDelay`) и пауза между `power` и `ok` в `power_off` с `700 мс` до `1000 мс` (`powerDialogWait`) с подробным логированием этапов — устраняет потерю первого `KEY_POWER`, из-за которой команда выключения иногда не срабатывала
- `ControlService`, `LightActivity`, `ControlPrefs`, `McpServer`: добавлен программный оверлей затемнения экрана (`SYSTEM_ALERT_WINDOW`, `0-80%`, `screen_dim`) поверх led-яркости и заменил неработающие на android ui ползунки `pq`/`контраст` в `LightActivity`
- `LightActivity`: шаг ползунка `яркость лампы (led)` увеличен с `1%`/`2%` до `5%` (`1 -> 5 -> 10 ...`), чтобы каждый клик был заметен на стене
- `TvAudioHal`, `ControlService`: добавлены `ensureAvailable()` (авто-переподключение к `IHwtvmw` при холодном старте) и `restoreStockBacklightNlaForModel()` (сразу выставляет целевой процент режима после возврата стоковой nla-кривой без скачка `pwm 255/255`)
- `ControlPrefs`, `McpServer`: `saveVolumeAnchor()` не перезаписывает якорь баланса нулями; `set_volume` (`up` и `set > 0`) автоматически снимает системный `mute` на `STREAM_MUSIC`; в `get_status` добавлены `light.screen_dim` и `light.overlay_allowed`

## v2.2.1 - 2026-12-29

- `TvAudioHal`, `ControlService`, `McpServer`, `LightActivity`: в режиме `quiet` (`bright_model=4`) вместо `[0, hw, hw, 192, 255]` используется плоская nla-кривая `[0, hw, hw, hw, hw]` — устранена кратковременная аппаратная вспышка `pwm 255/255` при вызове `SetNLAPoint2Drv` на каждом шаге яркости и сбросе в `quiet` (теперь сразу возвращаются `3`/`38`/`51`/`76`)
- `TvAudioHal`: добавлена проверка `isQuietFullNla()` (при `quiet 30%` с `[0, 76, 76, 76, 76]` показывается `сток (quiet)` и `nla_custom: false`)
- `LightActivity`: добавлены `setSingleLine(true)` и `ellipsize` на кнопках действий, подпись `сток (quiet)` в строке `кривая nla`
- проверено вживую по adb: скриншоты `LightActivity` и `MainActivity`, полный обход d-pad, автовозврат стоковой nla `[0, 64, 128, 192, 255]` при выходе `quiet -> авто` и возврат `15%` при возврате `авто -> quiet` через `syncLightState()`, `6/6` `-route` и `3/3` живых `-query` в `quasar-bridge` (`mcp__q13w__set_light_19b9f1f7`, `54-57 мс`)

## v2.2.0 - 2026-12-29

- `TvAudioHal`, `ControlPrefs`: добавлено управление подсветкой и картинкой через чистый java `HwBinder` к `IHwtvmw` (5-точечная nla-кривая подсветки `36869`/`36870`, `dispGetBl` `45068`, `pq brightness` `4098`/`4099`, `contrast` `4100`/`4101`, `dynamic_bl` `4136`/`4137` + broadcast, `hdr` `4169`/`4170`), чтение режима шума (`persist.zvt.kls.bright_model`), оборотов вентиляторов из `/proc/msp/pwm` и температур (`temp1`, `temp2`, `chip_temperature`)
- `ControlService`: фоновая автостраховка `syncLightState()` (раз в `3 с`): при выходе из тихого режима `quiet` (`bright_model != 4`) гарантированно восстанавливает заводскую кривую nla `[0, 64, 128, 192, 255]`, а при возврате в `quiet` применяет сохранённую тихую яркость `1-30%`
- `LightActivity`, `MainActivity`, `AppLauncher`: встроенный экран «свет и шум» в стиле основной панели (ползунки яркости led, `pq`, контраста, кнопки `динам. свет`, `hdr`, `режим шума` -> системный `BrightActivity`, `сброс` и телеметрия справа); на главном экране добавлена строка `свет`; `open_app("light")` открывает встроенный экран, а `light_system` оставляет переход в системное меню смены профиля вентиляторов
- `McpServer`, `mini3/`: добавлен 8-й инструмент `set_light` (`brightness`, `action=up/down/min/max/reset`, `delta`, `pq_brightness`, `contrast`, `dynamic_bl`, `hdr`) с жёстким термопредохранителем `1-30%` (`<= 76/255`) и блокировкой `dynamic_bl` в режиме `quiet`, а также объект `light` в `get_status`
- `mini3/main_test.go`: добавлена проверка `set_light` в `TestMCPFacade`

## v2.1.0 - 2026-12-29

- `ControlPrefs`, `ControlService`, `AudioStreamer`: связанная пропорциональная регулировка громкости с пульта в режиме `both` по якорю `(ref_speaker_volume, ref_alice_volume)` с обнулением и остановкой потока на `0`/`mute`; в режиме `alice` кнопки `Vol+`/`Vol-` напрямую управляют `alice_volume` при `soft_mute: on` на `i2s0`; `FLAG_START` дублируется на первых 3 пакетах нового стрима
- `TvAudioHal`, `MainActivity`, `McpServer`: в режимах `projector` и `alice` задержка `i2s0` гарантированно сбрасывается в `0 мс`, ui-ползунок показывает `0 мс · авто` (настроенная задержка для `both` сохраняется), добавлено поле `effective_delay_ms` в `get_status`
- `Channels`: поддержка всех русских порядковых и количественных числительных `1-20` (`первый канал`, `второй канал` ... `двадцатый канал`, `канал пятнадцать`)
- `McpServer`: добавлен параметр `delta` (`1-100`, по умолчанию `5`) в `set_volume` для точного шага `up`/`down`
- `mini3/`: добавлен безопасный инструмент `power_off` (проверяет `/health` перед нажатием `power -> 700 мс -> ok`, чтобы не включить выключенный проектор), увеличен буфер `aplay` до `100000/20000 мкс` и `prebuf=6`

## v2.0.0 - 2026-12-28

- `mini3/`: `q13w-audio-rx` и `q13w-remote` объединены в единый статический go-демон `q13w-mini3` (`S95q13w`, запускается до `S96quasar-bridge`)
- единый локальный mcp-фасад на `127.0.0.1:8766/mcp`: `tools/list` отдаётся мгновенно без обращения к проектору, запросы к apk проксируются с таймаутом `1.5 с`, `get_status` объединяет проектор, `audio_rx` и пульт (`projector_online: false` при выключенном проекторе)
- `hid.go`: подписка на `org.freedesktop.DBus.NameOwnerChanged` для авто-перерегистрации `Profile1`/`Agent1` после перезапуска `bluetoothd`, неблокирующий `dialL2CAP` через `epoll` с таймаутом `3.5 с`, очистка обоих fd (`ctrl`/`intr`) перед реконнектом, отмена по `context.Context` и per-device блокировка `0000110d` avdtp + аудио/call uuid
- `audio.go`: окно проверки `seq` сужено с `100000` до `200` пакетов (быстрое восстановление после рестарта apk без 8-минутного локаута); аудио-приёмник отключается без падения демона, если не задан `Q13W_MCP_TOKEN`
- `ControlService` и `McpServer`: `mute` больше не затирает сохранённый `speaker_volume` в `0`, `volumeReceiver` восстанавливает `delay_ms` на `i2s0` в режиме `both`, добавлены описания всех свойств в `inputSchema`
- `ProfileAutoSelectService`: фильтрация `lastClass` от временных системных диалогов во время ретраев и авто-армирование при повторном ручном входе на экран выбора профиля
- добавлены юнит-тесты `mini3/main_test.go` (`keymap`, `audio`, `mcp`)

## v1.2.0 - 2026-12-27

- добавлен тихий `AccessibilityService` (`ProfileAutoSelectService`) для автовыбора профиля по умолчанию в кинопоиске (`SelectFamilyAccountActivity`) по дереву доступности через `ACTION_CLICK` в первые 18 с после запуска приложения; при запуске тв-канала с показом окна выбора профиля сервис запоминает `channelUri` и повторно открывает канал, если кинопоиск сбросил переход на главную (`HomeActivity`)
- `AppLauncher`: пробуждение экрана (`wakeScreen`) перед запуском приложения из заставки, армирование `ProfileAutoSelectService` (`armForKinopoisk`) для кинопоиска и тв-каналов, фолбэк-повтор `reopenTvChannelUri` без цикла
- `ControlPrefs` и `McpServer`: добавлены настройки `auto_profile` и `default_profile` в `set_dual_audio` и поля `auto_profile_enabled`, `accessibility_active`, `default_profile` в `get_status`

## v1.1.3 - 2026-12-27

- `AppLauncher`: для `bluetooth` добавлен фолбэк на `com.zvt.settings/.navigator.MainActivity` (штатная боковая панель «Network & Bluetooth» на touyinger q13w) и `android.settings.SETTINGS`
- `TvAudioHal`: тест синхронизации `playSyncTest()` переведён с `MODE_STATIC` (~561 кб, падал с `AudioTrack not initialized` на hisilicon) на `MODE_STREAM` чанками по 4096 сэмплов
- `ControlService` и `MainActivity`: добавлена подписка на `VOLUME_CHANGED_ACTION`, чтобы громкость с физического пульта синхронизировалась с `speaker_volume` и не откатывалась при переключении режимов

## v1.1.2 - 2026-12-27

- `ControlService`: синхронизация `AudioManager.STREAM_MUSIC` с `speaker_volume` в режимах `both` и `projector` при применении режима
- `McpServer`: добавлены русские и английские алиасы режимов звука (`оба`, `двойной`, `алиса`, `колонка`, `проектор` и др.)
- `AppLauncher`: расширены алиасы приложений (`главное меню`, `главный экран`, `рабочий стол`, `настройки проектора`, `свет и шум`, `блютус` и др.)
- `mini3-rx`: увеличен буфер `aplay` до `80000/20000 мкс` и `prebuf=5` для устранения редких underrun по wi-fi
- `README`: в примере `quasar-bridge` снижен `timeout_ms` до `1500 мс`, чтобы при выключенном проекторе запросы не зависали на 10 с

## v1.1.1 - 2026-12-24

- `AudioStreamer`: отправка `FLAG_STOP` перенесена с ui-потока в поток захвата (`finally`), добавлен `MediaProjection.Callback` с переподключением, переиспользование `DatagramPacket`, защита от зацикливания при ошибках `AudioRecord.read`, `elapsedRealtime()` и флаг `FLAG_START` с монотонным `seq`
- `ControlService` и `ProjectionActivity`: защита от утечки `MediaProjection`, ограниченные повторы при отзыве захвата и сброс `requestingProjection` в `onDestroy`
- `McpServer`: пул из 8 потоков, лимит длины заголовков и строки, поддержка `Transfer-Encoding: chunked`, строгая валидация `mode` и защита от `null` в `set_dual_audio`, управление громкостью алисы в режиме `alice`
- `TvAudioHal`, `Channels`, `MainActivity`: переподключение `HwBinder` при сбое, поиск каналов по номеру `1-20` и границам слова, детерминированная навигация d-pad, одиночный шаг при удержании ползунка и отступ кружка слайдера от краёв
- `mini3-rx`: мьютекс в `player`, таймаут завершения `aplay`, единые дефолты `60000/15000 мкс`, проверка тега в постоянное время, корректный idle-таймаут только по валидным пакетам, обработка `FLAG_START`, завершение без гонки и удаление `killall aplay` из init-скрипта
- убран жёстко заданный путь из `android/build.sh`, документация переведена на русский язык

## v1.1.0 - 2026-12-24

- добавлены `AudioPlaybackCapture` и udp-поток (`AudioStreamer`, `ProjectionActivity`) для одновременного вывода youtube, кинопоиска, vlc и airscreen на динамики q13w и яндекс станцию мини 3
- добавлен статический go-приёмник `mini3-rx` (`q13w-audio-rx`) с запуском `aplay` по требованию и закрытием через 3 с тишины
- добавлены 3 режима звука (`both`, `alice`, `projector`) и отдельная громкость `alice_volume` в интерфейсе и mcp
- переработан интерфейс для тв: минималистичная двухколоночная тёмная панель с телеметрией и ползунками
- задержка `i2s0` по умолчанию снижена до `75 мс` под задержку pcm по локальной сети

## v1.0.0 - 2026-12-24

- первый релиз: обёртка `HwBinder` над `IHwtvmw` (`delay_ms`, `volume`, `soft_mute`)
- mcp-сервер `streamable_http` (`:8765/mcp`) с 5 инструментами и 20 федеральными тв-каналами
- foreground-сервис с автозапуском при загрузке
