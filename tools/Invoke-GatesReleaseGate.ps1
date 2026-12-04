[CmdletBinding()]
param(
    [switch]$RunGradle,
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

function Assert-StaticRules {
    param(
        [string]$RootPath,
        [array]$Rules
    )

    $violations = [System.Collections.Generic.List[string]]::new()
    foreach ($rule in $Rules) {
        $rel = $rule.Path
        $fullPath = Join-Path $RootPath ($rel -replace '/', '\')
        if (-not (Test-Path -LiteralPath $fullPath)) {
            $violations.Add("Missing required file for static invariant '$($rule.Name)': $rel")
            continue
        }
        $content = [System.IO.File]::ReadAllText($fullPath, [System.Text.Encoding]::UTF8)
        if ($rule.MustMatch) {
            foreach ($pattern in $rule.MustMatch) {
                if (-not [regex]::IsMatch($content, $pattern)) {
                    $violations.Add("[$($rule.Name)] $rel must match '$pattern'")
                }
            }
        }
        if ($rule.MustNotMatch) {
            foreach ($pattern in $rule.MustNotMatch) {
                if ([regex]::IsMatch($content, $pattern)) {
                    $violations.Add("[$($rule.Name)] $rel must not match '$pattern'")
                }
            }
        }
    }

    if ($violations.Count -gt 0) {
        foreach ($v in $violations) {
            Write-Host "[FAIL] $v"
        }
        throw "Static prevention invariants failed with $($violations.Count) violation(s)."
    }
}

$staticRules = @(
    @{
        Name = 'xray-ssot-buildconfig'
        Path = 'app/src/main/java/io/nekohasekai/sagernet/bg/proto/XraySidecarPlatform.kt'
        MustMatch = @('BuildConfig\.')
        MustNotMatch = @('(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])')
    },
    @{
        Name = 'uk-strings-no-legacy-brand'
        Path = 'app/src/main/res/values-uk/strings.xml'
        MustNotMatch = @('BUFF IT')
    },
    @{
        Name = 'shortcuts-no-legacy-icon'
        Path = 'app/src/main/res/xml/shortcuts.xml'
        MustNotMatch = @('ic_qu_shadowsocks_launcher')
    },
    @{
        Name = 'config-fragment-no-legacy-brand'
        Path = 'app/src/main/java/com/yokhan/vpn/app/ui/ConfigurationFragment.kt'
        MustNotMatch = @('SN Link')
    },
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

try {
    Write-Host '[1/5] Checking cross-platform parity (strict)...'
    $parityScript = Join-Path $RepoRoot 'tools\Test-PlatformParity.ps1'
    $global:LASTEXITCODE = 0
    & $parityScript -Strict
    if ($LASTEXITCODE -ne 0) {
        throw "Platform parity script failed with exit code $LASTEXITCODE."
    }

    Write-Host '[2/5] Checking client/backend API contract parity...'
    $subscriptionPath = Join-Path $BackendRoot 'server\bot\subscription.py'
    if (Test-Path -LiteralPath $subscriptionPath) {
        $apiScript = Join-Path $RepoRoot 'tools\Test-ApiContractParity.ps1'
        $global:LASTEXITCODE = 0
        & $apiScript -RepoRoot $RepoRoot -BackendRoot $BackendRoot
        if ($LASTEXITCODE -ne 0) {
            throw "API contract parity script failed with exit code $LASTEXITCODE."
        }
    } else {
        Write-Warning "[WARN] Backend repo not found at '$BackendRoot' (missing server/bot/subscription.py); skipping API contract parity in isolated CI."
    }

    Write-Host '[3/5] Checking Windows installer contract (Pester)...'
    $pesterTestPath = Join-Path $RepoRoot 'windows-app\tools\Test-GatesInstallerContract.Tests.ps1'
    $pesterCmd = Get-Command Invoke-Pester -ErrorAction SilentlyContinue
    if ($null -eq $pesterCmd) {
        Write-Warning '[WARN] Invoke-Pester command not available; skipping Windows installer contract Pester tests.'
    } elseif (-not (Test-Path -LiteralPath $pesterTestPath)) {
        throw "Missing Windows installer Pester test file: $pesterTestPath"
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

    Write-Host '[4/5] Checking static prevention invariants...'
    Assert-StaticRules -RootPath $RepoRoot -Rules $staticRules
    Write-Host "[OK] Static prevention invariants verified (rules=$($staticRules.Count))"

    if ($RunGradle) {
        Write-Host '[5/5] Running Gradle verification tasks...'
        Push-Location $RepoRoot
        try {
            $gradlew = Join-Path $RepoRoot 'gradlew.bat'
            if (-not (Test-Path -LiteralPath $gradlew)) {
                throw "Missing Gradle wrapper: $gradlew"
            }
            $global:LASTEXITCODE = 0
            & $gradlew `
                :shared-domain:allTests `
                :shared-ui:desktopTest `
                :shared-ui:testDebugUnitTest `
                :windows-service:check `
                :windows-app:check `
                :app:verifyPinnedAndroidXray `
                :app:testOssDebugUnitTest `
                --no-daemon `
                --max-workers=1
            if ($LASTEXITCODE -ne 0) {
                throw "Gradle verification failed with exit code $LASTEXITCODE."
            }
        } finally {
            Pop-Location
        }
    } else {
        Write-Host '[5/5] Skipping Gradle verification (pass -RunGradle for full release gate).'
    }

    Write-Host '[OK] GATES Release Gate PASSED'
    exit 0
} catch {
    Write-Host "[FAIL] GATES Release Gate FAILED: $($_.Exception.Message)"
    exit 1
}
