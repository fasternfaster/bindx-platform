<#
.SYNOPSIS
    Pull Spoke Chat voice_capture dump folders from a device for offline barge/STT tuning.
.DESCRIPTION
    See docs/VOICE_CAPTURE_HARNESS.md. Copies
    /sdcard/Android/data/org.bindx.chat/files/voice_capture/ to a host folder.
.PARAMETER DeviceId
    ADB serial (phone or emulator). Default: first authorized device.
.PARAMETER OutDir
    Host destination. Default: Desktop\voice_capture\<timestamp>
.PARAMETER ClearDevice
    Also delete dumps on device after a successful pull.
#>
param(
    [string]$DeviceId = "",
    [string]$OutDir = "",
    [switch]$ClearDevice
)

$ErrorActionPreference = "Stop"
$RemoteRoot = "/sdcard/Android/data/org.bindx.chat/files/voice_capture"

function Get-AdbDevice {
    param([string]$Preferred)
    $lines = adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" }
    $serials = @($lines | ForEach-Object { ($_ -split "\s+")[0] })
    if ($Preferred -and $serials -contains $Preferred) { return $Preferred }
    if ($serials.Count -eq 0) { throw "No authorized ADB devices." }
    # Prefer physical phone over emulator when no preference given
    $phone = $serials | Where-Object { $_ -notmatch "emulator-" } | Select-Object -First 1
    if ($phone) { return $phone }
    return $serials[0]
}

$DeviceId = Get-AdbDevice -Preferred $DeviceId
Write-Host "Pulling voice_capture from $DeviceId" -ForegroundColor Cyan

$pkgs = (adb -s $DeviceId shell pm list packages) -join "`n"
if ($pkgs -notmatch "package:org\.bindx\.chat") {
    throw "org.bindx.chat is not installed on $DeviceId"
}

$listing = adb -s $DeviceId shell "ls -1 `"$RemoteRoot`" 2>/dev/null" 2>$null
if (-not $listing -or ($listing -join "") -match "No such file") {
    throw "No voice_capture folder on device yet. Enable with:`n  adb -s $DeviceId shell am broadcast -a org.bindx.chat.TEST_VOICE_CAPTURE -p org.bindx.chat --ez enable true`nthen run a voice turn."
}

$stamp = Get-Date -Format "yyyyMMdd_HHmmss"
if (-not $OutDir) {
    $OutDir = Join-Path ([Environment]::GetFolderPath("Desktop")) "voice_capture\$stamp"
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

Write-Host "Host: $OutDir" -ForegroundColor Gray
adb -s $DeviceId pull $RemoteRoot $OutDir
if ($LASTEXITCODE -ne 0) { throw "adb pull failed (exit $LASTEXITCODE)" }

# adb pull may nest voice_capture/; flatten listing for the user
$nested = Join-Path $OutDir "voice_capture"
if (Test-Path $nested) {
    Get-ChildItem $nested -Directory | ForEach-Object {
        $dest = Join-Path $OutDir $_.Name
        if (-not (Test-Path $dest)) { Move-Item $_.FullName $dest }
    }
}

$turns = @(Get-ChildItem $OutDir -Directory | Sort-Object LastWriteTime -Descending)
Write-Host ("Pulled {0} turn folder(s):" -f $turns.Count) -ForegroundColor Green
$turns | Select-Object -First 10 | ForEach-Object { Write-Host ("  " + $_.Name) }
if ($turns.Count -gt 10) { Write-Host ("  ... +{0} more" -f ($turns.Count - 10)) }

Write-Host ""
Write-Host "Next: edit notes.txt in the barged turn, play barge_preroll_*.wav vs lane4_sent.wav, read timeline.json." -ForegroundColor Cyan
Write-Host "Doc: docs/VOICE_CAPTURE_HARNESS.md"

if ($ClearDevice) {
    adb -s $DeviceId shell "rm -rf `"$RemoteRoot`"/*"
    Write-Host "Cleared device dumps." -ForegroundColor Yellow
}
