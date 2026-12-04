[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$MsiPath,

    [string]$ExpectedProductVersion,

    [string]$ExpectedUpgradeCode = '{33D7B058-0DA8-4ADA-9108-D4511DA47B21}'
)

$ErrorActionPreference = 'Stop'

function Get-MsiProperty {
    param(
        [Parameter(Mandatory = $true)]
        $Database,

        [Parameter(Mandatory = $true)]
        [string]$Name
    )

    $escapedName = $Name.Replace("'", "''")
    $view = $Database.OpenView("SELECT Value FROM Property WHERE Property = '$escapedName'")
    try {
        [void]$view.Execute()
        $record = $view.Fetch()
        if ($null -eq $record) {
            throw "MSI is missing required property '$Name'."
        }
        return $record.StringData(1)
    }
    finally {
        if ($null -ne $record) {
            [void][Runtime.InteropServices.Marshal]::ReleaseComObject($record)
        }
        [void][Runtime.InteropServices.Marshal]::ReleaseComObject($view)
    }
}

function Get-MsiFileLocations {
    param(
        [Parameter(Mandatory = $true)]
        $Database
    )

    $directories = @{}
    $view = $Database.OpenView('SELECT Directory, Directory_Parent, DefaultDir FROM Directory')
    try {
        [void]$view.Execute()
        while ($null -ne ($record = $view.Fetch())) {
            try {
                $directoryId = $record.StringData(1)
                $parentId = $record.StringData(2)
                $defaultDirectory = $record.StringData(3)
                $targetDirectory = ($defaultDirectory -split ':', 2)[0]
                $directories[$directoryId] = @{
                    Parent = $parentId
                    Name = ($targetDirectory -split '\|', 2)[-1]
                }
            }
            finally {
                [void][Runtime.InteropServices.Marshal]::ReleaseComObject($record)
            }
        }
    }
    finally {
        [void][Runtime.InteropServices.Marshal]::ReleaseComObject($view)
    }

    $componentDirectories = @{}
    $view = $Database.OpenView('SELECT Component, Directory_ FROM Component')
    try {
        [void]$view.Execute()
        while ($null -ne ($record = $view.Fetch())) {
            try {
                $componentDirectories[$record.StringData(1)] = $record.StringData(2)
            }
            finally {
                [void][Runtime.InteropServices.Marshal]::ReleaseComObject($record)
            }
        }
    }
    finally {
        [void][Runtime.InteropServices.Marshal]::ReleaseComObject($view)
    }

    $locations = @{}
    $view = $Database.OpenView('SELECT FileName, Component_ FROM File')
    try {
        [void]$view.Execute()
        while ($null -ne ($record = $view.Fetch())) {
            try {
                $fileName = ($record.StringData(1) -split '\|', 2)[-1]
                $directoryId = $componentDirectories[$record.StringData(2)]
                $parts = [System.Collections.Generic.List[string]]::new()
                $seenDirectories = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)

                while ($directoryId -and $directoryId -ine 'INSTALLDIR') {
                    if (-not $seenDirectories.Add($directoryId) -or -not $directories.ContainsKey($directoryId)) {
                        $parts.Clear()
                        break
                    }
                    $directory = $directories[$directoryId]
                    $parts.Insert(0, $directory.Name)
                    $directoryId = $directory.Parent
                }

                if ($directoryId -ieq 'INSTALLDIR') {
                    if (-not $locations.ContainsKey($fileName)) {
                        $locations[$fileName] = [System.Collections.Generic.List[string]]::new()
                    }
                    $locations[$fileName].Add(($parts -join '/'))
                }
            }
            finally {
                [void][Runtime.InteropServices.Marshal]::ReleaseComObject($record)
            }
        }
    }
    finally {
        [void][Runtime.InteropServices.Marshal]::ReleaseComObject($view)
    }

    return $locations
}

$resolvedPath = (Resolve-Path -LiteralPath $MsiPath -ErrorAction Stop).Path
if ([IO.Path]::GetExtension($resolvedPath) -ine '.msi') {
    throw "Expected an .msi package: $resolvedPath"
}

$serviceXmlPath = Join-Path $PSScriptRoot '..\..\windows-service\src\main\resources\Gates.Service.xml'
[xml]$serviceConfiguration = Get-Content -LiteralPath $serviceXmlPath -Raw
if ($serviceConfiguration.service.executable -cne '%BASE%\..\..\..\GATES.exe' -or
    $serviceConfiguration.service.arguments -cne '--runtime-service') {
    throw 'GATES service must use the installed GATES.exe runtime launcher.'
}

