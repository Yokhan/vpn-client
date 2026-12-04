# GATES — Deep Critical Product, UX, UI & Engineering Audit (1.9.16 Baseline)

Дата аудита: `2026-12-04`
Аудированная ревизия: `YokhanVPN` (`release/gates-1.9.16`, коммит `1c3fbe9`) + API-контракты `YokhanIndependentVPN` (`docs/product-standard-20261108`, коммит `291345e`)
Метод: двухпроходный сквозной аудит (`Pass 1`: 4 параллельных трека по всему коду + сверка со спецификациями -> `Pass 2`: перепроверка P0 и охота за сквозными антипаттернами).

> [!CAUTION]
> **СРОЧНЫЙ БЛОКЕР В ВЫЛОЖЕННОМ ANDROID `1.9.16` (найти удалось именно этим аудитом):**
> При обновлении Android `libxray.so` до `26.11.9` хеши были обновлены в `app/build.gradle.kts:65-67`, но в `app/src/main/java/io/nekohasekai/sagernet/bg/proto/XraySidecarPlatform.kt:22-25` осталась **вторая захардкоженная таблица `PINNED_SHA256_BY_ABI`** со старыми хешами (`ce8f18c44e...` / `894651c1de...`). На каждом запуске XHTTP-туннеля на Android `createSupervisor()` возвращает `null` (`BinaryHashMismatch`), и подключение падает с ошибкой `"XHTTP route requires the Xray sidecar, which is unavailable in this build"`. Unit-тест `XrayExecutableLocatorTest.kt:87-91` проверял старые константы сам против себя и пропустил регресс. Требуется немедленный хотфикс **Wave 0 (`1.9.17`)**.

---

## 1. Честный статус относительно спецификаций (Real Status vs Spec)

### На какой стадии проект реально находится
- **Формально:** `docs/parity-manifest.json` и `tools/Test-PlatformParity.ps1` рапортуют `unifiedVersion=1.9.16, divergences=0`, а в репозитории ~636 unit-тестов проходят зелёным.
- **Фактически:** продукт находится на стадии **рабочего транспортного прототипа с хрупким, рассогласованным UI/UX и разорванными швами между слоями** (`R1–R3` частично готовы, `R4` начат, `R5–R10` не закрыты; заявленный паритет Windows <-> Android в значительной мере «бумажный» — проверяет наличие имён классов/строк, а не реальный UX и не сетевые контракты).

### Что реально работает хорошо (сильный фундамент — сохранять и не ломать)
1. **Криптография и безопасность локального IPC/хранилищ:** взаимная HMAC-SHA256 аутентификация с 32-байтными nonce (`ControlAuthentication.kt`), DPAPI-шифрование и атомарные записи (`WindowsEncryptedJsonStore.kt`, `WindowsAtomicStore.kt`), ACL на `control.token`, защита от symlink в `WindowsIncidentStore.kt`, строгий валидатор sing-box JSON (`SingBoxConfigValidator.kt`), редакция секретов в логах (`WindowsRuntimeController.kt:5442-5464`).
2. **Низкоуровневый WFP x64 ABI и изоляция XHTTP loop-avoidance:** корректный layout нативных структур (`WfpNativeStructures.kt`), `Reference.reachabilityFence`, привязка к физическому интерфейсу и исключение IP сервера из TUN-маршрутов (`WindowsXhttpTransport.kt`, `XrayConfigBuilder.kt`).
3. **Базовая дизайн-система и draw-phase анимация звёзд/ракеты:** `YokhanDesignSystem.kt`, `YokhanSpaceBackground.kt` (уважает `MotionDurationScale`, читает время только в `DrawScope`), `DashboardRocket` на `graphicsLayer`.
4. **Чистая политика комплаенса и транзакционный бэкап Android:** `WholeTrafficPolicy.kt`, `VpnAppRoutePlanner.kt`, `RuCompatibilityClassifier.kt`, транзакционный `BackupImportCoordinator` (`ToolsFragment.kt:855-1152`).
5. **Нативный `.lnk`-парсер и восстановление трея после перезапуска Explorer:** `WindowsShortcut.kt`, watchdog в `NativeTray.kt`, single-instance lock (`WindowsSingleInstance.kt`).

### Что сломано, работает криво или «притворяется готовым»
1. **UI регулярно врёт пользователю о состоянии системы:** дашборд молча глотает `ConnectionStatus.Error` и `errorMessage`; кнопка «Отключить VPN» при Kill Switch может запускать `connect`; 12+ команд показывают «Не удалось сохранить изменения.» при любых ошибках; обновление без подписи рапортует «Обновление загружено и запущено.».
2. **Обе платформы имеют битые core-сценарии (P0):** Android XHTTP сломан хешем в `XraySidecarPlatform.kt` + `UrlTest` не поднимает sidecar + `VpnService` падает на Android 12+ без разрешения; Windows `stop()` в Proxy-режиме всегда «падает», `--cli` всегда возвращает exit code `0`, `GatesBootstrapper` EXE-обновление сносит службу `GatesVpn` и состояние Kill Switch, `ConnectivityMonitor` перезапускает живой туннель при недоступности прямого `gstatic`/`youtube`, `XrayProcessSidecar.rotateLog` ломает запуск при заблокированном `xray.log`.
3. **Широкий десктопный UI Windows (дефолт `1080x760`) и гибридный Android UI имеют системные дыры:** на Windows широкий режим `WindowsAppRoutingScreen` выбросил списки правил, ручной ввод, DnD, контекстное меню и вообще не рендерит «Кто сейчас в сети»; глобальный `busy` намертво замораживает навигацию на минуты; на Android нижняя навигация перекрывает кнопки `APPLY`/`CANCEL` и снэкбары, у части Activity нет кнопки «Назад», мёртвая кнопка меню, скрытые фрагменты не отключаются, а `YokhanFormKit` смешивает английские кнопки с русским UI.
4. **Серьёзный рассинхрон контрактов клиент <-> бэкенд:** Windows `/api/app/singbox` вообще не получает XHTTP (только `nl-tcp`); Android ходит в несуществующий `GET /api/app/profiles` (404); Android manifest verifier отклоняет backend v3 и убивает офлайн-кэш после истечения TTL; Windows не знает `GATES_DEVICE_PENDING` (409).

