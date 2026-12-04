# GATES Pinboard (Active Decisions & Bans)

## Current State (2026-12-04)
- **Released:** `v1.9.16` (branch `release/gates-1.9.16`, tag `v1.9.16`) on GitHub (`Yokhan/vpn-client`) and Finland mirror.
- **URGENT P0 FOUND IN AUDIT:** Android `1.9.16` XHTTP fails closed with `BinaryHashMismatch` because `XraySidecarPlatform.kt:22-25` still holds old `libxray.so` SHA-256 hashes (separate from `app/build.gradle.kts`).
- **Audit Deliverables Ready (awaiting user approval before code edits):**
  - `docs/audit-report.md` (94 verified defects: 22 P0, 38 P1, 25 P2, 9 P3; 9 root causes)
  - `docs/fix-plan.md` (Wave 0 hotfix `1.9.17` + Waves 1–5 to `1.10.4`)

## Active Wave Queue (Pending Go-Ahead)
- **Wave 0 (`1.9.17`):** Emergency hotfix — Android `XraySidecarPlatform` SSOT SHA-256 + `TestInstance` XHTTP + `VpnService` FGS crash; Windows `--cli` `halt(exitCode)` + Proxy `stop()` + `XrayProcessSidecar.rotateLog` + `ConnectivityMonitor` RU/offline loop + `GatesBootstrapper`/`main.wxs` upgrade service wipe.
- **Wave 1 (`1.10.0`):** Honest UI states (`Error`/`errorMessage`, `ConnectionTestButton`, Kill Switch inversion & atomic toggle, single `lastMessage` banner, Android `AppManager` `PackageCache` & `WholeTrafficMode`, `DashboardStateMapper` unification).
- **Wave 2 (`1.10.1`):** Auth dead-ends & Client<->Backend parity (Windows XHTTP via `/api/app/xhttp`, Android `/api/app/me` instead of 404 `/api/app/profiles`, `GatesAccessScreen` on Android, QR Device-Code login, `logout()` teardown, manifest v3 + offline cache, `cloak` recovery fallbacks).
- **Wave 3 (`1.10.2`):** Desktop & Mobile UI overhaul (wide `WindowsAppRoutingScreen` + "Кто сейчас в сети" + DnD, non-blocking `busy`, Android back buttons + `ShellBottomNavigation` insets + single Save/Cancel + RU `YokhanFormKit` + WCAG + legacy branding cleanup).
- **Wave 4 (`1.10.3`):** Service IPC/Job Object/WFP atomicity, tray clean exit & System Proxy restore, Android sidecar watchdog + `dialLock` fix, honest Auto-Updater.
- **Wave 5 (`1.10.4`):** Real integration/contract/SSOT anti-regression tests.

## Locked Invariants & Explicit DO NOTs
- **DO NOT** ship single-platform releases without explicit waiver (`docs/PLATFORM_PARITY.md`, `tools/Test-PlatformParity.ps1 -Strict`).
- **DO NOT** change Windows `UpgradeCode {33D7B058-0DA8-4ADA-9108-D4511DA47B21}` or Android release signing key (`b174e202...`).
- **DO NOT** read, print, commit, or expose `.env`, keystores, or `Documents/Secrets/YokhanGATESReleaseSecrets/*`.
- **DO NOT** modify live Finland/Aeza VPN server transports or Nastya's servers (`138.124.102.204`, `171.22.134.126`) during client waves.
- **DO NOT** promise censorship bypass, anonymity, or legal safety in public copy; preserve GPL-3.0 / `docs/third-party-notices.md`.
- **DO NOT** run >1 heavy Gradle build concurrently on this machine.
- **DO NOT** edit app code until user approves starting waves from `docs/fix-plan.md`.
