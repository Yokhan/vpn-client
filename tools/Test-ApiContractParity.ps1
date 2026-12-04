[CmdletBinding()]
param(
    [string]$RepoRoot = '',
    [string]$BackendRoot = ''
)

$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = Split-Path $PSScriptRoot -Parent
}
if ([string]::IsNullOrWhiteSpace($BackendRoot)) {
    $BackendRoot = Join-Path (Split-Path $RepoRoot -Parent) 'YokhanIndependentVPN'
}

$RepoRoot = [System.IO.Path]::GetFullPath($RepoRoot)
$BackendRoot = [System.IO.Path]::GetFullPath($BackendRoot)

$failures = [System.Collections.Generic.List[string]]::new()

function Add-Failure {
    param([string]$Message)
    $failures.Add("[FAIL] $Message")
}

function Get-RelativeRepoPath {
    param([string]$FullPath)
    if ($FullPath.StartsWith($RepoRoot, [System.StringComparison]::OrdinalIgnoreCase)) {
        return $FullPath.Substring($RepoRoot.Length).TrimStart('\', '/').Replace('\', '/')
    }
    return $FullPath.Replace('\', '/')
}

# 1. Parse all registered /api/app/* routes from backend server/bot/subscription.py
$subscriptionPath = Join-Path $BackendRoot 'server\bot\subscription.py'
$registeredRoutes = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::Ordinal)

if (-not (Test-Path -LiteralPath $subscriptionPath)) {
    Add-Failure "Missing backend router file: $subscriptionPath"
} else {
    $subscriptionContent = [System.IO.File]::ReadAllText($subscriptionPath, [System.Text.Encoding]::UTF8)
    $routeMatches = [regex]::Matches(
        $subscriptionContent,
        'app\.router\.add_[A-Za-z0-9_]+\(\s*["''](/api/app/[^"''\r\n]+)["'']'
    )
    foreach ($match in $routeMatches) {
        $route = $match.Groups[1].Value.TrimEnd('/')
        [void]$registeredRoutes.Add($route)
    }
    if ($registeredRoutes.Count -eq 0) {
        Add-Failure "No /api/app/* routes registered in $subscriptionPath"
    }
}

# 2-4. Scan windows-app/src/main/ and app/src/main/ for client API routes & retired literals
$clientRoots = @(
    (Join-Path $RepoRoot 'windows-app\src\main'),
    (Join-Path $RepoRoot 'app\src\main')
)
$allowedExtensions = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
foreach ($ext in @('.kt', '.java', '.xml', '.json', '.properties', '.kts', '.gradle', '.txt', '.cfg', '.conf')) {
    [void]$allowedExtensions.Add($ext)
}

$clientRouteRefCount = 0

foreach ($clientRoot in $clientRoots) {
    if (-not (Test-Path -LiteralPath $clientRoot)) {
        Add-Failure "Missing client source directory: $(Get-RelativeRepoPath $clientRoot)"
        continue
    }

    $files = Get-ChildItem -Path $clientRoot -Recurse -File | Where-Object {
        $allowedExtensions.Contains($_.Extension)
    }

    foreach ($file in $files) {
        $relPath = Get-RelativeRepoPath $file.FullName
        $lines = [System.IO.File]::ReadAllLines($file.FullName, [System.Text.Encoding]::UTF8)

        for ($i = 0; $i -lt $lines.Count; $i++) {
            $lineNum = $i + 1
            $line = $lines[$i]
            $trimmed = $line.TrimStart()
            $isComment = $trimmed.StartsWith('//') -or $trimmed.StartsWith('*') -or $trimmed.StartsWith('/*')
            if ($isComment) {
                continue
            }

            # 2-3. String literals referencing /api/app/...
            $literalMatches = [regex]::Matches(
                $line,
                '["''][^"''\r\n]*?(/api/app/[^"''?\s\r\n]+)'
            )
            foreach ($litMatch in $literalMatches) {
                $rawRoute = $litMatch.Groups[1].Value
                $dollarIdx = $rawRoute.IndexOf('$')
                if ($dollarIdx -ge 0) {
                    $rawRoute = $rawRoute.Substring(0, $dollarIdx)
                }
                $route = $rawRoute.TrimEnd('/')
                if ([string]::IsNullOrEmpty($route) -or $route -eq '/api/app') {
                    continue
                }
                $clientRouteRefCount++
                if ($registeredRoutes.Count -gt 0 -and -not $registeredRoutes.Contains($route)) {
                    Add-Failure "Unregistered client route '$route' at ${relPath}:${lineNum} (not found in server/bot/subscription.py)"
                }
            }

            # 4. Retired profile=nekobox or yokhanfitness.ru outside WindowsEndpointMigration.kt
            if ($file.Name -ne 'WindowsEndpointMigration.kt') {
                if ($line -match 'profile=nekobox') {
                    Add-Failure "Retired 'profile=nekobox' reference at ${relPath}:${lineNum}"
                }
                if ($line -match 'yokhanfitness\.ru' -and $line -notmatch '//\s*legacy-bootstrap-compat') {
                    Add-Failure "Retired 'yokhanfitness.ru' reference at ${relPath}:${lineNum}"
                }
            }
        }
    }
}

# 5. WindowsRuntimeController.kt must reference /api/app/xhttp
$winCtrlRel = 'windows-app/src/main/kotlin/com/yokhan/vpn/windows/WindowsRuntimeController.kt'
$winCtrlPath = Join-Path $RepoRoot ($winCtrlRel.Replace('/', '\'))
if (-not (Test-Path -LiteralPath $winCtrlPath)) {
    Add-Failure "Missing file: ${winCtrlRel}:1"
} else {
    $winCtrlText = [System.IO.File]::ReadAllText($winCtrlPath, [System.Text.Encoding]::UTF8)
    if ($winCtrlText -notmatch '/api/app/xhttp') {
        Add-Failure "Windows XHTTP parity missing: ${winCtrlRel}:1 does not reference '/api/app/xhttp'"
    }
}

# 6. WindowsRecoveryDelivery.kt and AndroidRecoveryDelivery.kt must include cloak.yokhan.xyz fallback
$recoveryFiles = @(
    'windows-app/src/main/kotlin/com/yokhan/vpn/windows/WindowsRecoveryDelivery.kt',
    'app/src/main/java/com/yokhan/vpn/app/diagnostics/AndroidRecoveryDelivery.kt'
)
foreach ($recRel in $recoveryFiles) {
    $recPath = Join-Path $RepoRoot ($recRel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $recPath)) {
        Add-Failure "Missing recovery delivery file: ${recRel}:1"
    } else {
        $recText = [System.IO.File]::ReadAllText($recPath, [System.Text.Encoding]::UTF8)
        if ($recText -notmatch 'cloak\.yokhan\.xyz') {
            Add-Failure "Missing 'cloak.yokhan.xyz' fallback in ${recRel}:1"
        }
    }
}

# 7. YokhanRouteManifestVerifier.kt must support manifest v3
$manifestRel = 'app/src/main/java/com/yokhan/vpn/app/manifest/YokhanRouteManifestVerifier.kt'
$manifestPath = Join-Path $RepoRoot ($manifestRel.Replace('/', '\'))
if (-not (Test-Path -LiteralPath $manifestPath)) {
    Add-Failure "Missing manifest verifier file: ${manifestRel}:1"
} else {
    $manifestLines = [System.IO.File]::ReadAllLines($manifestPath, [System.Text.Encoding]::UTF8)
    $foundManifestLine = 0
    $supportsV3 = $false
    for ($i = 0; $i -lt $manifestLines.Count; $i++) {
        $m = [regex]::Match($manifestLines[$i], 'SUPPORTED_MANIFEST_VERSIONS\s*=\s*setOf\(([^)]*)\)')
        if ($m.Success) {
            $foundManifestLine = $i + 1
            if ($m.Groups[1].Value -match '\b3\b') {
                $supportsV3 = $true
            }
            break
        }
    }
    if ($foundManifestLine -eq 0) {
        Add-Failure "SUPPORTED_MANIFEST_VERSIONS not found in ${manifestRel}:1"
    } elseif (-not $supportsV3) {
        Add-Failure "Manifest v3 not supported in SUPPORTED_MANIFEST_VERSIONS at ${manifestRel}:${foundManifestLine}"
    }
}

# 8. WindowsAccessRecovery.kt must handle GATES_DEVICE_PENDING
$winAccessRel = 'windows-app/src/main/kotlin/com/yokhan/vpn/windows/WindowsAccessRecovery.kt'
$winAccessPath = Join-Path $RepoRoot ($winAccessRel.Replace('/', '\'))
if (-not (Test-Path -LiteralPath $winAccessPath)) {
    Add-Failure "Missing Windows access recovery file: ${winAccessRel}:1"
} else {
    $winAccessText = [System.IO.File]::ReadAllText($winAccessPath, [System.Text.Encoding]::UTF8)
    if ($winAccessText -notmatch '\bGATES_DEVICE_PENDING\b') {
        Add-Failure "Missing 'GATES_DEVICE_PENDING' handling in ${winAccessRel}:1"
    }
}

if ($failures.Count -gt 0) {
    foreach ($failure in $failures) {
        Write-Host $failure
    }
    Write-Host "[FAIL] API contract parity check failed with $($failures.Count) violation(s)."
    exit 1
}

Write-Host "[OK] API contract parity verified (backendRoutes=$($registeredRoutes.Count), clientRefs=$clientRouteRefCount, checks=8)"
exit 0
