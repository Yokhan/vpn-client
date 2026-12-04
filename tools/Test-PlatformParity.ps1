[CmdletBinding()]
param(
    [switch]$Strict = $true
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path $PSScriptRoot -Parent
$manifestPath = Join-Path $repoRoot 'docs\parity-manifest.json'
if (-not (Test-Path -LiteralPath $manifestPath)) {
    throw "Missing parity manifest: $manifestPath"
}

$manifest = [System.IO.File]::ReadAllText($manifestPath, [System.Text.Encoding]::UTF8) | ConvertFrom-Json
$errors = [System.Collections.Generic.List[string]]::new()

# 1. Version parity across Android & Windows
$nb4aPath = Join-Path $repoRoot 'nb4a.properties'
$nb4aContent = [System.IO.File]::ReadAllText($nb4aPath, [System.Text.Encoding]::UTF8)
$androidVersionMatch = [regex]::Match($nb4aContent, '(?m)^VERSION_NAME=(.+?)\s*$')
$actualAndroidVersion = if ($androidVersionMatch.Success) { $androidVersionMatch.Groups[1].Value.Trim() } else { '' }

$winGradlePath = Join-Path $repoRoot 'windows-app\build.gradle.kts'
$winGradleContent = [System.IO.File]::ReadAllText($winGradlePath, [System.Text.Encoding]::UTF8)
$winGradleMatch = [regex]::Match($winGradleContent, 'val\s+windowsPackageVersion\s*=\s*"([^"]+)"')
$actualWinGradleVersion = if ($winGradleMatch.Success) { $winGradleMatch.Groups[1].Value.Trim() } else { '' }

$winCtrlPath = Join-Path $repoRoot 'windows-app\src\main\kotlin\com\yokhan\vpn\windows\WindowsRuntimeController.kt'
$winCtrlContent = [System.IO.File]::ReadAllText($winCtrlPath, [System.Text.Encoding]::UTF8)
$winCtrlMatch = [regex]::Match($winCtrlContent, 'private\s+const\s+val\s+WINDOWS_APP_VERSION\s*=\s*"([^"]+)"')
$actualWinCtrlVersion = if ($winCtrlMatch.Success) { $winCtrlMatch.Groups[1].Value.Trim() } else { '' }

if ($manifest.unifiedVersion -ne $manifest.androidVersion) {
    $errors.Add("parity-manifest unifiedVersion='$($manifest.unifiedVersion)' != androidVersion='$($manifest.androidVersion)'")
}
if ($manifest.unifiedVersion -ne $manifest.windowsVersion) {
    $errors.Add("parity-manifest unifiedVersion='$($manifest.unifiedVersion)' != windowsVersion='$($manifest.windowsVersion)'")
}
if ($actualAndroidVersion -ne $manifest.androidVersion) {
    $errors.Add("nb4a.properties VERSION_NAME='$actualAndroidVersion' != parity-manifest androidVersion='$($manifest.androidVersion)'")
}
if ($actualWinGradleVersion -ne $manifest.windowsVersion) {
    $errors.Add("windows-app/build.gradle.kts windowsPackageVersion='$actualWinGradleVersion' != parity-manifest windowsVersion='$($manifest.windowsVersion)'")
}
if ($actualWinCtrlVersion -ne $manifest.windowsVersion) {
    $errors.Add("WindowsRuntimeController WINDOWS_APP_VERSION='$actualWinCtrlVersion' != parity-manifest windowsVersion='$($manifest.windowsVersion)'")
}
if ($actualAndroidVersion -ne $actualWinGradleVersion) {
    $errors.Add("Platform version drift detected: Android='$actualAndroidVersion' vs Windows='$actualWinGradleVersion'")
}

# 2. Required capability parity anchors on both platforms
$capabilities = @($manifest.requiredCapabilities)
if ($capabilities.Count -eq 0) {
    $errors.Add('parity-manifest.json requiredCapabilities must not be empty.')
}

$seenCapabilityIds = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::Ordinal)
foreach ($cap in $capabilities) {
    $capId = if ($cap.id) { [string]$cap.id } else { '' }
    if ([string]::IsNullOrWhiteSpace($capId)) {
        $errors.Add('parity-manifest.json contains a capability with an empty id.')
        continue
    }
    if (-not $seenCapabilityIds.Add($capId)) {
        $errors.Add("Duplicate capability id in parity-manifest.json: '$capId'")
    }
    if ([string]::IsNullOrWhiteSpace($cap.windowsAnchor) -or [string]::IsNullOrWhiteSpace($cap.windowsPattern)) {
        $errors.Add("[$capId] Capability must specify both windowsAnchor and windowsPattern.")
    } else {
        $winFile = Join-Path $repoRoot ($cap.windowsAnchor -replace '/', '\')
        if (-not (Test-Path -LiteralPath $winFile)) {
            $errors.Add("[$capId] Missing Windows anchor file: $($cap.windowsAnchor)")
        } else {
            $winText = [System.IO.File]::ReadAllText($winFile, [System.Text.Encoding]::UTF8)
            if ($winText -notmatch $cap.windowsPattern) {
                $errors.Add("[$capId] Windows anchor '$($cap.windowsAnchor)' missing pattern '$($cap.windowsPattern)'")
            }
        }
    }

    if ([string]::IsNullOrWhiteSpace($cap.androidAnchor) -or [string]::IsNullOrWhiteSpace($cap.androidPattern)) {
        $errors.Add("[$capId] Capability must specify both androidAnchor and androidPattern.")
    } else {
        $andFile = Join-Path $repoRoot ($cap.androidAnchor -replace '/', '\')
        if (-not (Test-Path -LiteralPath $andFile)) {
            $errors.Add("[$capId] Missing Android anchor file: $($cap.androidAnchor)")
        } else {
            $andText = [System.IO.File]::ReadAllText($andFile, [System.Text.Encoding]::UTF8)
            if ($andText -notmatch $cap.androidPattern) {
                $errors.Add("[$capId] Android anchor '$($cap.androidAnchor)' missing pattern '$($cap.androidPattern)'")
            }
        }
    }
}

foreach ($mandatoryCap in @('shared_access_screen', 'honest_updater_contract')) {
    if (-not $seenCapabilityIds.Contains($mandatoryCap)) {
        $errors.Add("parity-manifest.json is missing mandatory capability '$mandatoryCap'.")
    }
}

# 3. Divergences gate
$pendingDivergences = @($manifest.divergences)
if ($pendingDivergences.Count -gt 0) {
    foreach ($div in $pendingDivergences) {
        Write-Warning "[PARITY_DRIFT_PENDING_RECONCILE] id=$($div.id) platform=$($div.platform) missingOn=$($div.missingOn) summary=$($div.summary)"
        if ($Strict -or -not $div.waivedByUser) {
            $errors.Add("Unreconciled divergence '$($div.id)' missing on '$($div.missingOn)' ($($div.summary))")
        }
    }
}

if ($errors.Count -gt 0) {
    foreach ($err in $errors) {
        Write-Error $err -ErrorAction Continue
    }
    throw "Platform parity contract FAILED ($($errors.Count) error(s))."
}

Write-Host "[OK] Platform parity verified: unifiedVersion=$($manifest.unifiedVersion), Android=$actualAndroidVersion, Windows=$actualWinGradleVersion, capabilities=$($manifest.requiredCapabilities.Count), divergences=0"
