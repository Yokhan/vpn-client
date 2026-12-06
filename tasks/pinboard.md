# GATES Pinboard (Active Decisions & Bans)

## Current State (2026-12-06)
- **Production 2D Release:** `v1.10.0` (`release/gates-1.10.0`, `VERSION_CODE=554`) shipped and live.
- **Active Branch (`feat/gates-3d-shuttle`) — GAUSS 3D Pure CAD v6.5 (Raking Studio Chiaroscuro + Reference Thrusters):**
  - Preserved milestones: `assets/cad/gauss_v2/checkpoints/v5_1_milestone/` (21 files), `v5_2_polished/`, and `v6_3_class_a/`.
  - `assets/cad/gauss_v2/`: Pure texture-free Class-A CAD (`3.97 MB`, 0 MB texture VRAM, `W/L 0.9217` `0.00%` err, `sym_err 0.000mm`, 24 watertight parts, 12 PBR materials, `133,722 tris`, exact analytical OCCT NURBS normals), synced to `gates-gauss-shuttle.glb`.
  - `crates/gates-shuttle-3d/`: Low raking left-side Key light (`~19 deg`) + `1024x1024` 9-tap soft PCF Shadow Map + pure specular right/aft/nose rims (zero flat fill!) + smooth airbrushed reference-style premultiplied thruster plumes (zero noisy effects) (`8/8 cargo test`, `2.13 ms / 470 FPS` at `420x560` on RX 550 Vulkan).
  - Native release libs built & synced: `gates_shuttle_3d.dll` (live verified inside Windows GATES app: `assets/cad/gauss_v2/qa/live_windows_v6_5.png`) + `arm64-v8a/libgates_shuttle_3d.so` (Android NDK; phone unplugged during check).
- **Prevention Architecture Installed:**
  - `tools/Invoke-GatesReleaseGate.ps1` (embedded into `scripts/build-android-release.ps1`)
  - `tools/Test-ApiContractParity.ps1` (cross-repo client <-> `YokhanIndependentVPN` backend)
  - `tools/Test-GatesQuickGate.ps1` (targeted pre-commit/post-edit gate)
  - Gradle static guards (`checkGatesStaticGuards`, `checkSharedUiDesignGuards`, `checkAndroidGatesStaticGuards`)
  - Project skill `.agents/skills/gates-release-gate/SKILL.md` + `AGENTS.md` policy

## Locked Invariants & Explicit DO NOTs
- **3D Art Locks:** NO blue space tint, NO wet plastic clearcoat, NO orange thruster point light, NO single-atlas material collapse, NO Z-shift panel hacks; keep upright ascent (`yaw=0, roll=0`) & volumetric 5-layer `FireThrust` plumes inside hollow nozzles.
- **DO NOT** ship single-platform releases without explicit waiver (`docs/PLATFORM_PARITY.md`, `tools/Test-PlatformParity.ps1 -Strict`).
- **DO NOT** change Windows `UpgradeCode {33D7B058-0DA8-4ADA-9108-D4511DA47B21}` or Android release signing key (`b174e202...`).
- **DO NOT** read, print, commit, or expose `.env`, keystores, or `Documents/Secrets/YokhanGATESReleaseSecrets/*`.
- **DO NOT** modify live Finland/Aeza VPN server transports or Nastya's servers (`138.124.102.204`, `171.22.134.126`).
- **DO NOT** promise censorship bypass, anonymity, or legal safety in public copy; preserve GPL-3.0 / `docs/third-party-notices.md`.
- **DO NOT** run >1 heavy Gradle build concurrently on this machine.