### Защищённые инварианты (Golden Locks / Do Not Break)
- Файла `docs/accepted-locks.json` в репозитории нет, но действуют строгие инварианты из `AGENTS.md` и `docs/PLATFORM_PARITY.md`:
  - `UpgradeCode {33D7B058-0DA8-4ADA-9108-D4511DA47B21}` и схема подписи Android APK (`b174e202...`).
  - Запрет менять живые серверные транспорты на Finland/Aeza в рамках клиентских правок без отдельного окна обслуживания.
  - Запрет обещать в публичных текстах обход ограничений, анонимность или юридическую безопасность; сохранять `docs/third-party-notices.md` и GPL-3.0 атрибуцию.
  - Единый синхронный релиз Windows + Android (`docs/parity-manifest.json`, `divergences = []`).

---

## 2. Pass 1 — Полный реестр подтверждённых дефектов (94 уникальных бага)

Все дефекты ниже дедуплицированы по итогам 4 треков и подтверждены точными `file:line`.

### Блок A. Критические дефекты (P0 — 18 шт.)

| # | Область | Дефект, точное место в коде и последствие для пользователя |
| :-: | :--- | :--- |
| **1** | Android / Sidecar | **Рассинхрон SHA-256 `libxray.so` ломает весь XHTTP на Android `1.9.16`** — `XraySidecarPlatform.kt:22-25` vs `app/build.gradle.kts:65-67`, `BoxInstance.kt:79-86` — В коде остались старые хеши (`ce8f18c44e...`/`894651c1de...`), не совпадающие с `26.11.9` в `jniLibs` -> любой XHTTP-коннект падает с `BinaryHashMismatch`. |
| **2** | Android / Sidecar | **`TestInstance` (URL-тест профиля) не запускает XHTTP sidecar** — `TestInstance.kt:43-45` vs `BoxInstance.kt:61-66` — Переопределённый `buildConfig()` не вызывает `startXhttpSidecarIfNeeded()`, отдавая сырой `transport.type="xhttp"` в sing-box -> URL-тест XHTTP-профилей гарантированно падает. |
| **3** | Android / Auth | **Отмена/сворачивание Chrome Custom Tabs навсегда блокирует вход и Wise Tree** — `YokhanKeycloakAuth.kt:188-254`, `ConfigurationFragment.kt:399,411,422,479` — `mutableBusy.value = true` ставится до запуска браузера и не сбрасывается в `onResume` / по таймауту / кнопкой отмены -> все кнопки входа и Древа мертвы до принудительного закрытия приложения. |
| **4** | Android / Service | **Краш `ForegroundServiceDidNotStartInTimeException` на Android 12+ без VPN-разрешения** — `VpnService.kt:115-127`, `SagerNet.kt:225-230` — Запуск через плитку/ярлык/Boot вызывает `startForegroundService()`, но при `prepare(this) != null` сервис уходит в `stopRunner()` без `startForeground()` -> краш процесса `:bg` на `targetSdk=35`. |
| **5** | Shared UI | **`YokhanRouteProgressBar` роняет приложение на `Float.NaN`** — `shared/ui/.../YokhanRouteKit.kt:556,565` — `Float.NaN.coerceIn(0f, 1f)` остаётся `NaN`, а `Modifier.fillMaxWidth(NaN)` бросает `IllegalArgumentException` -> краш Compose-дерева при `0f / 0f`. |
| **6** | Shared UI / UX | **Дашборд полностью игнорирует `ConnectionStatus.Error` и `state.errorMessage`** — `shared/ui/.../YokhanDashboardScreen.kt:733-738,1086-1094`, `DashboardState.kt:19,41` — Статус `Error` рендерится как «Нажмите для подключения» / «ОТКЛЮЧЕНО», а `state.errorMessage` нигде не читается -> пользователь не видит ошибку подключения на обеих платформах. |
| **7** | Shared UI / UX | **`ConnectionTestButton` игнорирует `canRunTest` и кликается в отключённом состоянии** — `YokhanDashboardScreen.kt:775,782,818,822`, `Main.kt:2266` — Кнопка выглядит приглушённой (`alpha 0.62f`), но `.clickable(enabled = !testRunning)` срабатывает при выключенном VPN и выдаёт ложную ошибку сохранения (высота `38.dp < 44.dp`, нет `Role.Button`). |
| **8** | Shared UI / UX | **`GatesAccessScreen` стирает фразу Wise Tree до получения ответа сервера** — `GatesAccessScreen.kt:226-232` — `bootstrapInput = ""` выполняется до `onBootstrapClaim(value)` -> любая опечатка или сетевой сбой заставляет вводить фразу заново. |
| **9** | Windows / CLI | **`GATES.exe --cli` всегда выходит с кодом `0`, маскируя любые сбои** — `Main.kt:143-148`, `WindowsRuntimeController.kt:5019-5033` — Вычисляется `val exitCode = runCli(...)`, но далее вызывается `Runtime.getRuntime().halt(0)` -> elevated CLI, скрипты и проверки не видят ошибок. |
| **10** | Windows / State | **Отключение в Proxy-режиме всегда «падает», если не установлена служба `GatesVpn`** — `WindowsRuntimeController.kt:2673-2685`, `WindowsRuntimeService.kt:58-60,82-85,109`, `Main.kt:1069-1074` — `stop()` безусловно зовёт `stopThroughRuntimeService()`, получает `exitCode=1`, не сбрасывает таймер/телеметрию и пишет «Не удалось отключиться.». |
| **11** | Windows / KillSwitch | **Kill Switch ломается при любом правиле по имени процесса + немапленный код конфликта** — `WindowsKillSwitch.kt:52-62`, `WindowsProductScreens.kt:958-986`, `WindowsUiMessages.kt:5-18` — UI просит «Имя .exe или полный путь», но `windowsProtectionConfig` падает с `GATES_PROTECTION_CONFLICT`, который не замаплен в UI и пугает текстом о блокировке трафика. |
| **12** | Windows / KillSwitch | **Кнопка «ОТКЛЮЧИТЬ VPN» / «СТОП» при Kill Switch фактически вызывает `connect` + неатомарное включение** — `Main.kt:1132,1749,2063-2099`, `WindowsKillSwitch.kt:35-40` — При `killSwitchEnabled=true` и `protectionState == ERROR` или `ARMED && !connected` подпись кнопки «СТОП», а обработчик запускает `connect`. Мастер включения Kill Switch из 3 шагов не откатывает шаги 1–2 при падении шага 3. |
| **13** | Windows / Auth | **Гонка `authJob`, проглоченный `InterruptedException` и параллельный `login()`** — `Main.kt:1348-1350,1386-1388,1416-1418,2218-2220`, `WindowsRuntimeController.kt:1649-1659` — Повторный клик при `busy=true` перетирает `authJob` пустой корутиной, ломая отмену; `catch (_: Exception)` глотает `InterruptedException`; отмена не ждёт завершения потока -> два параллельных логина портят `authStateStore`. |
| **14** | Windows / Auth | **QR-вход фактически мёртв; loopback OAuth висит 10 мин и советует открыть `127.0.0.1` с телефона** — `WindowsRuntimeController.kt:1393-1404,1497-1500`, `Main.kt:2215` — При наличии `authorization_endpoint` Device Code (QR) никогда не выбирается; при копировании loopback-ссылки UI пишет «Откройте её на телефоне или в браузере.». |
| **15** | Windows / Auth | **Выход из аккаунта (`logout`) оставляет профиль активным и рабочим** — `WindowsRuntimeController.kt:921-934,4697-4703`, `Main.kt:1507-1521` — `logout()` чистит только `authStateStore`, не останавливает туннель и не удаляет `account.singbox.json`; `sessionState.ready` остаётся `true`, и по `Esc`/«Назад» юзер продолжает работать под вышедшим аккаунтом. |
| **16** | Windows / Service | **`XrayProcessSidecar.rotateLog` роняет запуск XHTTP при заблокированном `xray.log` > 5 MiB** — `XrayProcessSidecar.kt:150-159,269-271` — `Files.delete(file)` на Windows бросает `AccessDeniedException` при открытом хэндле -> возвращается `CONFIG_WRITE_FAILED`, XHTTP не запускается до ручного удаления/перезагрузки. |
| **17** | Windows / Service | **`ConnectivityMonitor` штормит перезапусками живого или офлайн-туннеля из-за прямого `gstatic`/`youtube`** — `ConnectivityMonitor.kt:115-141,248-253`, `GatesServiceMain.kt:94-104` — Каждые 30с проверяет прямой (системный) доступ к `gstatic`/`youtube`; в РФ (или при bootstrap `final="block"` / кратковременном офлайне) `systemResult` всегда `FAILURE` -> бесконечные рестарты туннеля. |
| **18** | Installer & Contracts | **Составной P0: (a) EXE-апгрейд сносит службу `GatesVpn`**, **(b) Windows `/api/app/singbox` не даёт XHTTP**, **(c) Android ходит в 404 `/api/app/profiles`**, **(d) Windows `connect()` теряет `accessFailure`/`accessPending`**, **(e) `NativeFileDropTarget` бросает `InvalidDnDOperationException` и вешает drop-overlay** — См. точные ссылки: `GatesBootstrapper.cs:119-121,291-310` + `main.wxs:123-133,182-186` (запуск `/x` без `UPGRADINGPRODUCTCODE` вызывает `CleanupGatesOnUninstall` и удаляет службу/защиту, а `<ServiceInstall>` отсутствует); `WindowsRuntimeController.kt:1834-1842` vs `subscription.py:1153-1163` + `app_routes.py:55-56` (выдаётся только `nl-tcp`); `YokhanKeycloakAuth.kt:396-411,581-606` vs `subscription.py:2191-2209` (нет маршрута `/api/app/profiles`); `WindowsRuntimeController.kt:2452,2473,2481`; `NativeFileDropTarget.kt:120-132` + `Main.kt:1545-1627` (`.singbox`/`.gates`/`.txt` уходят в `import-sub` вместо импорта файла, а `inAppDragPointInRoot` залипает при уходе карточки из композиции). |

