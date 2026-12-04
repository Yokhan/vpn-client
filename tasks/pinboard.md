# GATES Pinboard (Active Decisions & Bans)

## Current State (2026-12-04)
- **Systemic Remediation Complete (Waves 0–5):** All 6 waves from `docs/fix-plan.md` implemented and verified via `tools/Invoke-GatesReleaseGate.ps1 -RunGradle` (`[OK] GATES Release Gate PASSED`).
- **Release Target:** `v1.10.0` (`VERSION_CODE=554`, unified Windows + Android parity, `capabilities=9, divergences=0`).
- **Prevention Architecture Installed:**
  - `tools/Invoke-GatesReleaseGate.ps1` (embedded into `scripts/build-android-release.ps1`)
  - `tools/Test-ApiContractParity.ps1` (cross-repo client <-> `YokhanIndependentVPN` backend)
  - `tools/Test-GatesQuickGate.ps1` (targeted pre-commit/post-edit gate)
  - Gradle static guards (`checkGatesStaticGuards`, `checkSharedUiDesignGuards`, `checkAndroidGatesStaticGuards`)
  - Project skill `.agents/skills/gates-release-gate/SKILL.md` + `AGENTS.md` policy

## Locked Invariants & Explicit DO NOTs
- **DO NOT** ship single-platform releases without explicit waiver (`docs/PLATFORM_PARITY.md`, `tools/Test-PlatformParity.ps1 -Strict`).
- **DO NOT** change Windows `UpgradeCode {33D7B058-0DA8-4ADA-9108-D4511DA47B21}` or Android release signing key (`b174e202...`).
- **DO NOT** read, print, commit, or expose `.env`, keystores, or `Documents/Secrets/YokhanGATESReleaseSecrets/*`.
- **DO NOT** modify live Finland/Aeza VPN server transports or Nastya's servers (`138.124.102.204`, `171.22.134.126`).
- **DO NOT** promise censorship bypass, anonymity, or legal safety in public copy; preserve GPL-3.0 / `docs/third-party-notices.md`.
- **DO NOT** run >1 heavy Gradle build concurrently on this machine.