$installer = $null
$database = $null
try {
    $installer = New-Object -ComObject WindowsInstaller.Installer
    $database = $installer.OpenDatabase($resolvedPath, 0)

    $productName = Get-MsiProperty -Database $database -Name 'ProductName'
    $productVersion = Get-MsiProperty -Database $database -Name 'ProductVersion'
    $productCode = Get-MsiProperty -Database $database -Name 'ProductCode'
    $upgradeCode = Get-MsiProperty -Database $database -Name 'UpgradeCode'
    $restartManagerControl = Get-MsiProperty -Database $database -Name 'MSIRESTARTMANAGERCONTROL'
    $secureCustomProperties = Get-MsiProperty -Database $database -Name 'SecureCustomProperties'

    if ($productName -ne 'GATES') {
        throw "Unexpected MSI ProductName '$productName'; expected 'GATES'."
    }
    if ($ExpectedProductVersion -and $productVersion -ne $ExpectedProductVersion) {
        throw "Unexpected MSI ProductVersion '$productVersion'; expected '$ExpectedProductVersion'."
    }
    if ($upgradeCode -ine $ExpectedUpgradeCode) {
        throw "Unexpected MSI UpgradeCode '$upgradeCode'; expected '$ExpectedUpgradeCode'."
    }
    if ($restartManagerControl -ine 'Disable') {
        throw "Unexpected MSIRESTARTMANAGERCONTROL '$restartManagerControl'; expected 'Disable'."
    }
    $secureProps = @($secureCustomProperties -split ';' | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    if ('GATES_KEEP_SERVICE' -notin $secureProps) {
        throw "MSI SecureCustomProperties must include 'GATES_KEEP_SERVICE' (found '$secureCustomProperties')."
    }

    $seqView = $database.OpenView('SELECT Action, Condition, Sequence FROM InstallExecuteSequence')
    $sequences = @{}
    $conditions = @{}
    try {
        [void]$seqView.Execute()
        while ($null -ne ($seqRecord = $seqView.Fetch())) {
            try {
                $actionName = $seqRecord.StringData(1)
                $conditions[$actionName] = $seqRecord.StringData(2)
                $sequences[$actionName] = $seqRecord.IntegerData(3)
            }
            finally {
                [void][Runtime.InteropServices.Marshal]::ReleaseComObject($seqRecord)
            }
        }
    }
    finally {
        [void][Runtime.InteropServices.Marshal]::ReleaseComObject($seqView)
    }
    foreach ($requiredAction in @('InstallInitialize', 'StopGatesRuntime', 'RemoveExistingProducts', 'SetCleanupGatesOnUninstall', 'CleanupGatesOnUninstall', 'StartGatesRuntime')) {
        if (-not $sequences.ContainsKey($requiredAction)) {
            throw "MSI InstallExecuteSequence is missing required action '$requiredAction'."
        }
    }
    if ($sequences['StopGatesRuntime'] -le $sequences['InstallInitialize']) {
        throw "StopGatesRuntime must run after InstallInitialize ($($sequences['StopGatesRuntime']) <= $($sequences['InstallInitialize']))."
    }
    if ($sequences['RemoveExistingProducts'] -le $sequences['InstallInitialize']) {
        throw "RemoveExistingProducts must run after InstallInitialize ($($sequences['RemoveExistingProducts']) <= $($sequences['InstallInitialize']))."
    }
    foreach ($cleanupAction in @('SetCleanupGatesOnUninstall', 'CleanupGatesOnUninstall')) {
        $cleanupCondition = $conditions[$cleanupAction]
        if (-not $cleanupCondition -or
            $cleanupCondition -notmatch 'REMOVE\s*=\s*"ALL"' -or
            $cleanupCondition -notmatch '\bNOT\s+UPGRADINGPRODUCTCODE\b' -or
            $cleanupCondition -notmatch '\bNOT\s+GATES_KEEP_SERVICE\b') {
            throw "MSI InstallExecuteSequence action '$cleanupAction' must guard uninstall cleanup with REMOVE=""ALL"" AND NOT UPGRADINGPRODUCTCODE AND NOT GATES_KEEP_SERVICE (found '$cleanupCondition')."
        }
    }

    $fileLocations = Get-MsiFileLocations -Database $database
    if (-not $fileLocations.ContainsKey('GATES.exe') -or '' -notin $fileLocations['GATES.exe']) {
        throw 'MSI is missing GATES.exe, the configured service launcher.'
    }
    $requiredFiles = [ordered]@{
        'GATES.exe' = ''
        'Gates.Service.exe' = 'app/resources/gates-service'
        'Gates.Service.jar' = 'app/resources/gates-service'
        'Gates.Service.xml' = 'app/resources/gates-service'
        'sing-box.exe' = 'app/resources/yokhan-runtime/windows'
        'libcronet.dll' = 'app/resources/yokhan-runtime/windows'
        'LICENSE' = 'app/resources/yokhan-runtime/windows'
        'xray.exe' = 'app/resources/yokhan-runtime/windows'
        'xray.sha256' = 'app/resources/yokhan-runtime/windows'
        'LICENSE-Xray-core' = 'app/resources/yokhan-runtime/windows'
    }
    $missingFiles = @(
        foreach ($file in $requiredFiles.GetEnumerator()) {
            if (-not $fileLocations.ContainsKey($file.Key) -or $file.Value -notin $fileLocations[$file.Key]) {
                "$($file.Value)/$($file.Key)".TrimStart('/')
            }
        }
    )
    if ($missingFiles.Count -gt 0) {
        throw "MSI is missing required files at their native package paths: $($missingFiles -join ', ')"
    }

    [pscustomobject]@{
        MsiPath = $resolvedPath
        ProductName = $productName
        ProductVersion = $productVersion
        ProductCode = $productCode
        UpgradeCode = $upgradeCode
        VerifiedFiles = @(
            foreach ($file in $requiredFiles.GetEnumerator()) {
                if ($file.Value) { "$($file.Value)/$($file.Key)" } else { $file.Key }
            }
        )
        DatabaseMode = 'ReadOnly'
    }
}
finally {
    if ($null -ne $database) {
        [void][Runtime.InteropServices.Marshal]::ReleaseComObject($database)
    }
    if ($null -ne $installer) {
        [void][Runtime.InteropServices.Marshal]::ReleaseComObject($installer)
    }
}
