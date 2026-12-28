# история изменений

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
