# GATES — Systemic Remediation Plan by Waves

Основано на полном двухпроходном аудите: [audit-report.md](file:///c:/Users/iohan/Documents/Projects/Yokhan/infra/YokhanVPN/docs/audit-report.md) (`94` подтверждённых дефекта, `22` P0).
Политика релизов: [PLATFORM_PARITY.md](file:///c:/Users/iohan/Documents/Projects/Yokhan/infra/YokhanVPN/docs/PLATFORM_PARITY.md) — **каждая волна выходит единой синхронной версией для Windows и Android** (`divergences = 0`).

---

## 1. Целевая планка продукта и 9 корневых рычагов

**Целевая планка:** GATES на Windows и Android ведёт себя как предсказуемый, честный, стабильный коммерческий VPN-клиент:
- Никаких тихих падений, вечных `busy`-залипаний и ложных статусов.
- Рабочий XHTTP-транспорт из коробки на обеих платформах после входа в аккаунт.
- Бесшовное обновление (APK + self-healing Windows EXE/MSI) без сноса службы и Kill Switch.
- Единая аккуратная русскоязычная UI-система без обрезанных кнопок, перекрытий, «потерянных» панелей на десктопе и утечек NekoBox/Shadowsocks.

**9 корневых рычагов (вместо точечного латания симптомов):**
1. **Единый SSOT для хешей, версий и маршрутов** (генерация/проверка из одного источника, запрет дублирующих таблиц).
2. **Честный UI-контракт состояний** (ошибки всегда видны, кнопка всегда делает то, что на ней написано, невалидные действия реально выключены).
3. **Управляемая конкурентность без глобальной заморозки** (разделение долгих операций от навигации/логов/поллинга, отмена без гонок).
4. **Синхронизация контрактов Клиент <-> Бэкенд** (XHTTP на обеих платформах, единый `/api/app/me`, `GATES_DEVICE_PENDING`, manifest v3, `cloak`-фоллбэки).
5. **Настоящий общий UI (`shared/ui`)** — `GatesAccessScreen` на обеих платформах, единый `DashboardStateMapper`, локализованный и контрастный `YokhanFormKit`.
6. **Завершение UI-миграции** — полноценный широкий десктоп Windows + чистая навигация/инсеты/формы Android без гибридных конфликтов.
7. **Надёжный жизненный цикл ОС-службы и установщика** (Win32 Job Object, безопасный MSI-апгрейд, атомарный WFP, правильный `ConnectivityMonitor`, чистый выход из трея).
8. **Честные автообновления** (реальный semver, проверка HTTP-статусов, прогресс, корректный приоритет `.exe`, без ложных «обновление запущено»).
9. **Интеграционная антирегрессионная проверка швов** (реальный IPC, проверка бинарников на диске, HTTP-контракты, визуальный прогон по вьюпортам).

---

## 2. Независимые продуктовые волны

### Wave 0 — Экстренный хотфикс стабильности и релиза (`1.9.17`)
**Цель:** немедленно починить блокеры, которые прямо сейчас ломают подключение, отключение и обновление у пользователей `1.9.16`.
**Закрывает дефекты аудита:** `#1, #2, #4, #9, #10, #16, #17, #18(a)` (`8` P0).

- **Android:**
  1. `XraySidecarPlatform.kt` + `app/build.gradle.kts`: вынести pinned SHA-256 `libxray.so` в единый `BuildConfig` (генерируется из `pinnedAndroidXraySha256` в `app/build.gradle.kts`), удалить дублирующую таблицу в `XraySidecarPlatform.kt`, переписать `XrayExecutableLocatorTest.kt` так, чтобы проверял реальные `jniLibs/*/libxray.so` на диске.
  2. `TestInstance.kt`: вынести запуск XHTTP sidecar в общий helper с `BoxInstance.kt`, чтобы URL-тест XHTTP-профилей реально поднимал и гасил sidecar.
  3. `VpnService.kt`: при запуске через `startForegroundService()` и `prepare(this) != null` сначала вызывать минимальный `startForeground(...)` (или проверять `prepare()` до `startForegroundService()` в `SagerNet.startServiceBlocking()`), затем открывать `VpnRequestActivity` и корректно `stopForeground(STOP_FOREGROUND_REMOVE)` + `stopSelf()`.
- **Windows App & Service & Installer:**
  4. `Main.kt:147`: исправить `Runtime.getRuntime().halt(0)` -> `Runtime.getRuntime().halt(exitCode)`.
  5. `WindowsRuntimeController.kt:2673-2685`: в `stop()` делегировать в `GatesVpn` только если туннель реально запущен через службу (или служба установлена и активна); в Proxy-режиме без службы корректно завершать локальный процесс и возвращать `exitCode = 0`.
  6. `XrayProcessSidecar.kt:150-159,269-271`: сделать `rotateLog` безопасным на Windows (при `AccessDeniedException`/sharing violation пробовать переименование/truncate или продолжать запуск с предупреждением, не срывая XHTTP).
  7. `ConnectivityMonitor.kt:115-141`: убрать ложное срабатывание рестарта от падения *прямого* `systemResult` на `gstatic`/`youtube` (в РФ и при `final="block"` прямой `gstatic`/`youtube` заблокирован!); разделять «упал туннель при живом локальном шлюзе» vs «нет интернета вообще», использовать локальный/разрешённый probe и не крутить бесконечный цикл рестартов в офлайне.
  8. `GatesBootstrapper.cs:119-121` + `main.wxs:123-140,182-186` + `tools/GATES-install.cmd:68`: при апгрейде использовать штатный MSI MajorUpgrade (`msiexec /i`) вместо принудительного `/x` до установки, либо передавать явное свойство `GATES_KEEP_SERVICE=1`, чтобы `CleanupGatesOnUninstall` не сносил `GatesVpn` и `standing-protection.json`; подтягивать `AssemblyVersion`/`Text` бутстраппера из `windowsPackageVersion` при сборке.
- **Acceptance Evidence (Wave 0):**
  - Android `1.9.17` APK установлен на реальное устройство: подключение по XHTTP и URL-тест XHTTP-профиля проходят успешно (лог подтверждает `XraySidecar` started, без `BinaryHashMismatch`); старт из QuickSettings-плитки без VPN-разрешения открывает диалог без краша.
  - Windows `1.9.17`: установка EXE поверх `1.9.16` сохраняет службу `GatesVpn` в состоянии `Running` и `standing-protection.json`; отключение в Proxy-режиме без службы возвращает статус «Отключено» и `exitCode=0`; `--cli` при ошибке возвращает ненулевой код; `ConnectivityMonitor` не перезапускает живой XHTTP-туннель при недоступном прямом `gstatic`.
  - Независимый read-only `verifier` подтверждает все 8 фиксов и `Test-PlatformParity.ps1 -Strict`.

---

### Wave 1 — Честный UX подключения, ошибок, Kill Switch и дашборда (`1.10.0`)
**Цель:** убрать все случаи, когда интерфейс обманывает пользователя, скрывает ошибки или роняет экраны на граничных данных.
**Закрывает дефекты аудита:** `#5, #6, #7, #11, #12, #18(d), #19, #20, #21, #22, #23, #24, #26, #36, #37, #38, #41, #49, #50, #63, #75, #93`.

- **Shared UI & Domain:**
  1. `YokhanDashboardScreen.kt`: явно отрисовывать `ConnectionStatus.Error` и `state.errorMessage` (с кнопкой «Повторить» / «Подробнее»); в `ConnectionTestButton` реально привязать `.clickable(enabled = canRunTest && !testRunning)`, поднять высоту до `44.dp`, добавить `Role.Button`; в `DashboardTelemetryStrip` корректно отображать `Connecting`/`Disconnecting`/`Error` вместо красного «ОТКЛЮЧЕНО»; в `SpeedPanel` защитить `maxLines=1` от обрезки на `360dp`; убрать обманчивые статичные 3/4 полосы в `SignalBox`.
  2. `YokhanDashboardScreen.kt` + `docs/rocket-scene-tokens.md`: синхронизировать `RocketY`/`sceneHeight` с SOT; починить реконнект во время `Disconnecting` (ракета не падает вниз); выровнять время тёмной темы `Disconnecting` на Android с Windows; вынести чтение `animateFloat()` в `WaveLine` внутрь `DrawScope` (0 лишних рекомпозиций в секунду) и стабилизировать `rememberDashboardPulse`.
  3. `YokhanRouteKit.kt`: защитить `YokhanRouteProgressBar` от `NaN`/`Infinity` (`if (progressFraction.isFinite()) ... else 0f`).
  4. `DashboardState.kt` + `Main.kt`: перевести Windows на общий `DashboardStateMapper.from(...)`, убрать `"VLESS · "` при пустой группе, починить округление `1024 KB/s` -> `1.0 MB/s`, вынести русские строки из domain в `UiLabels`.
  5. `IncidentRecorder.kt` + `ConnectionQuality.kt`: чинить recovery по `monotonicMillis` (без зависимости от совпадения `wall` ms), не блокировать recovery навсегда на `UNKNOWN`, безопасно обрезать `pendingArchives` до `<= 4` без краша `init`, кэшировать архивные ID; исправить целочисленное деление `<1 kbps` в `ConnectionQuality`.
- **Windows Kill Switch, Ошибки и Конфиг:**
  6. `WindowsKillSwitch.kt` + `Main.kt` + `WindowsUiMessages.kt`: устранить противоречие подписи «ОТКЛЮЧИТЬ VPN» / «СТОП» vs действия `connect`; сделать 3-шаговое включение Kill Switch атомарным с откатом; явно поддержать или валидировать правила по имени `.exe` с понятной подсказкой до включения; замапить `GATES_PROTECTION_CONFLICT` и ВСЕ команды в `WindowsUiMessages.kt`; не выдавать сырые пути `C:\Users\...` в статус-бар; отключать доменный RU-обход при активном Kill Switch (или явно предупреждать).
  7. `Main.kt` + `WindowsProductScreens.kt`: оставить **один** источник отображения уведомлений (закрываемый тост/баннер с автоскрытием для `OK` и ручным закрытием для ошибок, с корректным нижним отступом на десктопе — убрать дублирование `lastMessage` сверху и снизу).
  8. `WindowsRuntimeController.kt`: защитить `readConfig()` от битого JSON (бэкап повреждённого файла + чистое восстановление дефолта вместо краша); сериализовать `autoUploadRecoveryReports` через `profileStore.transaction`; брать `startedAt` сессии TUN из метаданных старта службы (не из `config.json.lastModified()`); добавить `xhttp` в `selectWindowsDnsProxyOutbound` и в определение маршрута `AUTO` в TUN-режиме; пробрасывать `accessFailure`/`accessPending` из `connect()`.
- **Android Split-Routing & AppManager:**
  9. `AppManagerActivity.kt` + `AppListActivity.kt`: ждать готовности `PackageCache` перед `initProxiedUids()` (никогда не затирать `DataStore.individual` на холодном старте); синхронизировать UI-переключатель RU-обхода с `WholeTrafficMode` (показывать явный баннер, если «Весь трафик» перекрывает исключения); вынести `reloadService()` с Main thread на `Dispatchers.IO`.
- **Acceptance Evidence (Wave 1):**
  - Искусственный обрыв/ошибка подключения показывает понятную ошибку на дашборде обеих платформ; кнопка теста не кликается в `Disconnected`.
  - Включение/выключение/сбой Kill Switch на Windows проверены вживую: кнопка всегда соответствует действию, при ошибке шага 2–3 откат чистый, уведомление показывается один раз и закрывается.
  - Холодный запуск Android -> мгновенный переход в «Приложения» не затирает сохранённый список.
  - Визуальная проверка Desktop (`1080x760` + `400x620`) и Android (`360x800` + `fontScale=1.3`).

---

### Wave 2 — Авторизация, Онбординг и Контракты Клиент <-> Бэкенд (`1.10.1`)
**Цель:** закрыть все тупики входа/выхода/восстановления доступа и обеспечить реальный паритет XHTTP и API между Windows, Android и бэкендом.
**Закрывает дефекты аудита:** `#3, #8, #13, #14, #15, #18(b), #18(c), #25, #28, #30(WiseTree/Access), #44, #45, #53(parity), #59(a), #70, #71, #76(bootstrap), #85(contracts)`.

- **Бэкенд + Контракты (`YokhanIndependentVPN` + `YokhanVPN`):**
  1. **XHTTP для Windows из коробки:** либо отдавать XHTTP outbound в `/api/app/singbox` (когда включён XHTTP для устройства), либо перевести `WindowsRuntimeController` на загрузку `/api/app/xhttp` (аналогично Android) и включить `xhttp` в `AUTO`-маршрутизацию; гарантировать, что офлайн-правка правил не затирает рабочий `config.json` (проверять `xrayPinProvider()` до записи файла и кэшировать последний резолв IP для офлайн-правок).
  2. **Android multi-device sync:** убрать обращение к несуществующему `GET /api/app/profiles` (404), брать список устройств из `GET /api/app/me` (`"devices"`), убрать deprecated `profile=nekobox` и тихий проглатывающий фоллбэк.
  3. **Единые коды доступа и манифест v3:** добавить `GATES_DEVICE_PENDING` (HTTP 409) и `REQUEST_OPEN` в `WindowsAccessRecovery.kt`; поддержать `MANIFEST_V3_POLICY_VERSION = 3` и маршруты `nl-tcp`/`xhttp` в `YokhanRouteManifestVerifier`/`Manager`; разрешить офлайн-фоллбэк на просроченный подписанный кэш при недоступности сети (разделяя `verifyFresh` и `verifyOfflineFallback`).
  4. **Устойчивость recovery/access API:** добавить `cloak.yokhan.xyz` + локальный прокси-фоллбэк в `requestAppAccess`, `WindowsRecoveryDelivery` и `AndroidRecoveryDelivery`; убрать устаревший `cloak.yokhanfitness.ru` из `WindowsRoomNetContract.kt`.
- **Auth & Access UX (Windows + Android + `shared/ui`):**
  5. **Android `YokhanKeycloakAuth.kt`:** сбрасывать `mutableBusy` при возврате в `onResume` (если нет активного token exchange) + добавить явную кнопку «Отменить вход»; передавать `Intent` через `Activity` extras/SavedState вместо статического `deliveredResult`; на `signOut()` вызывать Keycloak end-session (или `prompt=login` на `startYokhanForceLogin`), очищать импортированный профиль/bootstrap и при `INVALID_GRANT` стирать мёртвый `AuthState` с диска.
  6. **Windows Auth:** исправить гонку `authJob` (не перетирать активный job, пробрасывать `CancellationException`, ждать завершения перед новым `login()`); добавить явную кнопку «Войти по QR / коду» (`loginWithDeviceCode`) рядом с браузерным входом и убрать вводящий в заблуждение текст про телефон для `127.0.0.1` (`localhost`/`[::1]` не показывают QR); в `logout()` останавливать активный туннель и удалять `account.singbox.json`; вынести HTTP-запрос `freshAccessToken` из-под файлового лока; при истечении 15-мин Wise Tree переводить юзера на понятный экран продления/входа.
  7. **Единый `GatesAccessScreen` на обеих платформах:** не очищать поле Wise Tree до успешного ответа; закрыть все кнопки по `busy || bootstrapBusy`; подключить `GatesAccessScreen` на Android (онбординг, «Запросить доступ», `accountLabel`, Wise Tree, выход) вместо скрытых блоков в `ConfigurationFragment`; починить `Ctrl+V` на экране входа Windows.
- **Acceptance Evidence (Wave 2):**
  - Свежий вход через Keycloak на Windows и Android под чистым пользователем автоматически выдаёт рабочий XHTTP-профиль без ручного импорта.
  - Сценарии: отмена браузера на Android -> кнопки сразу разблокированы; «Выйти» на обеих платформах -> туннель остановлен, профиль очищен, повторный вход позволяет выбрать другой аккаунт; QR-вход на Windows сканируется телефоном и авторизует ПК; Wise Tree при опечатке сохраняет введённую фразу.

---

### Wave 3 — Капитальная чистка UI, Навигации, Форм и Десктопного UX (`1.10.2`)
**Цель:** закрыть главную жалобу пользователя («многие UI-функции работают очень криво») — сделать интерфейс цельным, отзывчивым, без перекрытий, мёртвых кнопок и обрезанного контента на обоих клиентах.
**Закрывает дефекты аудита:** `#18(e), #27, #29, #30, #31, #32, #33, #35, #43, #52, #53(crash), #61, #62, #64, #65, #66, #67, #68, #69, #72, #73, #74, #77, #78, #79, #80, #81, #82, #83, #84, #86, #87, #88, #89, #90, #91, #92, #94`.

- **Windows Desktop UI & Interactions:**
  1. **Полноценный широкий `WindowsAppRoutingScreen` (`>=820dp`):** вернуть в двухколоночную раскладку списки правил («Через GATES» / «Напрямую»), ручной ввод, DnD-зоны, ПКМ-меню и **отрендерить `activeNetworkContent` («Кто сейчас в сети»)**; починить удаление `DIRECT`-правил по имени процесса; убрать сброс вкладки при завершении фонового сканирования; исправить текст пустого поиска; починить сканер приложений (не забивать лимит 80/280 мусором `System32`, всегда доходить до `HKCU`, поддержать IPv6 в `WindowsActiveConnections`).
  2. **Надёжный Drag-and-Drop:** починить `NativeFileDropTarget.drop()` (не звать `rejectDrop()` после `acceptDrop()`, всегда `dropComplete(false)` в `finally`); маршрутизировать `.singbox`/`.gates`/`.conf`/`.txt` с JSON-контентом в импорт профиля, а не в `import-sub`; сбрасывать `inAppDragPointInRoot` в `DisposableEffect.onDispose` и при потере фокуса окна.
  3. **Разблокировка навигации от `busy`:** разделить глобальный `busy` на локальные флаги (`connecting`, `probingRoutes`, `exportingBundle`, `updating`), чтобы юзер всегда мог переключиться в Логи/Настройки/Диагностику и нажать `Esc`.
  4. **Десктопные формы, скролл и полировка:** сохранять несохранённые черновики в сетевых настройках при фоновых снапшотах + добавить inline-валидацию портов и MTU; подключить `GatesVerticalScrollbar`/`GatesLazyVerticalScrollbar` на длинных экранах; перевести `WindowsLogsScreen` на `LazyColumn`; убрать синхронный `File.exists()` на EDT и `powershell.exe`+`Add-Type` (перевести оповещение прокси на JNA `wininet`); починить pipe-deadlock в `runProcess`; сохранять позицию и maximized-состояние окна; убрать дубль `"04"`, путь разработчика `YokhanIndependentVPN/.tmp` и несоответствия `activeRouteTitle`/`routeProtocol`; показывать путь и кнопку «Открыть папку» после `support-bundle`.
- **Android UI, Navigation & Forms:**
  5. **Чистая навигация и инсеты:** удалить мёртвый `openNavigationMenu()` и осиротевшие недостижимые маршруты; вернуть явную кнопку «Назад» (`onBack = ::finish`) в `ScannerActivity`, `AssetsActivity`, `StunActivity`, `ConfigurationFragment(select=true)`; добавить корректный `bottomInset` для `ShellBottomNavigation` в `YokhanFormScreen` и для `snackbar()`-якоря (чтобы `APPLY`/`CANCEL` и снэкбары не уходили под панель); перевести не-Home фрагменты в `hide`/detach при переключении на Главную.
  6. **Унификация форм и экранов Android:** убрать двойные `Save/Cancel` (отказаться от legacy `R.menu.profile_config_menu` там, где есть `YokhanFormScreen`, провести все сохранения через единый `saveForm()`, делать `reloadService` вместо полной остановки VPN); привязать `PopupMenu` профиля на дашборде к реальной anchor-вьюшке вместо `decorView`; исправить `isAdded`-краши в `ConfigurationFragment`, утечку `AlertDialog` при Move, `StunActivity` (не закрываться на ошибке), `ScannerActivity` (не вызывать `finish()` до завершения импорта), `GroupFragment` (переживать пересоздание на SAF и убрать `subscription!!`), `UsbBridgeSettingsFragment`/`SettingsAdvancedFragment` (не стирать правки на `onResume`, обновлять статус USB Bridge, предупреждать о несохранённых изменениях), единый каталог гео-ассетов в `AssetsActivity` и `RouteHubFragment`, `userOrder` реиндексацию при `moveRule`/`moveGroup`, `Dispatchers.IO` и case-insensitive `.json` в `ToolsFragment`, асинхронный `urlTest()` вне пула Binder (без 6 авто-проб при каждом `onResume`).
- **Shared Design System, Локализация и Доступность:**
  7. **Локализация и контраст `shared/ui`:** локализовать все кнопки/статусы `YokhanFormKit` (`Загрузка...`, `Сохранение...`, `Сохранить`, `Применить`, `Отмена`, `Сбросить`, `Открыть`) и остатки английских строк в Android-фрагментах; заменить off-palette `YokhanRed`/`YokhanGreen` на `colors.danger`/`colors.success`; поднять контраст `YokhanLightPalette` до WCAG AA (`>= 4.5:1`); подключить бандленные `jetbrains_mono_medium.ttf`/`semibold.ttf`; добавить `KeyboardType.Number`, toggle пароля, `imePadding()`, `ReadableMaxWidth`, `Role.Button/Switch/Checkbox`, `contentDescription`, галочку в `YokhanCheckboxRow`, `>= 44dp` тач-таргеты; адаптировать `GatesBottomNavigation` к узким экранам и `fontScale >= 1.3` + визуально гасить `enabled=false`; убрать legacy-утечки (`ic_qu_shadowsocks_launcher`, `"BUFF IT GATES"`, `"SN Link"`, `nekoLog`).
- **Acceptance Evidence (Wave 3):**
  - Windows `1080x760`, `1440x900` и `400x620`: все 6 вкладок кликабельны во время фоновых операций, в «Приложениях» работают обе колонки + «Кто сейчас в сети» + DnD + ПКМ, логи плавно скроллятся со скроллбаром.
  - Android `360x800` и `390x844` (обычный шрифт + `fontScale=1.3`): нижняя панель ничего не перекрывает, на всех дочерних экранах есть «Назад», нет двойных кнопок сохранения, нет английских обрывков и NekoBox/Shadowsocks-артефактов, `PopupMenu` открывается у нажатой карточки.

---

### Wave 4 — Служба Windows, Устойчивость Sidecar, Трей и Автообновления (`1.10.3`)
**Цель:** устранить зависания службы, зомби-процессы, утечки системного прокси, тихие падения sidecar и нечестные сценарии автообновления.
**Закрывает дефекты аудита:** `#34, #40, #42, #46, #47, #48, #51, #54, #55, #56, #57, #58(b,c), #59(b), #84(TileService), #85(supervisor)`.

- **Windows Service & Process Hygiene:**
  1. `LoopbackControlServer.kt` + `SerializedTunnelSupervisor.kt`: увеличить TCP `backlog` (`>= 16`), отделить неблокирующий read-only снапшот статуса/диагностики от тяжёлого замка `start`/`stop`, синхронизировать таймауты (`start` бюджет `<= 22s` < клиентского `30s`), убрать двойной `requestStop()` и проверять WFP-политику на `AlreadyRunning`.
  2. `SingBoxProcessLauncher.kt` + `XrayProcessSidecar.kt`: запускать дочерние процессы в Win32 Job Object с `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`, добавить pre-launch очистку зависших `sing-box.exe` и `destroyForcibly()` фоллбэк.
  3. `WindowsFilteringPlatformBackend.kt` + `SelectedExecutableProtection.kt`: сделать `replaceDynamicRules` атомарным (в одной транзакции WFP — добавление новых фильтров / удаление старых без окна дропа), проверять полный набор IPv4+IPv6 правил в `status()`, не глотать ошибки в `restorePersisted()`.
  4. `WindowsRuntimeServiceManager.kt`: сбрасывать `sc failure GatesVpn reset= 0 actions= ""` перед принудительной остановкой при обновлении бинарников.
  5. `Main.kt` + `NativeTray.kt`: при выходе из трея/окна останавливать standalone-туннель и гарантированно откатывать System Proxy (`restoreSystemProxyOnStop`); вместо тихого сброса кликов в трее при `busy` ставить последнее действие в очередь/показывать статус; добавить `win.requestFocus()` на «Открыть» и динамическую подпись пункта сворачивания; убрать UAC-шторм на `--autostart` и скрытые 8 `curl.exe` на каждый коннект.
- **Android Sidecar, Notification & Tile:**
  6. `BoxInstance.kt` + `XraySidecarSupervisor.kt`: подключить периодический `tick()` watchdog в корутине службы для автоперезапуска упавшего `libxray.so`; выбирать свободные loopback-порты динамически (вместо жёстких `28080`/`28081`).
  7. `XhttpEntryRelay.kt`: убрать глобальный `synchronized(dialLock)` на время DNS/TLS/ServerHello (ограничить синхронизацию только короткой мутацией кэша).
  8. `ServiceNotification.kt` + `TileService.kt`: добавить `.setPackage(service.packageName)` в `resetUpstreamAction` `PendingIntent`, использовать `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)`; обработать `BaseService.State.Idle` и `tapPending` визуально в `TileService`.
- **Автообновления (Android + Windows + Backend):**
  9. `YokhanAppUpdater.kt`: проверять `response.isSuccessful` (при 4xx/5xx показывать ошибку при ручной проверке), писать `LAST_AUTO_CHECK_KEY` только после успешного ответа, заменить `contains` на реальное сравнение semver, проверять `activity.isFinishing`/`isDestroyed` перед диалогом, добавить прогресс-бар и mutex загрузки, валидировать `https://` и учитывать `protocol=2` (`signer_sha256`, `migration`).
  10. `WindowsUpdateDistribution.kt` + `WindowsShellChrome.kt` + `server/bot/app_release.py`: исправить ложное «Обновление загружено и запущено.» (если нет `windowsUpdateSignerSha1` или открыт браузер — писать честно «Открыта страница загрузки обновления»); вести клик по бейджу «ОБНОВА» в раздел обновлений; в `app_release.py` приоритизировать `.exe` (self-healing bootstrapper) над `.msi` (или отдать явный параметр `format=exe|msi`).
- **Acceptance Evidence (Wave 4):**
  - Принудительное убийство `Gates.Service` мгновенно гасит дочерние `sing-box.exe` и `xray.exe` (Job Object verified в Task Manager).
  - Выход из Windows GUI в Proxy-режиме снимает `ProxyEnable=0` в реестре; параллельные `status`-запросы во время `start` не таймаутятся.
  - На Android принудительное убийство процесса `libxray.so` вызывает автовосстановление через `tick()`; кнопка «Сбросить подключения» в шторке срабатывает на Android 14/15; при отключённом интернете ручная проверка обновления показывает ошибку, а не «У вас последняя версия».

---

### Wave 5 — Антирегрессионный интеграционный контур и чистота архитектуры (`1.10.4`)
**Цель:** закрыть «иллюзию тестов» (`#60`) и предотвратить возвращение всех разобранных классов багов в будущих релизах.
**Закрывает дефекты аудита:** `#60`, `#25(decision/cleanup)`, `#91`.

1. **SSOT-тесты целостности:** тест сверки `XraySidecarPlatform` vs `app/build.gradle.kts` vs реальных `jniLibs/*/libxray.so`; тест сверки версии в `GatesBootstrapper.cs`/`manifest` vs `windows-app/build.gradle.kts`; расширение `tools/Test-PlatformParity.ps1` на проверку API-эндпоинтов и общих экранов.
2. **Реальные интеграционные тесты швов:**
   - Реальный TCP-раундтрип `WindowsRuntimeServiceClient` <-> `LoopbackControlServer` (HMAC nonce, конкурентные `status` во время `start`, таймауты).
   - Тесты `YokhanRouteManifestVerifier` (v2, v3, истёкший кэш в офлайне, поддельная подпись).
   - Тесты `YokhanAppUpdater` (HTTP 503/429, semver `"1.9.16"` vs `"1.9.1"`, двойной запуск загрузки).
   - Тесты `WindowsAccessRecovery` (`GATES_DEVICE_PENDING`, `REQUEST_OPEN`, `GATES_PROTECTION_CONFLICT`) и `WindowsUiMessages` (ни одна известная команда не падает в дефолтное «Не удалось сохранить изменения.»).
   - Автопрогон Pester/контракта MSI-апгрейда (проверка сохранения `GatesVpn` и `standing-protection.json`).
3. **Уборка техдолга:** либо подключить `FailoverStateMachine` к реальному выбору маршрутов, либо удалить мёртвый неиспользуемый код; выровнять пакеты `com.yokhan.gates.shared.*` в `shared/`.
- **Acceptance Evidence (Wave 5):**
  - Все новые интеграционные тесты зелёные в CI/локально; независимый `verifier` проверяет отсутствие регрессий и воспроизводит все ключевые user journeys на Windows + Android.

---

## 3. Система гарантий от повторения ошибок (Prevention Architecture)

Принцип: **текстовые правила агенты и люди иногда забывают; компилятор, Gradle-таск, контрактный скрипт и CI-гейт не забывают никогда.** Поэтому каждый системный замок внедряется **прямо в той же волне**, где чинится класс багов, а не откладывается «на потом».

### Матрица «Корневая проблема -> Непробиваемый замок»

| Корневая ошибка (из Pass 2) | Конкретный механизм защиты (что создаём / меняем) | Тип замка | Когда срабатывает | Волна |
| :--- | :--- | :--- | :--- | :---: |
| **1. Раздвоение SSOT** (хеши `libxray.so`, версия `1.9.1` в бутстраппере, `DashboardStateMapper`) | 1) Генерация `BuildConfig.PINNED_XRAY_SHA256_*` из `app/build.gradle.kts` + удаление таблицы в `XraySidecarPlatform.kt` + тест реальных файлов `jniLibs/*/libxray.so` на диске.<br>2) Инъекция `windowsPackageVersion` в `GatesBootstrapper.cs`/`manifest` на этапе `packageExe`.<br>3) Единый `DashboardStateMapper.from(...)` на обеих платформах. | Compile-time SSOT + Build Gate | Сборка / unit-test (до упаковки APK/EXE) | Wave 0, Wave 1 |
| **2. UI врёт о статусах и ошибках** (`Error` спрятан, `else ->`, неверная кнопка Kill Switch, 12+ команд без текстов) | 1) Замена `else ->` на **исчерпывающий `when`** по sealed/enum (`ConnectionStatus`, `WindowsProtectionState`, `WindowsAccessCode`, `WindowsCommandId`).<br>2) Табличный тест `WindowsUiMessagesCoverageTest` — падает, если любая команда или код ошибки не имеет осмысленного текста.<br>3) Compose UI тест: при `Disconnected` кнопка теста `assertIsNotEnabled()`, при `Error` виден `errorMessage`, у Kill Switch действие == подписи. | Компилятор + UI-тесты | Компиляция + `:shared-ui:allTests` / `:windows-app:test` | Wave 1 |
| **3. Массовое глушение ошибок (`129 catch (_:)`) и `halt(0)`** | Новый Gradle-гейт `checkGatesStaticGuards` (в `check` всех модулей): запрещает `catch (_:` без явного `// intentional-ignore: <причина>`, запрещает перехват `CancellationException`/`InterruptedException` без rethrow, запрещает `halt(0)` в CLI-обработчиках. | Gradle Build Gate | Каждый `gradlew check` / CI / Pre-release | Wave 0, Wave 1 |
| **4. Разрыв контрактов Клиент <-> Бэкенд** (404 `/api/app/profiles`, Windows без XHTTP, manifest v3, `GATES_DEVICE_PENDING`) | Новый скрипт **`tools/Test-ApiContractParity.ps1`**: парсит реальные маршруты и коды ошибок из `YokhanIndependentVPN/server/bot/subscription.py`, `app_routes.py`, `app_manifest_v3.py`, `app_release.py` и сверяет каждый `/api/app/*` вызов и `GATES_*` код в Windows и Android клиентах. Падает при любом 404/устаревшем URL (`profile=nekobox`, `yokhanfitness.ru`) или несовместимой версии манифеста. | Cross-Repo Contract Gate | Pre-release Gate + локальный `Test-PlatformParity.ps1` | Wave 2 |
| **5. Ложный паритет `shared/ui` и деградация UI при ресайзе** (пропавшие панели на `>=820dp`, перекрытия на Android, английские кнопки) | 1) Расширение `tools/Test-PlatformParity.ps1 -Strict`: проверяет, что ключевые компоненты `shared/ui` (`GatesAccessScreen`, `DashboardStateMapper`) реально используются на **обеих** платформах, а не на одной.<br>2) Расширение `checkWindowsUiUsesDesignTokens` -> общий `checkSharedUiDesignGuards` (запрет off-palette цветов, английских UI-строк в `shared/ui`, легаси-брендов `BUFF IT`/`SN Link`/`ic_qu_shadowsocks`/`nekoLog`).<br>3) Автоматический UI-матричный прогон (`1080×760`, `400×620`, `360×800`, `fontScale=1.3`) на наличие ключевых тест-тегов, отсутствие перекрытий с `ShellBottomNavigation` и кликабельность вкладок при `busy=true`. | Parity Gate + Design Gate + Compose UI Tests | `gradlew check` + Pre-release Gate | Wave 3 |
| **6. Снос службы `GatesVpn` при EXE-апгрейде и утечки процессов/прокси** | 1) Расширение `Test-GatesInstallerContract.ps1` + Pester: статический запрет на `/x` перед `/i` в `GatesBootstrapper.cs` и `GATES-install.cmd` без флага сохранения службы; проверка наличия обработки `UPGRADINGPRODUCTCODE` в `main.wxs`.<br>2) Автотест `ConnectivityMonitor` (матрица: РФ/блок `gstatic`, офлайн, упавший туннель).<br>3) Автотест `XrayProcessSidecar.rotateLog` с реально заблокированным `FileChannel.lock()` файлом `xray.log > 5 MiB`.<br>4) Реальный TCP loopback-тест `WindowsRuntimeServiceClient <-> LoopbackControlServer` + проверка инварианта `maxStartBudgetMs < clientReadTimeoutMs`. | Installer Gate + Real OS/IPC Integration Tests | `gradlew :windows-service:test :windows-app:test` + `packageMsi`/`packageExe` | Wave 0, Wave 4, Wave 5 |
| **7. Хрупкие автообновления и ложные «обновление запущено»** | Контрактные тесты `YokhanAppUpdater` (HTTP 503/429, semver `"1.9.16" > "1.9.1"`, сохранение кулдауна при офлайне, mutex двойного клика) и `WindowsUpdateDistribution` (проверка честного текста при отсутствии `signerSha1`). | Unit + Contract Tests | `gradlew check` | Wave 4 |
| **8. Обход проверок при сборке/релизе агентами или руками** | 1) Единый релизный скрипт **`tools/Invoke-GatesReleaseGate.ps1`**, вшитый обязательным шагом в `scripts/build-android-release.ps1`, `:windows-app:packageMsi` и `.github/workflows/release.yml` (нельзя собрать релиз мимо гейта).<br>2) Проектный скилл **`.agents/skills/gates-release-gate/SKILL.md`** + правило в `AGENTS.md`: релиз нельзя публиковать без зелёного `Invoke-GatesReleaseGate.ps1`, живого smoke-подтверждения (Android + Windows) и вердикта независимого `independent-verifier`.<br>3) Pre-edit/post-edit подсказка в хуке (`.claude/hooks/verify-gate.sh` + Windows `tools/Test-GatesQuickGate.ps1`): при правке `jniLibs/`, `Xray*`, `main.wxs`, `GatesBootstrapper.cs`, `subscription.py`, `shared/ui/` автоматически требует прогон профильного гейта. | Hard Release Gate + Agent Skill + Hook | Перед каждым коммитом / сборкой / публикацией | Wave 0 -> Wave 5 |