*(Примечание: составной #18 фактически представляет 5 самостоятельных P0 — итого **22 критических P0-дефекта**.)*

---

### Блок B. Высокий приоритет (P1 — 38 шт.)

#### Shared UI & Domain (P1: #19–#31)
19. **Дрейф токенов сцены ракеты относительно SOT** — `YokhanDashboardScreen.kt:152,156,1286,1296` vs `docs/rocket-scene-tokens.md:12,24,26,43` — В Compose `RocketY=-40` и `+72` bleed вместо `rocketY=-28` и `sceneHeight=284`.
20. **Ракета летит вниз при быстром переподключении + рассинхрон темы `Disconnecting`** — `YokhanDashboardScreen.kt:237-244,1306,1318-1329`, `DashboardState.kt:38`, `YokhanMainShell.kt:85` — При реконнекте в первые `1260ms` пропускается `yOffset.snapTo(1.15f)`; на Android фон светлеет (`420ms`) и звёзды исчезают (`480ms`), пока ракета ещё летит `1440ms`.
21. **Рекомпозиция `WaveLine` на 60–120fps при подключённом VPN** — `YokhanDashboardScreen.kt:705-722,1215-1227` — `animateFloat().value` читается в composable-скоупе вместо `DrawScope`; `rememberDashboardPulse` пересоздаёт `InfiniteTransition` при смене `active`.
22. **Windows обходит `DashboardStateMapper`; висячая точка `"VLESS · "` и `"1024 KB/s"`** — `DashboardState.kt:22-72` vs `Main.kt:2529-2565`, `DashboardStateAdapter.kt:58` — Дублирование логики дашборда; пустой `groupName=""` даёт `"VLESS · "`; округление `toRateLabel` выводит `"1024 KB/s"`; русские строки зашиты в domain.
23. **`IncidentRecorder` теряет `PROBE_SUCCESS` в ту же миллисекунду и блокирует recovery при `UNKNOWN`-пути** — `IncidentRecorder.kt:190-192,239,259` — Требует изменение `wall` timestamp (ломается при 15.6ms гранулярности часов Windows/NTP); любой `DiagnosticPath.UNKNOWN` навсегда запрещает `RECOVERED`.
24. **Риск краша `IncidentRecorder` при `pendingArchives.size > 4` + синхронное сканирование всех архивов** — `DiagnosticModels.kt:97`, `IncidentRecorder.kt:15,108-116,145-149,329` — При сбое записи диска инвариант `<= 4` роняет `init`; `validNewId()` читает все файлы архивов на каждый инцидент.
25. **`FailoverStateMachine` не используется в проде и имеет сломанный `Rollback`** — `FailoverStateMachine.kt:72-79,99,144,172-217` — Ноль вызовов в проде; при `VerifyFailed` `currentRouteId` остаётся на упавшем кандидате, поэтому наблюдения для `previousKnownGoodRouteId` отклоняются; нет проверок `snapshot.state`; `TunnelDisconnected` стирает историю.
26. **`ConnectionQuality` целочисленным делением обнуляет медленный трафик (<1 kbps) в `Unknown (50)` вместо `Degraded (45)`** — `ConnectionQuality.kt:51-71` — `(bytes * 8) / durationMs == 0` при `<1 kbps` обходит порог `1 until 256`.
27. **`GatesBottomNavigation` обрезает 5 русских вкладок на узких экранах / `fontScale > 1.3` и не визуализирует `enabled=false`** — `GatesBottomNavigation.kt:38,50,62-64,71,105,135-145` — Фиксированная высота `60.dp`, «Маршруты»/«Настройки» уходят в многоточие, отключённые табы выглядят активными.
28. **Двойной сабмит / спам кнопок на `GatesAccessScreen`** — `GatesAccessScreen.kt:165-179,288-381` — `openBrowser`/`cancelBrowser`/`copyAuthLink` всегда `enabled=true`; ручной режим и аккаунт игнорируют `bootstrapBusy`.
29. **`GatesAccessScreen` и `GatesIncidentHistoryScreen` игнорируют переданную `palette`; нет защиты от двойного экспорта** — `GatesAccessScreen.kt:98-99,142`, `GatesIncidentHistoryScreen.kt:62,73,78,103-111` — Из палитры читается только флаг `spaceActive`; повторный клик по «Экспорт отчёта» открывает дублирующие диалоги.
30. **`YokhanFormKit` хардкодит английские кнопки (`LOADING...`, `SAVING...`, `SAVE`, `APPLY`, `CANCEL`, `RESET`, `OPEN`) в русском приложении** — `YokhanFormKit.kt:275,577,788-795`, `YokhanFormModels.kt:131`.
31. **`YokhanFormKit` использует неконтрастные off-palette цвета валидации, без цифровой клавиатуры и показа пароля + фиктивное «шарение» между платформами** — `YokhanFormKit.kt:309-327,763-765` (`YokhanRed` `#B54436` ~3.5:1 вместо `colors.danger`), и фактически `GatesAccessScreen`/`YokhanQrCode` живут только на Windows, а `YokhanFormKit` только на Android.

#### Windows App UI & Controller (P1: #32–#42)
32. **Широкий режим `WindowsAppRoutingScreen` (`>=820dp`, дефолт окна `1080x760`) выбросил списки правил, ручной ввод, DnD, ПКМ-меню и «Кто сейчас в сети»** — `WindowsProductScreens.kt:766,1062-1345`, `Main.kt:1887-1898` — `activeNetworkContent` передаётся, но **нигде не вызывается**; клик по `DIRECT`-плитке с правилом по имени зовёт `onRemoveDirect(path)` и не снимает `directProcessNames` -> плитка зависает в `DIRECT`.
33. **`WindowsAppRoutingScreen` перехватывает вкладку после фонового сканирования и путает текст пустого поиска** — `WindowsProductScreens.kt:771-773,1259-1270`, `Main.kt:1837-1846` — `remember(installedApps.isNotEmpty())` выкидывает юзера со вкладки `running` на `installed`; пустой результат поиска пишет «Нажмите ↻ для сканирования «Пуск»» вместо «Совпадений не найдено».
34. **Действия в трее молча теряются при `busy`; клик «Открыть» не фокусирует окно; статичная подпись пункта сворачивания** — `Main.kt:199-209,1126-1148`, `NativeTray.kt:162`.
35. **Глобальный `busy` намертво блокирует всю навигацию, `Esc`, хоткеи и Логи на 25с–5мин** — `WindowsShellChrome.kt:595`, `Main.kt:1261,1648,2381` — Пока идёт UAC-коннект, `probe-routes`, `support-bundle` или загрузка апдейта, юзер заперт на текущем экране и даже не может открыть Логи.
36. **12+ команд не имеют сообщений об ошибке и выдают «Не удалось сохранить изменения.» + утечка сырых путей диска в UI** — `WindowsUiMessages.kt:39-56`, `Main.kt:1250`, `WindowsRuntimeController.kt:3366`.
37. **`lastMessage` рендерится дважды одновременно, не закрывается, протекает между экранами и перекрывает контент на десктопе** — `Main.kt:1736,2008,2175,2363-2374,2443-2469`, `WindowsProductScreens.kt:600`, `WindowsRoutesAndToolsScreens.kt:254,345` (`desktopBottomInset = 0`).
38. **Сломан таймер сессии и определение активного маршрута `AUTO` в TUN-режиме** — `WindowsRuntimeController.kt:2812-2822,4047,4323-4334`, `WindowsRouteHealth.kt:94-97` — `startedAt` берётся от `generatedConfigFile.lastModified()` (сбрасывается в `00:00:00` при любом сохранении настроек); `reportTelemetryRoute` читает только `process-state.json` (proxy-only) и regex не знает `xhttp`.
39. **`AUTO` вырезает `xhttp`; офлайн-правка настроек падает и оставляет битый `config.json`** — `WindowsRuntimeController.kt:2300-2335,3345-3367,4135` — `AUTO` удаляет `xhttp` из конфига; при `activeRoute=="xhttp"` редактирование правил в офлайне падает на DNS-резолве и откатывает правки юзера; `generatedConfigFile` пишется до проверки `xrayPinProvider()`.
40. **Ложное «Обновление загружено и запущено.» при отсутствии `windowsUpdateSignerSha1` + бейдж «ОБНОВА» ведёт в Аккаунт вместо Обновлений** — `WindowsRuntimeController.kt:3849-3915`, `WindowsUpdateDistribution.kt:20-31,66-73`, `WindowsUiMessages.kt:68`, `WindowsShellChrome.kt:649-651`, `windows-app/build.gradle.kts:43,310`.
41. **Гонка записи `autoUploadRecoveryReports` + падение приложения при битом `app-config.json`** — `Main.kt:2108-2121`, `WindowsRuntimeController.kt:834-847` — `readConfig()` без `runCatching` на `gson.fromJson` крашит старт и 3с поллинг.
42. **UAC-шторм при `--autostart`, окно гонки после `prepare-runtime`, скрытые 8 `curl.exe` на каждый коннект и мёртвый `Ctrl+V` на экране входа** — `Main.kt:784-935,956-969,1654,1683-1692`, `WindowsProductScreens.kt:572`.

#### Android App UI & Runtime (P1: #43–#53)
43. **Мёртвая кнопка меню (`openNavigationMenu()` зовёт `closeNavigationMenu()`) и пропавшая кнопка «Назад» на отдельных Activity** — `MainActivity.kt:678-687`, `YokhanMainShell.kt:125-127`, `YokhanRouteKit.kt:952-961`, `ScannerActivity.kt:113`, `AssetsActivity.kt:117`, `StunActivity.kt:68`, `ConfigurationFragment.kt:267-273` — На Scanner/Assets/STUN/ProfileSelect в топбаре нет ни стрелки назад, ни меню.
44. **`signOut` и `startYokhanForceLogin` не сбрасывают SSO-сессию Keycloak; `INVALID_GRANT` оставляет мёртвый `AuthState` на диске** — `YokhanKeycloakAuth.kt:115,119-131,153-155,222-229` — Невозможно переключить аккаунт без очистки cookies браузера; при перезапуске восстанавливается протухшая сессия.
45. **Cold-start потеря `deliveredResult` при возврате из браузера после пересоздания процесса** — `YokhanKeycloakAuth.kt:69,262-263,281-286` — Статическое поле `deliveredResult` обнуляется системой, и `handleAuthorizationIntent` молча возвращает `true` без ошибки.
46. **Сломана кнопка «Сбросить подключения» в уведомлении + нарушение правил `RECEIVER_NOT_EXPORTED` на Android 14+** — `ServiceNotification.kt:140-143,170-176` vs `BaseService.kt:429-436` — Неявный `PendingIntent` без `.setPackage(...)` и `registerReceiver` без `ContextCompat` на `targetSdk=35`.
47. **Watchdog `XraySidecarSupervisor.tick()` нигде не вызывается + жёсткие порты `28080/28081`** — `XraySidecarSupervisor.kt:192-256`, `BoxInstance.kt:48-51` — При падении `libxray.so` туннель умирает молча при статусе `Connected`; при занятом порте запуск падает без фоллбэка.
48. **`XhttpEntryRelay` держит глобальный `synchronized(dialLock)` до ~28 секунд на DNS/TLS/ServerHello** — `XhttpEntryRelay.kt:179-241` — Один подвисший коннект парализует все параллельные потоки Xray.
49. **`AppManagerActivity` и `AppListActivity` стирают сохранённые правила приложений на холодном старте до загрузки `PackageCache`** — `AppManagerActivity.kt:103-107,263-299,409-422`, `AppListActivity.kt:62-66,120` — Один тап по приложению перетирает весь `DataStore.individual`.
50. **`AppManagerActivity` показывает RU-обход включённым при активном `WholeTrafficMode` и вызывает `reloadService()` на Main thread** — `AppManagerActivity.kt:93,205-219,245` vs `SettingsFragment.kt:615`.
51. **`YokhanAppUpdater`: краш `BadTokenException`, сжигание 24ч кулдауна в офлайне, сломанный `contains` вместо semver, нет прогресса/мьютекса загрузки, игнор HTTP-ошибок и полей `protocol=2`** — `YokhanAppUpdater.kt:108-156,174-211,276-318,385-387` (`"1.9.16".contains("1.9.1") == true`, 503 JSON читается как «Обновлений нет»).
52. **Нижняя навигация `ShellBottomNavigation` перекрывает `APPLY`/`CANCEL` в `SettingsAdvancedFragment`, `UsbBridgeSettingsFragment` и все `snackbar()`** — `YokhanMainShell.kt:146-183,225-231`, `MainActivity.kt:544-555`, `SettingsAdvancedFragment.kt:52`, `UsbBridgeSettingsFragment.kt:37`.
53. **Краш `ConfigurationFragment` (`Fragment not attached`) при переключении вкладки во время теста/импорта + структурный разрыв паритета Android vs Windows** — `ConfigurationFragment.kt:153-195,1299-1340,1440-1533` + отсутствие на Android экрана `GatesAccessScreen`, «Запросить доступ», `accountLabel`, `auto`-маршрута и противоречие дефолта `wholeTrafficMode=false` vs `WholeTrafficPolicy.kt:7-8`.

#### Windows Service, Installer, Contracts & Tests (P1: #54–#60)
54. **`LoopbackControlServer` с `backlog=1`, одним глобальным локом и худшим временем `start` 31с > клиентского таймаута 30с** — `LoopbackControlServer.kt:18-20,30,135-140`, `WindowsRuntimeService.kt:30`, `SingBoxProcessLauncher.kt:308`, `SerializedTunnelSupervisor.kt:687-688`, `XrayProcessSidecar.kt:296` -> поллинг `status` вешается за `start`, клиент отваливается по `SocketTimeoutException` и расходится со службой.
55. **Нет Win32 Job Object и очистки зависших `sing-box.exe` (плюс мягкий `destroy()` в `XrayProcessSidecar`)** — `SingBoxProcessLauncher.kt:79-87`, `XrayProcessSidecar.kt:232-241` -> при падении службы зомби-процессы держат Wintun, порты и `xray.log`.
56. **Пассивный `diagnosticsSnapshot()` каждые 2с берёт главный лок `supervisor.lock` и мутирует состояние WFP** — `SerializedTunnelSupervisor.kt:456-467,570-579`.
57. **Неатомарный `replaceDynamicRules` (окно дропа/утечки) + `WfpSelectedAppProtection.status()` верит 1 старому правилу + `restorePersisted` глотает ошибки WFP** — `WindowsFilteringPlatformBackend.kt:134-148`, `SelectedExecutableProtection.kt:126-135`, `SerializedTunnelSupervisor.kt:359-361`.
58. **Ошибки жизненного цикла Windows-инсталлятора и выхода из GUI:** (a) `GatesBootstrapper.cs:17-28,136-159,584` хардкодит `1.9.1`, маскирует код `1638` и жёсткие пути `Program Files`; (b) `WindowsRuntimeServiceManager.kt:276-283` убивает службу без сброса `sc failure` (SCM перезапускает её через 10с посреди апдейта); (c) выход из трея/окна (`Main.kt:216,234`) не гасит standalone-туннель и оставляет сломанный Windows System Proxy (`ProxyEnable=1` на мёртвый порт).
59. **Дрейф контрактов манифеста и релизов:** (a) Android `YokhanRouteManifestVerifier.kt:20-27` отклоняет backend v3 (`MANIFEST_V3_POLICY_VERSION=3`), ломает офлайн-кэш после `expires_at` и `routeIdFromProfileName` (`YokhanRouteManifestManager.kt:104-108`) не знает `nl-tcp`/`xhttp`; (b) Backend `app_release.py:264-280` отдаёт `.msi` вместо `.exe`-бутстраппера (меньший размер выигрывает тайбрейк).
60. **Иллюзия тестового покрытия (636 unit-тестов при нуле реальных интеграционных тестов)** — `windows-app/src/test`, `windows-service/src/test`, `app/src/test`, `shared/*/commonTest` — Ноль тестов на живой цикл `WindowsRuntimeServiceClient <-> LoopbackControlServer`, `NativeWfpApi`, `WindowsTunIdentityResolver`, `YokhanRouteManifestVerifier`, `YokhanKeycloakAuth.importAuthenticatedConfig`, `YokhanAppUpdater.checkUpdate` (HTTP ошибки), `GatesBootstrapper.cs` и паритет `XraySidecarPlatform` vs `jniLibs`.

---

### Блок C. Средний приоритет (P2 — 25 шт.)

61. **Нет `imePadding()` в `YokhanRouteFrame` / `YokhanFormScreen` и нет `ReadableMaxWidth` в `YokhanFormScreen`** — `YokhanRouteKit.kt:115-133,241-259`, `YokhanFormKit.kt:63-73`.
62. **`YokhanRouteSurface` без `onBack`/`subtitle`/скролла; узкая зона колёсика мыши (`672dp`) в `YokhanRouteFrame`** — `YokhanRouteKit.kt:198-203,323-388`.
63. **В desktop companion скрыта `CurrentConfigCard`; переполнение `SpeedPanel` на `360–391dp`; `DashboardTelemetryStrip` пишет «ОТКЛЮЧЕНО» при `Connecting`/`Disconnecting`** — `YokhanDashboardScreen.kt:318-348,529,576-606,1086-1094,1125-1143`.
64. **Нарушения доступности, семантики и размеров тапов** — `YokhanDashboardScreen.kt:663-700,886-897,1032-1051` (нет `contentDescription` у орба/иконок, `+ ДОБАВИТЬ` ~14dp), `YokhanRouteKit.kt:770-823,1013` (нет `enabled`/галочки в чекбоксе, `<44dp` touch targets).
65. **Неиспользуемые шрифты `jetbrains_mono_medium`/`semibold` + падение WCAG AA контраста в `YokhanLightPalette`** — `YokhanDesignSystem.kt:42-53,68,76,85` (`#FFFFFF` на `#F26316` = 3.14:1; `#7D8284` на `#F5F6F6` = 3.6:1).
66. **`GatesAccessScreen` пропускает `localhost`/`[::1]` в QR; нет `imeAction`/`focus` рамки; `YokhanQrCode` без fallback и защиты `size <= 20dp`** — `GatesAccessScreen.kt:155,264-274,305-339`, `YokhanQrCode.kt:57-80`.
67. **Хардкод `YokhanGreen` в `YokhanStatusPill`, вечно активная точка в `YokhanRouteTopBar`, фиксированный разделитель `42dp` в `YokhanStatPair`** — `YokhanRouteKit.kt:605,917,925,997`.
68. **Пробелы валидации и экшенов в `YokhanFormKit`** — `YokhanFormModels.kt:185-227`, `YokhanFormKit.kt:410-465,559-620,800` (нетронутые `required=true` поля проходят проверку, нет баннера ошибки сохранения, пустой `SelectRow` невидим).
69. **Сброс несохранённых правок сетевых настроек Windows при любом фоновом обновлении конфига + отсутствие inline-валидации портов/MTU** — `WindowsProductScreens.kt:140-149,365-391`.
70. **`requestAppAccess` без `cloak`/proxy фоллбэка и мёртвый код `REQUEST_OPEN` (409 уходит в `CONFLICT`)** — `WindowsRuntimeController.kt:1957-1968,1984`, `WindowsAccessRecovery.kt:35-36`.
71. **`freshAccessToken` держит файловый/поточный лок на время 25-секундного HTTP-запроса** — `WindowsRuntimeController.kt:4662-4691` (блокирует `sessionState()` и `authSummary()`).
72. **Мёртвые скроллбары `GatesVerticalScrollbar` + тяжёлый не-lazy `SelectionContainer` на 100KB в `WindowsLogsScreen`** — `WindowsShellChrome.kt:65-100`, `WindowsRoutesAndToolsScreens.kt:460-467`.
73. **Риск дедлока пайпа в `runProcess`, запуск `powershell.exe` + компиляция C# ради смены прокси, синхронный `File.exists()` на EDT и игнор `filenameFilter`** — `WindowsRuntimeController.kt:5050-5061,5247-5259`, `Main.kt:2477`, `WindowsProductScreens.kt:1970`.
74. **Обрезка каталога приложений Windows (`.take(80)` с мусором `System32`, лимит `280` до `HKCU`, слепота к IPv6 сокетам)** — `WindowsRuntimeController.kt:1070-1086`, `WindowsActiveConnections.kt:10,114,132`, `WindowsInstalledAppsScanner.kt:45-46,132`.
75. **`selectWindowsDnsProxyOutbound` забыл `xhttp`; доменный RU-обход остаётся активным даже при включённом Kill Switch** — `WindowsRuntimeController.kt:724-731`, `WindowsRuBypass.kt:166-170`.
76. **`supportBundle` вешает UI на минуты и не показывает путь к сохранённому ZIP; истёкший Wise Tree оставляет юзера на Дашборде с общей ошибкой** — `WindowsRuntimeController.kt:2006-2172,2456-2464,3800-3845`, `Main.kt:527-544`, `WindowsUiMessages.kt:45,75`.
77. **Android: меню `⋮` профиля на дашборде привязано к `decorView` и вылезает в левом верхнем углу экрана** — `DashboardController.kt:292-294`.
78. **Android: «осиротевшие» недостижимые маршруты и фрагменты (`ConfigurationHub`, `GroupHub`, `RouteHub`, `Webview/Traffic`, `Faq`, `Promotion`)** — `MainActivity.kt:195-198,485,491-500`, `YokhanMainShell.kt:302-310`.
79. **Android: не-Home фрагменты остаются в состоянии `RESUMED` невидимыми при переходе на Главную** — `MainActivity.kt:467-476`, `YokhanMainShell.kt:158-178`.
80. **Android: `BaseService.Binder.urlTest()` гоняет `runBlocking` на пуле Binder + 6 авто-проб на каждый `onResume`/пересоздание дашборда** — `BaseService.kt:197-205`, `DashboardController.kt:214-228`.
81. **Android: `AssetsActivity` и `RouteHubFragment` смотрят в разные директории (`externalFilesDir` vs `filesDir`)** — `AssetsActivity.kt:73,228` vs `RouteHubFragment.kt:160-166`.
82. **Android: `UsbBridgeSettingsFragment.onResume` стирает несохранённые правки; `SettingsAdvancedFragment` не предупреждает о потере правок и показывает устаревший статус USB Bridge** — `UsbBridgeSettingsFragment.kt:47-50`, `SettingsAdvancedFragment.kt:64-69,91-112,419`.
83. **Android: двойной Save/Cancel (legacy ActionBar + `YokhanFormScreen`) и обход `saveForm()` через тулбар в `ComposeProfileSettingsActivity` + остановка VPN вместо reload + утечка `AlertDialog` при Move** — `ProfileSettingsActivity.kt:149-155,217,227-244,378-387,432-445`, `ComposeProfileSettingsActivity.kt:27-54`, `GroupSettingsActivity.kt:134-140`, `RouteSettingsActivity.kt:146-152`, `ChainSettingsActivity.kt:71-95`.
84. **Android: `StunActivity` закрывается при закрытии диалога ошибки; `ScannerActivity` вызывает `finish()` до завершения асинхронного импорта; `GroupFragment` ломается при пересоздании на SAF-экспорте и использует `subscription!!`; `TileService` бросает `error` на `State.Idle`** — `StunActivity.kt:196-205`, `ScannerActivity.kt:78-83,169-196,268-272`, `GroupFragment.kt:80-86,435-436,615-618`, `TileService.kt:58-63,89-97`.
85. **Двойной `requestStop()` и пропуск проверки WFP при `AlreadyRunning` + пропуски API-контрактов (`GATES_DEVICE_PENDING` 409 на Windows, `fetchAuthenticatedManifestPayload` без `?device=` и с тихим фоллбэком на `/api/app/links` на Android, одиночный `app.yokhan.xyz` без `cloak`-зеркала в `WindowsRecoveryDelivery` и `AndroidRecoveryDelivery`, старый `cloak.yokhanfitness.ru` в `WindowsRoomNetContract.kt:11`)** — `SerializedTunnelSupervisor.kt:140-149,170-175`, `WindowsAccessRecovery.kt:58-90`, `YokhanKeycloakAuth.kt:412-416,681-705`, `WindowsRecoveryDelivery.kt:203-220`, `AndroidRecoveryDelivery.kt:504`, `WindowsRoomNetContract.kt:11`.

---

### Блок D. Низкий приоритет / Полировка / Техдолг (P3 — 9 шт.)

86. **Утечка брендинга Shadowsocks / NekoBox / SagerNet / BUFF IT** — `shortcuts.xml` (`ic_qu_shadowsocks_launcher`, жёсткий `targetPackage="com.yokhan.gates"` сломан в `debug`), `values-uk/strings.xml:3-4` (`"BUFF IT GATES"`), `ConfigurationFragment.kt:1256-1257` (`"SN Link"`), `LogcatFragment.kt:84,90` (`nekoLog`), `YokhanKeycloakAuth.kt:555` (`profile=nekobox`).
87. **Смешанный RU/EN интерфейс в Kotlin-экранах Android** — `SettingsAdvancedFragment.kt:211-237`, `RouteSettingsActivity.kt:284-339`, `RouteFragment.kt:91`, `SettingsFragment.kt:233,245`, `ToolsFragment.kt:219`, `AppManagerActivity.kt:56-60,233`, `YokhanSelectableAppsScreen.kt:168`, `MainActivity.kt:672`, `DashboardController.kt:73`.
88. **Захардкоженный путь разработчика в Windows prod-фоллбэке** — `WindowsRuntimeController.kt:5494-5496` (`Documents/YokhanIndependentVPN/.tmp/sing-box/...`).
89. **Несоответствия подписей маршрутов и дубль индекса `"04"` на Windows** — `WindowsRoutesAndToolsScreens.kt:340-348,582`, `Main.kt:2567-2593`, `WindowsProfileRoutes.kt:25`, неиспользуемый `onApps` в `WindowsProductScreens.kt:402`.
90. **Не сохраняются позиция и maximized-состояние окна Windows + QA-ресайз `360x640` ниже `minimumSize (400, 620)`** — `WindowsWindowChrome.kt:83-114`, `Main.kt:187-194`, `WindowsQaSession.kt:178`.
91. **Раздвоенные пакеты `com.yokhan.vpn.shared.*` vs `com.yokhan.gates.shared.*` и несовпадение путей каталогов в `shared/`** — `shared/domain/.../SmartRouteSelector.kt:1`, `shared/ui/.../com/yokhan/vpn/...`.
92. **`YokhanStarfield` не зажимает отрицательный `delta`** — `YokhanSpaceBackground.kt:42`, `StarfieldMotion.kt:3-4`.
93. **Декоративный `SignalBox` всегда горит 3 из 4 полос даже в офлайне** — `YokhanDashboardScreen.kt:1184-1209`.
94. **Android мелкие баги: запись диагностики на Main thread и регистрозависимый `.json` в `ToolsFragment.kt:503,547-552,686`; коллизия `userOrder` ломает `moveRule`/`moveGroup` в `RouteFragment.kt:395-408` и `GroupFragment.kt:572-590`.**

---

## 3. Pass 2 — Сквозные паттерны и 9 корневых системных причин

Углубление находок Pass 1 показало, что ~94 дефекта — это не случайный набор багов, а следствие **9 повторяющихся системных проблем**:

1. **Раздвоение Single Source of Truth (SSOT) + самопроверяющие тесты.**
   Один и тот же контракт дублируется в 2–3 местах без генерации из одного источника: хеши `libxray.so` (`app/build.gradle.kts` vs `XraySidecarPlatform.kt` vs `XrayExecutableLocatorTest.kt`), версия приложения (`nb4a.properties` vs `GatesBootstrapper.cs` `1.9.1` vs `GatesBootstrapper.manifest`), состояние дашборда (`DashboardStateMapper` vs `Main.kt`), список маршрутов (`app_routes.py` vs `WindowsProfileRoutes.kt` vs `YokhanRouteManifestManager.kt`). Результат — тихие регрессии вроде сломанного Android XHTTP в `1.9.16`.

2. **«Ложный паритет» и одноплатформенный `shared/ui`.**
   Формально `docs/parity-manifest.json` зелёный, но `GatesAccessScreen` и `YokhanQrCode` живут только на Windows, `YokhanFormKit` — только на Android, `FailoverStateMachine` вообще не подключён нигде, а `WiseTreeAccess` делит лишь хешер фразы, дублируя HTTP/таймеры на обеих платформах.

3. **UI, который врёт о реальном состоянии туннеля, ошибок и защиты.**
   Прослеживается через всю систему: `YokhanDashboardScreen` прячет `Error`/`errorMessage`; `WindowsUiMessages` сворачивает 12+ ошибок в «Не удалось сохранить изменения.»; Kill Switch показывает «СТОП», но запускает `connect`; `YokhanAppUpdater` при HTTP 503 говорит «Обновлений нет»; Windows без подписи говорит «Обновление загружено и запущено.»; `SignalBox` рисует 3/4 сигнала в офлайне; `AppManagerActivity` показывает RU-обход включённым при `WholeTrafficMode`.

4. **Массовое глушение ошибок (`129` вхождений `catch (_: ...)`).**
   По кодовой базе `windows-app`, `windows-service`, `shared` и `com.yokhan` найдено **129 блоков `catch (_: ...)`**, включая проглатывание `InterruptedException` в `loginWithDeviceCode`, `runCatching` вокруг восстановления WFP в `restorePersisted()`, тихие падения `fetchAuthenticatedManifestPayload` и `fetchAppProfiles`. Ошибки не доходят до пользователя и превращаются в «странно работающее приложение».

5. **Глобальные блокировки и рассинхрон конкурентности.**
   Один глобальный `busy` на Windows парализует всю навигацию и Логи; один `lock` + `backlog=1` в `LoopbackControlServer` вешает поллинг за `start()` (31с > 30с таймаута); `freshAccessToken` держит файловый лок 25с; `XhttpEntryRelay` держит `dialLock` 28с; `YokhanKeycloakAuth.mutableBusy` залипает навсегда при уходе из Custom Tabs; `AppManagerActivity` запускается до `PackageCache.reload()`.

6. **Недозавершённая миграция UI на обеих платформах.**
   - На **Windows** редизайн широкого окна (`>=820dp`) отрезал функциональность узкого режима (`DropAndRuleControls`, DnD, ПКМ, «Кто сейчас в сети»), а `lastMessage` остался в двух местах одновременно.
   - На **Android** гибрид Compose + `Fragment` + `PreferenceFragmentCompat` + `ActionBar` породил двойные кнопки `Save/Cancel`, пропавшую кнопку «Назад», перекрытие нижней панелью `ShellBottomNavigation`, живые скрытые фрагменты и краши `isAdded`/`BadTokenException`.

7. **Разорванные контракты Клиент <-> Бэкенд.**
   Бэкенд (`YokhanIndependentVPN/server/bot/`) эволюционировал отдельно от клиентов: Android ждёт `/api/app/profiles` (404) и шлёт `profile=nekobox`, не понимает manifest v3; Windows ходит в `/api/app/singbox` и вообще не получает XHTTP, не понимает `GATES_DEVICE_PENDING` (409); оба recovery-доставщика забыли зеркало `cloak.yokhan.xyz`; `app_release.py` отдаёт `.msi` вместо self-healing `.exe`.

8. **Хрупкий жизненный цикл ОС-процессов и установщика Windows.**
   `GatesBootstrapper.cs` при апгрейде удаляет старую MSI через `/x`, запуская `CleanupGatesOnUninstall` и стирая службу `GatesVpn` + Kill Switch; `SingBoxProcessLauncher` не использует Win32 Job Object; `ConnectivityMonitor` проверяет прямой `gstatic`/`youtube` в РФ; выход из трея/окна не снимает System Proxy.

9. **Тесты проверяют чистые редьюсеры и моки, а не реальные швы.**
   636 зелёных unit-тестов создавали ложное чувство надёжности, пока реальные швы (`XraySidecarPlatform` vs `jniLibs`, IPC TCP client<->server, WFP транзакции, `GatesBootstrapper` апгрейд, HTTP-ошибки `YokhanAppUpdater`, `YokhanKeycloakAuth` и живые Compose/Desktop раскладки) оставались без проверок.
