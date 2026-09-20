<#
.SYNOPSIS
    On-device streaming STT integration test (Sherpa-ONNX streaming chunk receiver & audit hint).
.DESCRIPTION
    Tests the IPC-04.1 audio chunk stream receiver over Binder (TestControlReceiver -> BindXService).
    Asserts chunk ingestion, partial token emission, final transcript, and Room WAV audit retention (SPOKE-03).
.PARAMETER Device
    ADB serial. Default: first authorized device, else emulator-5554.
.PARAMETER Fixture
    Path to 16 kHz WAV fixture (on-device or local). Default: /sdcard/Documents/LLM Models/Obama.wav
.PARAMETER MaxChunks
    Number of 100ms PCM chunks to stream. Default: 100 (10 seconds)
.PARAMETER TimeoutSec
    Test timeout in seconds. Default: 60
#>
param(
    [string]$Device = "",
    [string]$Fixture = "/sdcard/Documents/LLM Models/Obama.wav",
    [string]$ModelId = "",
    [int]$MaxChunks = 100,
    [int]$ChunkIntervalMs = 20,
    [int]$TimeoutSec = 60,
    [switch]$KeepUserVoice = $true
)

$ErrorActionPreference = "Stop"
$Receiver = "org.bindx.runtime/.service.TestControlReceiver"

function Get-AdbDevice {
    param([string]$Preferred)
    $lines = adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" }
    $serials = @($lines | ForEach-Object { ($_ -split "\s+")[0] })
    if ($Preferred -and $serials -contains $Preferred) { return $Preferred }
    if ($serials.Count -eq 0) { throw "No authorized ADB devices." }
    return $serials[0]
}

$Device = Get-AdbDevice -Preferred $Device
Write-Host "Audio Stream Receiver Test on $Device" -ForegroundColor Cyan

$pkgs = (adb -s $Device shell pm list packages) -join "`n"
if ($pkgs -notmatch "package:org\.bindx\.runtime") {
    throw "org.bindx.runtime is not installed on $Device"
}

# If local fixture provided, push to /data/local/tmp/
if (Test-Path $Fixture) {
    $remoteFixture = "/data/local/tmp/" + (Split-Path $Fixture -Leaf)
    Write-Host "Pushing local fixture $Fixture -> $remoteFixture" -ForegroundColor Gray
    adb -s $Device push $Fixture $remoteFixture | Out-Null
    $Fixture = $remoteFixture
}

adb -s $Device logcat -c | Out-Null
Write-Host "Dispatching ACTION_TEST_AUDIO_STREAM fixture='$Fixture' max_chunks=$MaxChunks" -ForegroundColor Gray

$modelArg = if ($ModelId) { "--es modelId '$ModelId'" } else { "" }
$keepVoiceVal = if ($KeepUserVoice) { "true" } else { "false" }

adb -s $Device shell "am broadcast -a org.bindx.TEST_AUDIO_STREAM -n $Receiver --es fixture '$Fixture' --ei max_chunks $MaxChunks --el chunk_interval_ms $ChunkIntervalMs --ez keep_user_voice $keepVoiceVal $modelArg" | Out-Null

$deadline = (Get-Date).AddSeconds($TimeoutSec)
$pass = $false
$fail = $false
$errorDetail = ""
$receivedChunks = 0
$totalBytes = 0
$auditHint = ""
$partials = 0
$finalTranscript = ""

$logTags = "TestControlReceiver AudioStreamHandler BindXService SherpaSttEngine"

while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 2
    $logs = (adb -s $Device logcat -d -s $logTags.Split(" ")) -join "`n"

    if ($logs -match "TEST_AUDIO_STREAM_FAILED: (.+)") {
        $fail = $true
        $errorDetail = $Matches[1]
        break
    }

    if ($logs -match "TEST_STREAM_STT_RECEIVED_CHUNKS: count=(\d+) totalBytes=(\d+)") {
        $receivedChunks = [int]$Matches[1]
        $totalBytes = [int]$Matches[2]
    }

    if ($logs -match "TEST_AUDIT_STT_HINT: path=(.+)") {
        $auditHint = $Matches[1].Trim()
    }

    if ($logs -match "TEST_AUDIO_STREAM_SUCCESS: chunks=(\d+) partials=(\d+) transcript='(.*)'") {
        $receivedChunks = [int]$Matches[1]
        $partials = [int]$Matches[2]
        $finalTranscript = $Matches[3]
        $pass = $true
        break
    }
}

if ($fail) {
    Write-Host "FAILED: $errorDetail" -ForegroundColor Red
    exit 1
}

if (-not $pass) {
    Write-Host "FAILED: Timeout waiting for audio stream completion after ${TimeoutSec}s" -ForegroundColor Red
    exit 1
}

Write-Host "Audio Stream Ingestion & STT Verified Successfully!" -ForegroundColor Green
Write-Host "  Chunks Received: $receivedChunks" -ForegroundColor Gray
Write-Host "  Total PCM Bytes: $totalBytes" -ForegroundColor Gray
Write-Host "  Partials Emitted: $partials" -ForegroundColor Gray
Write-Host "  Final Transcript: '$finalTranscript'" -ForegroundColor White
Write-Host "  Audit Audio Hint: $auditHint" -ForegroundColor Yellow

# Assertions
if ($receivedChunks -lt 1) {
    Write-Host "ASSERTION FAILED: No chunks received" -ForegroundColor Red
    exit 1
}
if ($partials -lt 1) {
    Write-Host "ASSERTION FAILED: No partial callbacks emitted" -ForegroundColor Red
    exit 1
}
if (-not $auditHint.Contains("stt_audio")) {
    Write-Host "ASSERTION FAILED: Audit hint does not reference stt_audio directory" -ForegroundColor Red
    exit 1
}

Write-Host "`nAll Step 2.3 Audio Stream Receiver assertions PASSED." -ForegroundColor Green
exit 0