### Какие конкретные артефакты профилактики появятся в репозитории
1. **Gradle-гейты (автоматически в `gradlew check` и CI):**
   - `verifyAndroidXrayParity` (единый `BuildConfig` SSOT + сверка с `jniLibs/*/libxray.so`).
   - `checkGatesStaticGuards` (анти-`catch (_:)`, анти-`halt(0)`, анти-легаси бренды `BUFF IT`/`SN Link`/`shadowsocks`/`yokhanfitness.ru`).
   - `checkSharedUiDesignGuards` (off-palette цвета, локализация `YokhanFormKit`, `shared/ui` паритет).
   - Инъекция версии `windowsPackageVersion` в `GatesBootstrapper.cs`/`manifest` на этапе сборки.
2. **PowerShell / CI скрипты в `tools/`:**
   - `tools/Test-ApiContractParity.ps1` (клиент Windows + Android <-> бэкенд `YokhanIndependentVPN`).
   - `tools/Test-GatesInstallerContract.ps1` + `Test-GatesInstallerContract.Tests.ps1` (расширение на upgrade-путь бутстраппера и `main.wxs`).
   - `tools/Test-PlatformParity.ps1` (расширение: реальное использование общих экранов `shared/ui`, а не только grep по одному слову).
   - `tools/Invoke-GatesReleaseGate.ps1` (единая кнопка «можно ли выпускать релиз», встроенная в сборочные скрипты и CI).
