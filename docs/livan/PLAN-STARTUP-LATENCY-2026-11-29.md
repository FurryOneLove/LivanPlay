# План ускорения старта (Opus, 2026-11-29) — по логу LivanPlay-logs/2026-11-29/headunit-logcat-session.log

## Главная причина провода (~7,5 с на попытку + ~3,3 с на teardown)
Поток `ncm-ipv6-out` шлёт в NCM пакеты ядра (MLD ff02::16, RS ff02::2) до того, как iPhone открыл NCM; bulk-OUT NAK-ает, `bulkTransfer(byte[], 2000)`
(`Ipv6NcmBridge.kt:~134/~177` WRITE_TIMEOUT_MILLIS=2000, `NcmUsbBridge.kt:~72`) держит JNI critical-секцию 2 с; GC (`ThreadFlipBegin blocked for 1.898s`)
ждёт, и все прочие bulkTransfer (usbmux-записи `IphoneUsbHost.kt:~349`, ACK в `Iap2UsbMuxHost.kt:~506` под writeLock) блокируются до тика 2 с.
Доказательства: L48052–48057, L49494, L49505; тики 56.643+2n. Не requestWait (NCM на отдельном UsbDeviceConnection), не iAP2-ретрансмит (4000 мс).
Исправление: до первой успешной записи таймаут 20 мс и отброс пакета (как статус-поток `NcmUsbBridge.kt:~150-153`), после — 250–500 мс. `NcmWritePolicy` + тест.
Усиливает: постоянный GC — запись syslog iPhone (`CarPlayController.kt:~1876-1907`), 64 КБ на чтение (`IphoneUsbHost.kt:~370`), `bytes += transfer`
(`UsbMuxFrameBuffer.kt:~21`), буферы 16 КБ в `TlsDuplexChannel.kt:~246/~270`, нарезка записи по 256 байт (`CarPlayController.kt:~1939`, снимать после проверки).

## Прочее по проводу
- 7,4 с до Pairing в попытке 6 — iPhone не было на шине (хаб 0424:4940 пропал, переподключение кабеля). От нас: опрос USB-разрешения 50 мс первые 2 с (`pollIphonePermission`, ~0,45 с).
- 6 с StartSession→AirPlay TCP — iPhone поднимает NCM целиком через ~6 с. Гипотеза: мы не шлём CDC-NCM class-запросы. Эксперимент за флагом: после 0x4301
  SET_ETHERNET_PACKET_FILTER (0x21, 0x43, wValue 0x000E/0x000F, wIndex=3) или alt 0→1; мерить до `ncm first inbound`.
- Попытка 1: `PasswordProtected` — показать «Разблокируйте iPhone», повторять раз в секунду.
- Попытки 2/4: reuse конфигурации 6 без переэнумерации, статус NCM `a100000004000000` (DISCONNECTED) → прерывать сразу и делать свежую энумерацию; логировать все статус-нотификации.
- Попытка 3 `Invalid USBMUX frame length 1211079477`: хвост syslog прошлой сессии в bulk-IN → вычитывать bulk-IN перед VERSION, ресинхронизация, RST при close, убрать syslog.
- `DiPlay disconnect` — действия пользователя: «Подключить» при живой сессии (`DiPlayActivity.kt:~3011` stop→open) и смахивание из Recents (`DiPlaySessionService.onTaskRemoved`). Решение по onTaskRemoved — за владельцем.

## Беспровод
- 4 с errno=1 (уже исправлено в wip) + пропуск `Settled` (2 с) и подтверждения точки, если ap0 уже раздаётся: −4,5…6,5 с.
- RFCOMM параллельно с точкой (данные точки нужны только к 0x5703): −0,5…1,2 с.
- 0x5703 без BSSID: передавать `accessPointBssid = ap0 hardwareAddress` (`ManualHotspotManager.kt:~171`, `CarPlayController.kt:~1340`) + реальный канал: −0…0,8 с.
- DHCP/TCP ~5,8 с — сторона iOS. Главный рычаг: держать точку включённой — когда iPhone уже в сети, StartSession→TCP 0,15 с.

## STARTUP_TIMING
`orchestration/StartupTimeline.kt` (подменяемые часы, тест), отметки в onStatus/debugLog, одна строка в `onVideoFrameRendered` (~1529):
провод `usbVisible perm reenum usbmux iap2Ready authOk startSession ncmFirstIn ncmOutReady tcp setup firstFrame gcFlipMaxMs ncmProbeDrops`;
беспровод `hotspotReady freqSource rfcomm iap2Ready authOk wifiCfg startSession tcp setup firstFrame`.
Цель: холодный провод ~8 с (сейчас ~16 с).
