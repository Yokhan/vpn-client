[CmdletBinding()]
param(
    [string[]]$Paths = @(),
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

function Get-ChangedRepoPaths {
    param([string]$RootPath)

    $collected = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
    $gitCmd = Get-Command git -ErrorAction SilentlyContinue
    if ($null -eq $gitCmd) {
        Write-Warning '[WARN] git is not available; pass -Paths explicitly to target quick gates.'
        return @()
    }

    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $diffOut = & git -C $RootPath -c core.autocrlf=false diff --name-only HEAD 2>$null
        if ($LASTEXITCODE -eq 0 -and $diffOut) {
            foreach ($line in $diffOut) {
                $text = [string]$line
                if (-not [string]::IsNullOrWhiteSpace($text)) {
                    [void]$collected.Add(($text.Trim() -replace '\\', '/'))
                }
            }
        }

        $untrackedOut = & git -C $RootPath -c core.autocrlf=false ls-files --others --exclude-standard 2>$null
        if ($LASTEXITCODE -eq 0 -and $untrackedOut) {
            foreach ($line in $untrackedOut) {
                $text = [string]$line
                if (-not [string]::IsNullOrWhiteSpace($text)) {
                    [void]$collected.Add(($text.Trim() -replace '\\', '/'))
                }
            }
        }
    } finally {
        $ErrorActionPreference = $prevEap
    }

    return @($collected)
}

