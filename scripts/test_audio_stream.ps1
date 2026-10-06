<#
.SYNOPSIS
    On-device streaming STT integration test (Sherpa-ONNX streaming chunk receiver & typed audit audio).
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
    [switch]$KeepUserVoice = $true,
    # Optional: require transcript to start with this phrase (cold-start regression).
    [string]$GroundTruthStart = ""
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
$auditAudioUri = ""
$auditAudioBytes = 0
$partials = 0
$finalTranscript = ""
$sawReady = $false

$logTags = "TestControlReceiver AudioStreamHandler BindXService SherpaSttEngine InferenceWorker"

while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 2
    $logs = (adb -s $Device logcat -d -s $logTags.Split(" ")) -join "`n"

    if ($logs -match "TEST_AUDIO_STREAM_FAILED: (.+)") {
        $fail = $true
        $errorDetail = $Matches[1]
        break
    }

    if ($logs -match "TEST_AUDIO_STREAM_READY") {
        $sawReady = $true
    }

    if ($logs -match "TEST_STREAM_STT_RECEIVED_CHUNKS: count=(\d+) totalBytes=(\d+)") {
        $receivedChunks = [int]$Matches[1]
        $totalBytes = [int]$Matches[2]
    }

    if ($logs -match "TEST_AUDIT_STT_AUDIO: uri=(\S+) bytes=(\d+)") {
        $auditAudioUri = $Matches[1].Trim()
        $auditAudioBytes = [long]$Matches[2]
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
Write-Host "  STT Ready seen: $sawReady" -ForegroundColor Gray
Write-Host "  Chunks Received: $receivedChunks" -ForegroundColor Gray
Write-Host "  Total PCM Bytes: $totalBytes" -ForegroundColor Gray
Write-Host "  Partials Emitted: $partials" -ForegroundColor Gray
Write-Host "  Final Transcript: '$finalTranscript'" -ForegroundColor White
Write-Host "  Audit audioUri: $auditAudioUri ($auditAudioBytes bytes)" -ForegroundColor Yellow

# Ordering: the probe's onReady must land before any partial, and the Hub must not drop pre-ready PCM.
$logLines = @($logs -split "`n")
function Get-FirstLineIndex([string[]]$Lines, [string]$Pattern) {
    for ($i = 0; $i -lt $Lines.Count; $i++) { if ($Lines[$i] -match $Pattern) { return $i } }
    return -1
}
$clientReadyIdx = Get-FirstLineIndex $logLines "TestControlReceiver.*TEST_AUDIO_STREAM_READY"
$hubReadyIdx = Get-FirstLineIndex $logLines "AudioStreamHandler.*TEST_AUDIO_STREAM_READY"
$firstPartialIdx = Get-FirstLineIndex $logLines "TEST_STREAM_CALLBACK_PARTIAL"
$preReadyDrops = @($logLines | Where-Object { $_ -match "Dropping pre-ready audio pointer" }).Count
Write-Host "  Ordering: hubReady=$hubReadyIdx clientReady=$clientReadyIdx firstPartial=$firstPartialIdx preReadyDrops=$preReadyDrops" -ForegroundColor Gray

# Assertions
if (-not $sawReady -or $clientReadyIdx -lt 0) {
    Write-Host "ASSERTION FAILED: Never saw probe-side TEST_AUDIO_STREAM_READY (chunks must wait for STT ready)" -ForegroundColor Red
    exit 1
}
if ($firstPartialIdx -ge 0 -and $firstPartialIdx -lt $clientReadyIdx) {
    Write-Host "ASSERTION FAILED: Partial transcript (line $firstPartialIdx) arrived before probe onReady (line $clientReadyIdx)" -ForegroundColor Red
    exit 1
}
if ($preReadyDrops -gt 0) {
    Write-Host "ASSERTION FAILED: Hub dropped $preReadyDrops pre-ready audio pointer(s); probe streamed before STT ready" -ForegroundColor Red
    exit 1
}
if ($receivedChunks -lt 1) {
    Write-Host "ASSERTION FAILED: No chunks received" -ForegroundColor Red
    exit 1
}
if ($partials -lt 1) {
    Write-Host "ASSERTION FAILED: No partial callbacks emitted" -ForegroundColor Red
    exit 1
}
if ($GroundTruthStart -and -not ($finalTranscript.StartsWith($GroundTruthStart, [System.StringComparison]::OrdinalIgnoreCase))) {
    Write-Host "ASSERTION FAILED: Transcript does not start with ground truth '$GroundTruthStart' (got '$finalTranscript') - possible cold-start clip" -ForegroundColor Red
    exit 1
}
if (-not ($auditAudioUri.StartsWith("file://") -and $auditAudioUri.Contains("stt_audio"))) {
    Write-Host "ASSERTION FAILED: Audit audioUri is not a file:// URI under stt_audio (Keep user voice on?)" -ForegroundColor Red
    exit 1
}
if ($auditAudioBytes -le 44) {
    Write-Host "ASSERTION FAILED: Audit audioBytes ($auditAudioBytes) is not larger than a WAV header" -ForegroundColor Red
    exit 1
}

Write-Host "`nAll Step 2.3 Audio Stream Receiver assertions PASSED." -ForegroundColor Green
exit 0