3. **Интеграционные тесты реальных швов:**
   - `LoopbackIpcIntegrationTest.kt` (реальный TCP `WindowsRuntimeServiceClient <-> LoopbackControlServer`).
   - `XrayLogRotationWindowsLockTest.kt` (реальная блокировка файла Windows).
   - `ConnectivityMonitorMatrixTest.kt` (сценарии РФ / блок `gstatic` / офлайн / реальный обрыв туннеля).
   - `WindowsUiMessagesCoverageTest.kt` + `WindowsDesktopUiSmokeTest.kt` (`1080×760` + `400×620`).
   - `YokhanRouteManifestVerifierTest.kt` (v2/v3 + просроченный офлайн-кэш) + `YokhanAppUpdaterContractTest.kt`.
4. **Агентские правила, скилл и хук:**
   - `.agents/skills/gates-release-gate/SKILL.md` — пошаговый обязательный регламент выпуска GATES (запрещает самосертификацию и ручную сборку мимо гейтов).
   - Обновление `AGENTS.md` — добавление `GATES Prevention & Release Gate` рядом с `Cross-Platform Parity Gate`.
   - `tools/Test-GatesQuickGate.ps1` + обновление `.claude/hooks/verify-gate.sh` — контекстный запуск нужного гейта по изменённым файлам.

---

## 4. Явный Cut / Non-Goals (что сознательно НЕ делаем сейчас)

- **Не делаем `R5` (разделение Android на два APK: Shell + Network Provider)** — это отдельный архитектурный проект с риском сломать существующих пользователей; сначала доводим текущий единый клиент до 10/10 по стабильности и UX.
- **Не переписываем унаследованные протокольные proxy-beans NekoBox (`io.nekohasekai.sagernet.fmt.*`)** — трогаем только GATES-швы (`Xhttp*`, `BoxInstance`, `TestInstance`, `VpnService`, `ServiceNotification`, `TileService`).
- **Не меняем живые серверные транспорты Xray/Nginx на Finland/Aeza** в рамках клиентских волн (кроме строго согласованного API-контракта `/api/app/singbox` или `/api/app/xhttp` и приоритета `.exe` в `app_release.py` в Wave 2/4).
- **Не покупаем/не внедряем EV Authenticode сертификат кодом** — это организационное решение владельца; в коде лишь делаем честное поведение, когда сертификат отсутствует, и готовую поддержку, когда он появится.
- **Не изобретаем фиктивные метрики** для декоративного `SignalBox` — либо привязываем к реальному качеству соединения (`ConnectionQuality`), либо убираем визуальный шум.
