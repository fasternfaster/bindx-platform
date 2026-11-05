<#
.SYNOPSIS
    Migrates legacy manifest.json files to canonical bindx.json on connected ADB device(s).
.DESCRIPTION
    Sprint 28 Task 2 (AST-01.5): Inspects `/sdcard/Documents/LLM Models/` on connected ADB
    devices for existing `manifest.json` files and renames them to `bindx.json`.
    Defaults to dry-run mode and executes renaming only on explicit `-Execute` flag or
    interactive user confirmation prompt.
.PARAMETER DeviceId
    Specific ADB serial number. If omitted, targets connected device(s).
.PARAMETER ModelsDir
    Remote directory path to inspect. Default: '/sdcard/Documents/LLM Models'.
.PARAMETER Execute
    Apply renames immediately without interactive confirmation prompt.
.PARAMETER DryRun
    Force dry-run inspection only (never prompt to rename).
.PARAMETER AllDevices
    Inspect all authorized connected devices when DeviceId is omitted.
#>
param(
    [string]$DeviceId = "",
    [string]$ModelsDir = "/sdcard/Documents/LLM Models",
    [switch]$Execute,
    [switch]$DryRun,
    [switch]$AllDevices
)

$ErrorActionPreference = "Stop"

function Get-AdbDevices {
    $lines = adb devices 2>$null | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" }
    $serials = @($lines | ForEach-Object { ($_ -split "\s+")[0] })
    return $serials
}

# 1. Device discovery
$connectedDevices = Get-AdbDevices
if ($connectedDevices.Count -eq 0) {
    Write-Host "[ERROR] No authorized ADB devices connected." -ForegroundColor Red
    exit 1
}

$targetDevices = @()
if ($DeviceId -ne "") {
    if ($connectedDevices -notcontains $DeviceId) {
        Write-Host "[ERROR] Specified device '$DeviceId' is not among connected devices: $($connectedDevices -join ', ')" -ForegroundColor Red
        exit 1
    }
    $targetDevices = @($DeviceId)
} elseif ($AllDevices -or $connectedDevices.Count -eq 1) {
    $targetDevices = $connectedDevices
} else {
    # Prefer physical phone over emulator when no preference given
    $phone = $connectedDevices | Where-Object { $_ -notmatch "emulator-" } | Select-Object -First 1
    if ($phone) {
        $targetDevices = @($phone)
    } else {
        $targetDevices = @($connectedDevices[0])
    }
}

Write-Host "============================================================" -ForegroundColor Cyan
Write-Host " BindX On-Device Manifest Migration (manifest.json -> bindx.json)" -ForegroundColor Cyan
Write-Host " Target Directory: $ModelsDir" -ForegroundColor Cyan
Write-Host " Mode: $(if ($Execute) { 'EXECUTE (-Execute)' } elseif ($DryRun) { 'DRY-RUN ONLY (-DryRun)' } else { 'DRY-RUN (Interactive Prompt)' })" -ForegroundColor Cyan
Write-Host " Target Devices: $($targetDevices -join ', ')" -ForegroundColor Cyan
Write-Host "============================================================" -ForegroundColor Cyan

$allCandidates = @()

foreach ($dev in $targetDevices) {
    Write-Host "`nScanning device: $dev ..." -ForegroundColor Yellow
    # Check directory existence
    $checkDir = adb -s $dev shell "[ -d '$ModelsDir' ] && echo 'EXISTS'" 2>$null
    if (-not ($checkDir -match "EXISTS")) {
        Write-Host "  Directory not found on ${dev}: $ModelsDir" -ForegroundColor Yellow
        continue
    }

    # Find all manifest.json files under ModelsDir
    $findOutput = adb -s $dev shell "find '$ModelsDir' -name manifest.json -type f 2>/dev/null" 2>$null
    $manifestFiles = @($findOutput | Where-Object { $_ -and $_.Trim().EndsWith("manifest.json") } | ForEach-Object { $_.Trim() })

    if ($manifestFiles.Count -eq 0) {
        Write-Host "  No manifest.json files found on ${dev}." -ForegroundColor Green
        continue
    }

    foreach ($file in $manifestFiles) {
        $parentDir = [System.IO.Path]::GetDirectoryName($file).Replace('\', '/')
        $targetFile = "$parentDir/bindx.json"

        # Check if bindx.json already exists in that directory
        $bindxCheck = adb -s $dev shell "[ -f '$targetFile' ] && echo 'EXISTS'" 2>$null
        $alreadyHasBindx = ($bindxCheck -match "EXISTS")

        $allCandidates += [PSCustomObject]@{
            Device = $dev
            Source = $file
            Target = $targetFile
            ParentDir = $parentDir
            AlreadyHasBindx = $alreadyHasBindx
        }
    }
}

if ($allCandidates.Count -eq 0) {
    Write-Host "`nNo manifest.json files require migration. All models are already up to date!" -ForegroundColor Green
    exit 0
}

Write-Host "`nDiscovered $($allCandidates.Count) candidate file(s):" -ForegroundColor Magenta
foreach ($c in $allCandidates) {
    if ($c.AlreadyHasBindx) {
        Write-Host "  [WARNING] $($c.Device): $($c.Source)" -ForegroundColor Yellow
        Write-Host "            Target already exists ($($c.Target)). Skipped." -ForegroundColor DarkYellow
    } else {
        Write-Host "  [CANDIDATE] $($c.Device): $($c.Source) -> bindx.json" -ForegroundColor White
    }
}

$validCandidates = @($allCandidates | Where-Object { -not $_.AlreadyHasBindx })
if ($validCandidates.Count -eq 0) {
    Write-Host "`nAll candidate manifest.json files already have sibling bindx.json files. No action needed." -ForegroundColor Yellow
    exit 0
}

# Decide whether to execute
$shouldExecute = $false
if ($Execute) {
    $shouldExecute = $true
} elseif ($DryRun) {
    Write-Host "`nDry run complete. $($validCandidates.Count) file(s) would be renamed." -ForegroundColor Yellow
    Write-Host "To execute, run with -Execute or omit -DryRun to be prompted." -ForegroundColor Yellow
    exit 0
} else {
    Write-Host ""
    $reply = Read-Host "Rename $($validCandidates.Count) manifest.json file(s) to bindx.json on device(s)? (y/N)"
    if ($reply -match "^[yY]([eE][sS])?$") {
        $shouldExecute = $true
    } else {
        Write-Host "Migration canceled by user. No files were modified." -ForegroundColor Yellow
        exit 0
    }
}

if ($shouldExecute) {
    Write-Host "`nExecuting migration..." -ForegroundColor Cyan
    $successCount = 0
    $failCount = 0
    foreach ($item in $validCandidates) {
        $src = $item.Source
        $dst = $item.Target
        $res = adb -s $item.Device shell "mv '$src' '$dst' 2>&1"
        if ($LASTEXITCODE -eq 0 -and ($res -notmatch "failed" -and $res -notmatch "Error")) {
            Write-Host "  [RENAMED] $($item.Device): $($item.Source) -> bindx.json" -ForegroundColor Green
            $successCount++
        } else {
            Write-Host "  [FAILED]  $($item.Device): $($item.Source) ($res)" -ForegroundColor Red
            $failCount++
        }
    }

    Write-Host "`nMigration finished: $successCount succeeded, $failCount failed." -ForegroundColor $(if ($failCount -eq 0) { 'Green' } else { 'Yellow' })
}
