# План «одна кнопка Подключить» (Opus, 2026-11-29) — выдержка для исполнителя

Все новое поведение — только на IHU (`VehiclePlatform.isEcarxIhu`); Robolectric не IHU, поэтому существующие UI-тесты не меняются. Флаг UI: `LivanConnectUi.enabled` (= isEcarxIhu, `@VisibleForTesting var override`).

## Решения
- Точку доступа ЧИТАЕМ (SSID/пароль/диапазон/канал), свою не задаём. Единственная правка: перевод диапазона 2,4→5 ГГц с apChannel=0, только если точка выключена или к ней 0 клиентов и не включено «Не менять диапазон»; прежняя конфигурация сохраняется JSON для «Вернуть прежние настройки точки».
- Права: pm grant/appops/USB «Always» — через root или LocalAdb; пароль точки — только root (uid 0). DUMP выдать один раз → частота точки в каждой сессии через `IBinder.dump("wifi")` (как LogGrab BinderDump), разбор `mReportedFrequency`/`mApConfig.SSID`/`apBand` из блока SoftApManager.
- Переключение провод↔беспровод делает хост через `restartCarPlay`; один контроллер = один транспорт.

## Привилегированный помощник: `shared/src/main/java/com/shilapi/xcertplay/privileged/`
- `PrivilegedShell` (kind ROOT|ADB, run(cmd, timeoutMs): Result(exit,out), close).
- `RootShell` — перенос `../LogGrab/src/com/ihu602/loggrab/RootShell.java` (соседний проект LogGrab): одна долгоживущая su-сессия, маркер кода выхода, проверка `id`→uid=0; бинарник `/sbin/su` если есть, иначе `su` (НЕ /system/xbin/su); сессия на процесс, закрытие после 10 мин простоя; флаг `rootDenied` в prefs — после отказа повторно не спрашивать без нажатия кнопки.
- `AdbPrivilegedShell` — обёртка над `LocalAdb` с маркером как `UsbPermissionSetup.withExitStatus`.
- `PrivilegedAccess.acquire(mayPrompt)`: root (окно Magisk только при mayPrompt) → `LocalAdb.connect(mayAsk=mayPrompt)` → null. Автостарт и смена транспорта — всегда mayPrompt=false.
- `PrivilegedCommands` (экранирование, маркеры), `PrivilegedGrants` (что не выдано → команды → проверка через checkSelfPermission / Settings.System.canWrite / VpnService.prepare==null). Операции: pm grant ACCESS_FINE/COARSE_LOCATION, RECORD_AUDIO, DUMP; appops set ACTIVATE_VPN/WRITE_SETTINGS/SYSTEM_ALERT_WINDOW allow. Таймауты: su 30 с, ADB с подтверждением 60 с, команда 10 с.
- Манифест: DUMP (и позже READ_LOGS) с `tools:ignore="ProtectedPermissions"`, иначе падает `:mobile:lintDebug`.

## Хост без скрытых диалогов (CarPlayHostActivity.kt)
- `requestVpnConsentThroughAdb` (~737): VpnConsentViaAdb.grant → PrivilegedGrants; `requestWirelessPermissions` (~757) и микрофон (~616-620): на IHU сначала PrivilegedGrants(mayPrompt=false), системный диалог последним. VpnConsentViaAdb остаётся как ADB-реализация.

## Меню хоста (жест тремя пальцами) убрать в релизе на IHU
- Жест `onHostTouch` (~4410-4458), меню `buildSettingsMenu` (~1337, монтаж ~1191-1192), открытие `openSettingsMenu` (~4201), подсказка `open_diplay_settings_hint` (~1115-1119, ~878, ~4273).
- `HostSettingsMenuPolicy.enabled(ctx) = override ?: (isDebuggable(ctx) || !VehiclePlatform.isEcarxIhu)` (FLAG_DEBUGGABLE; у common нет BuildConfig). Закрыть ветку жеста, подсказку и сборку меню; `openSettingsMenu` создаёт меню, если его нет. В DiPlayActivity той же политикой скрыть выбор числа пальцев (~1320-1330).
- Дефолты не меняются: `persistMenuSettings` (вкл. saveFps) вызывается только из `saveSettingsAndReconnect` (кнопка «Сохранить» в меню).

## Исправления ревью (пакет 1)
a. `LegacyHotspotRadio.awaitSettled` (~43-59): read() → Reading с `permanent`; постоянные: invalid AP interface, driver reader unavailable, errno=1 (EPERM — факт с машины: из приложения SIOCGIWFREQ даёт errno=1, сейчас это 4 с потерь на каждом старте), errno=13, errno=95, unrecognized driver frequency при band==null → сразу null. `sleep` → `pause: (Long)->Unit`; в `ManualHotspotManager.readRadioFrequency` (~240-260) передавать `{ ms -> synchronized(waitLock) { if (!closed && !isCancelled()) waitLock.wait(ms) } }` (close уже делает notifyAll ~191-193). Тесты: постоянная ошибка → одно чтение без сна; close прерывает ожидание.
b. `WirelessIphoneCandidates.kt:15-21`: при preferIap2Uuid — `(byUuid + byName).distinctBy { it.address }`; тесты порядка и дедупликации; переписать `uuidBeatsNameOnIhu`. В контроллере `selectWirelessBluetoothDevice` (~2138-2190): если кандидатов >1 и никто не на связи — вернуть единственный с UUID, а не бросать исключение.
c. Приоритеты потоков только при isEcarxIhu: ScreenStream.kt:~61, AndroidMediaSink.kt:~833 и ~1371, Ipv6NcmBridge.kt:~64.
d. `DiPlayActivity.askHotspotCredentials` (~2251-2254): одна подсказка: existingWifi → existing_wifi_instructions; isEcarxIhu → ihu_hotspot_hint; иначе copy_these…
e. `values-ru/strings.xml:~517`: «…с точкой доступа самого головного устройства…».

## Пакет 2 (позже): HelperMain (app_process, uid 0) wifi-ap-get / wifi-ap-set-band5 / wifi-ap-restore / usb-default; парсеры SoftApConfigParser (Android 9 DataInputStream: int version 1..3, UTF ssid; v>=2 int apBand, int apChannel; v>=3 boolean hidden; int authType 0/1/4; если !=0 UTF psk), HostapdConfParser (ssid=/ssid2= hex|кавычки, wpa_passphrase=, channel=, hw_mode=), SoftApDumpParser; CarHotspotTethering.disable + HotspotOwnership; channelProbe в ManualHotspotManager; TransportArbiter; приёмники USB ATTACHED/DETACHED в хосте (detach: игнор во время WaitingForReenumeration/SelectingConfiguration, задержка 5 с); RetryBudget(maxRetries=1) с перечитыванием учётных данных перед повтором.
## Пакет 3 (позже): ConnectCoordinator + главный экран с одной кнопкой, SetupGuide off на IHU, «Дополнительно».
