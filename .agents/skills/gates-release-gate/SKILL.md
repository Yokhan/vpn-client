---
name: gates-release-gate
description: Mandatory pre-release verification gate for GATES VPN (Windows + Android parity, SSOT binary hashes, API contract parity, installer upgrade safety, static guards, and independent verifier sign-off).
---

# GATES Release Gate

Run this gate before building, tagging, or publishing any GATES Windows or Android release (GitHub Release or Finland mirror).

## 1. Fast Change-Scoped Gate (During Edits)

Run `tools/Test-GatesQuickGate.ps1` after editing Xray binaries/platform seams, installer files, auth/API/recovery/manifest files, or `shared/ui` / `parity-manifest.json`:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\Test-GatesQuickGate.ps1
```

Pass `-Paths <path1>,<path2>` to test specific paths explicitly.

## 2. Full Release Gate (Mandatory Pre-Release)

Run the unified release gate with Gradle checks enabled:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\Invoke-GatesReleaseGate.ps1 -RunGradle
```

This enforces sequentially (stopping on first failure):
1. `tools/Test-PlatformParity.ps1 -Strict` (synchronized Windows + Android versions, `shared_access_screen`, `honest_updater_contract`, zero unreconciled divergences).
2. `tools/Test-ApiContractParity.ps1` against `../YokhanIndependentVPN/server/bot/subscription.py` (every `/api/app/*` client route, no retired `profile=nekobox`/`yokhanfitness.ru`, Windows `/api/app/xhttp`, `cloak.yokhan.xyz` fallback, manifest v3, `GATES_DEVICE_PENDING`).
3. Pester `windows-app/tools/Test-GatesInstallerContract.Tests.ps1` (WinSW launcher, `GATES_KEEP_SERVICE=1` upgrade safety, `GatesBootstrapper` version/path contracts).
4. Static prevention invariants (`XraySidecarPlatform.kt` uses `BuildConfig.` with no hardcoded SHA-256 hex, no `BUFF IT` / `ic_qu_shadowsocks_launcher` / `SN Link` legacy branding, no off-palette `YokhanRed` / `YokhanGreen` in `YokhanFormKit.kt` / `YokhanRouteKit.kt`).
5. Full Gradle suite (`:shared-domain:allTests`, `:shared-ui:desktopTest`, `:shared-ui:testDebugUnitTest`, `:windows-service:check`, `:windows-app:check`, `:app:verifyPinnedAndroidXray`, `:app:testOssDebugUnitTest`) with `--no-daemon --max-workers=1`.

## 3. Release Artifact Verification

- Android release builds MUST be produced via `scripts/build-android-release.ps1` (which automatically enforces `tools/Invoke-GatesReleaseGate.ps1` before `:app:assembleOssRelease`) and verified with `apksigner verify --print-certs` against the pinned signing digest (`b174e202...`).
- Windows MSI/bootstrapper upgrades MUST preserve `UpgradeCode {33D7B058-0DA8-4ADA-9108-D4511DA47B21}` and pass `windows-app/tools/Test-GatesInstallerContract.Tests.ps1`.
- Never inspect, print, or commit `.env`, keystores, or `Documents/Secrets/YokhanGATESReleaseSecrets/*`.

## 4. Independent Verifier Sign-Off

Before pushing a release tag or updating GitHub Releases / Finland mirror:
- Dispatch an independent read-only `verifier` subagent on fresh context to verify parity, release gate output, artifact signatures, and runtime smoke evidence.
- Do not ship single-platform builds without an explicit user waiver logged in `docs/parity-manifest.json`.