function Assert-StaticRules {
    param(
        [string]$RootPath,
        [array]$Rules
    )

    foreach ($rule in $Rules) {
        $rel = $rule.Path
        $fullPath = Join-Path $RootPath ($rel -replace '/', '\')
        if (-not (Test-Path -LiteralPath $fullPath)) {
            throw "Missing required file for static guard '$($rule.Name)': $rel"
        }
        $content = [System.IO.File]::ReadAllText($fullPath, [System.Text.Encoding]::UTF8)
        if ($rule.MustMatch) {
            foreach ($pattern in $rule.MustMatch) {
                if (-not [regex]::IsMatch($content, $pattern)) {
                    throw "[$($rule.Name)] $rel must match '$pattern'"
                }
            }
        }
        if ($rule.MustNotMatch) {
            foreach ($pattern in $rule.MustNotMatch) {
                if ([regex]::IsMatch($content, $pattern)) {
                    throw "[$($rule.Name)] $rel must not match '$pattern'"
                }
            }
        }
    }
}

try {
    $targetPaths = [System.Collections.Generic.List[string]]::new()
    if ($Paths -and $Paths.Count -gt 0) {
        foreach ($p in $Paths) {
            foreach ($item in ($p -split ',')) {
                if (-not [string]::IsNullOrWhiteSpace($item)) {
                    $targetPaths.Add(($item.Trim() -replace '\\', '/'))
                }
            }
        }
    } else {
        foreach ($p in (Get-ChangedRepoPaths -RootPath $RepoRoot)) {
            $targetPaths.Add($p)
        }
    }

    if ($targetPaths.Count -eq 0) {
        Write-Host '[OK] GATES Quick Gate: no modified or untracked paths detected.'
        exit 0
    }

    $runXraySsot = $false
    $runInstaller = $false
    $runApiContract = $false
    $runParityAndSharedUi = $false

    foreach ($p in $targetPaths) {
        if ($p -match 'jniLibs/|XraySidecarPlatform') {
            $runXraySsot = $true
        }
        if ($p -match 'main\.wxs|GatesBootstrapper|GATES-install\.cmd') {
            $runInstaller = $true
        }
        if ($p -match 'subscription\.py|WindowsRuntimeController|YokhanKeycloakAuth|RecoveryDelivery|ManifestVerifier') {
            $runApiContract = $true
        }
        if ($p -match 'shared/ui/|parity-manifest\.json|nb4a\.properties') {
            $runParityAndSharedUi = $true
        }
    }

    $triggeredCount = 0

    if ($runXraySsot) {
        $triggeredCount++
        Write-Host '[QuickGate] Running Xray SSOT static check...'
        Assert-StaticRules -RootPath $RepoRoot -Rules @(
            @{
                Name = 'xray-ssot-buildconfig'
                Path = 'app/src/main/java/io/nekohasekai/sagernet/bg/proto/XraySidecarPlatform.kt'
                MustMatch = @('BuildConfig\.')
                MustNotMatch = @('(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])')
            }
        )
        Write-Host '[OK] Xray SSOT static check passed.'
    }

    if ($runInstaller) {
        $triggeredCount++
        Write-Host '[QuickGate] Running Windows installer contract Pester tests...'
        $pesterTestPath = Join-Path $RepoRoot 'windows-app\tools\Test-GatesInstallerContract.Tests.ps1'
        $pesterCmd = Get-Command Invoke-Pester -ErrorAction SilentlyContinue
        if ($null -eq $pesterCmd) {
            Write-Warning '[WARN] Invoke-Pester is not available; skipping Windows installer contract Pester tests.'
        } else {
            $pesterParams = @{ PassThru = $true }
            if ($pesterCmd.Parameters.ContainsKey('Path')) {
                $pesterParams['Path'] = $pesterTestPath
            } else {
                $pesterParams['Script'] = $pesterTestPath
            }
            $pesterResult = Invoke-Pester @pesterParams
            if ($null -eq $pesterResult -or $pesterResult.FailedCount -gt 0) {
                $failed = if ($null -ne $pesterResult) { $pesterResult.FailedCount } else { 'unknown' }
                throw "Windows installer contract Pester tests failed (FailedCount=$failed)."
            }
        }
    }

    if ($runApiContract) {
        $triggeredCount++
        Write-Host '[QuickGate] Running API contract parity check...'
        $subscriptionPath = Join-Path $BackendRoot 'server\bot\subscription.py'
        if (Test-Path -LiteralPath $subscriptionPath) {
            $apiScript = Join-Path $RepoRoot 'tools\Test-ApiContractParity.ps1'
            $global:LASTEXITCODE = 0
            & $apiScript -RepoRoot $RepoRoot -BackendRoot $BackendRoot
            if ($LASTEXITCODE -ne 0) {
                throw "API contract parity script failed with exit code $LASTEXITCODE."
            }
        } else {
            Write-Warning "[WARN] Backend repo not found at '$BackendRoot' (missing server/bot/subscription.py); skipping API contract parity."
        }
    }

    if ($runParityAndSharedUi) {
        $triggeredCount++
        Write-Host '[QuickGate] Running Platform Parity (-Strict) and shared UI palette guard...'
        $parityScript = Join-Path $RepoRoot 'tools\Test-PlatformParity.ps1'
        $global:LASTEXITCODE = 0
        & $parityScript -Strict
        if ($LASTEXITCODE -ne 0) {
            throw "Platform parity script failed with exit code $LASTEXITCODE."
        }
        Assert-StaticRules -RootPath $RepoRoot -Rules @(
            @{
                Name = 'shared-form-kit-palette'
                Path = 'shared/ui/src/commonMain/kotlin/com/yokhan/vpn/shared/ui/form/YokhanFormKit.kt'
                MustNotMatch = @('\bYokhan(Red|Green)\b')
            },
            @{
                Name = 'shared-route-kit-palette'
                Path = 'shared/ui/src/commonMain/kotlin/com/yokhan/gates/shared/ui/route/YokhanRouteKit.kt'
                MustNotMatch = @('\bYokhan(Red|Green)\b')
            }
        )
        Write-Host '[OK] Shared UI palette guard passed.'
    }

    if ($triggeredCount -eq 0) {
        Write-Host "[OK] GATES Quick Gate: no mapped gate triggered for $($targetPaths.Count) path(s)."
    } else {
        Write-Host "[OK] GATES Quick Gate PASSED ($triggeredCount gate(s) run for $($targetPaths.Count) path(s))."
    }
    exit 0
} catch {
    Write-Host "[FAIL] GATES Quick Gate FAILED: $($_.Exception.Message)"
    exit 1
}
