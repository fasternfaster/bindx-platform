<#
.SYNOPSIS
    On-device Hub STT integration test (whisper.cpp).
.DESCRIPTION
    Piper-synthesizes a short English phrase, then transcribes it with Hub Whisper.
    Default: Hub TestControlReceiver (TEST_STT_SUCCESS).
    -ViaChat: Spoke Chat TEST_HUB_STT (Chat TTS fixture → Hub prompt(STT); TEST_CHAT_STT_SUCCESS).
.PARAMETER Device
    ADB serial. Default: first authorized device, else emulator-5554.
#>
param(
    [string]$Device = "",
    [string]$Text = "Hello from AI Hub.",
    [int]$TimeoutSec = 0,
    [switch]$ViaChat
)

$ErrorActionPreference = "Stop"
$Receiver = "com.aihub.daemon/.service.TestControlReceiver"

function Get-AdbDevice {
    param([string]$Preferred)
    $lines = adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" }
    $serials = @($lines | ForEach-Object { ($_ -split "\s+")[0] })
    if ($Preferred -and $serials -contains $Preferred) { return $Preferred }
    if ($serials.Count -eq 0) { throw "No authorized ADB devices." }
    return $serials[0]
}

if ($TimeoutSec -le 0) { $TimeoutSec = if ($ViaChat) { 300 } else { 90 } }

$Device = Get-AdbDevice -Preferred $Device
Write-Host "Hub STT integration test on $Device" -ForegroundColor Cyan

$pkgs = (adb -s $Device shell pm list packages) -join "`n"
if ($pkgs -notmatch "package:com\.aihub\.daemon") {
    throw "com.aihub.daemon is not installed on $Device"
}

adb -s $Device shell "am broadcast -a com.aihub.daemon.ACTION_RESCAN_MODELS -n $Receiver" | Out-Null
Start-Sleep -Seconds 2

if ($ViaChat) {
    $pkgs = (adb -s $Device shell pm list packages) -join "`n"
    if ($pkgs -notmatch "package:io\.aihub\.sample\.chat") {
        throw "io.aihub.sample.chat is not installed on $Device"
    }
    adb -s $Device shell "am broadcast -a com.aihub.daemon.ACTION_GRANT_APP --es package_name io.aihub.sample.chat --es modalities 'TEXT_LLM,TTS,STT' -n $Receiver" | Out-Null
    adb -s $Device shell am start -n io.aihub.sample.chat/.MainActivity | Out-Null
    Start-Sleep -Seconds 3
    adb -s $Device logcat -c | Out-Null
    Write-Host "Dispatching TEST_HUB_STT text='$Text' (no mic; Chat TTS fixture -> Hub Whisper)" -ForegroundColor Gray
    Write-Host "Emulator Whisper can take 2-3 minutes. Waiting up to ${TimeoutSec}s..." -ForegroundColor Gray
    adb -s $Device shell "am broadcast -a io.aihub.sample.chat.TEST_HUB_STT --es text '$Text'" | Out-Null
    $successTag = "TEST_CHAT_STT_SUCCESS"
    $failTag = "TEST_CHAT_STT_FAILED"
    $llmTag = "TEST_CHAT_LLM_SUCCESS"
    $userTag = "TEST_CHAT_USER_MSG"
    $ttsTag = "TEST_CHAT_TTS_SUCCESS"
    $logTags = "SpokeAudioAssistant SpokeChat ChatViewModel InferencePipeline WhisperEngine AIHubWhisper TestControlReceiver PiperTtsEngine"
} else {
    adb -s $Device logcat -c | Out-Null
    Write-Host "Dispatching ACTION_TEST_STT text='$Text'" -ForegroundColor Gray
    adb -s $Device shell "am broadcast -a com.aihub.daemon.ACTION_TEST_STT -n $Receiver --es text '$Text'" | Out-Null
    $successTag = "TEST_STT_SUCCESS"
    $failTag = "TEST_STT_FAILED"
    $logTags = "TestControlReceiver WhisperEngine InferencePipeline AIHubWhisper"
}

$deadline = (Get-Date).AddSeconds($TimeoutSec)
$started = Get-Date
$pass = $false
$fail = $false
$detail = ""
$lastPulse = ""
$sttOk = -not $ViaChat
$llmOk = -not $ViaChat
$userOk = -not $ViaChat
$ttsOk = -not $ViaChat
while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 5
    $logs = (adb -s $Device logcat -d -s $logTags.Split(" ")) -join "`n"
    if ($logs -match "${failTag}: (.+)") {
        $fail = $true
        $detail = $Matches[1]
        break
    }
    if ($ViaChat) {
        if (-not $sttOk -and $logs -match "${successTag}: (.+)") {
            $sttOk = $true
            $detail = $Matches[1]
            Write-Host ("  STT ok: {0}" -f $detail) -ForegroundColor Gray
        }
        if (-not $userOk -and $logs -match "${userTag}: (.+)") {
            $userOk = $true
            Write-Host ("  Chat user msg: {0}" -f $Matches[1]) -ForegroundColor Gray
        }
        if (-not $llmOk -and $logs -match "${llmTag}: (.+)") {
            $llmOk = $true
            Write-Host ("  LLM ok: {0}" -f $Matches[1]) -ForegroundColor Gray
        }
        if (-not $ttsOk -and $logs -match "${ttsTag}: (.+)") {
            $ttsOk = $true
            Write-Host ("  Answer TTS ok: {0}" -f $Matches[1]) -ForegroundColor Gray
        }
        if ($sttOk -and $userOk -and $llmOk -and $ttsOk) {
            $pass = $true
            break
        }
    } else {
        if ($logs -match "${successTag}: (.+)") {
            $pass = $true
            $detail = $Matches[1]
            break
        }
    }
    $elapsed = [int]((Get-Date) - $started).TotalSeconds
    $pulse = "waiting"
    if ($ViaChat -and $llmOk -and -not $ttsOk) { $pulse = "LLM done; waiting for answer Piper TTS" }
    elseif ($ViaChat -and $sttOk -and -not $llmOk) { $pulse = "STT done; waiting for TEXT_LLM" }
    elseif ($logs -match "whisper_full samples=(\d+)") { $pulse = "whisper_full samples=$($Matches[1])" }
    elseif ($logs -match "TEST_CHAT_STT: (.+)") { $pulse = $Matches[1] }
    elseif ($logs -match "TTS keep-warm") { $pulse = "Piper fixture done; loading Whisper" }
    elseif ($logs -match "TTS start") { $pulse = "Piper fixture synthesizing" }
    if ($pulse -ne $lastPulse) {
        Write-Host ("  {0,3}s  {1}" -f $elapsed, $pulse) -ForegroundColor DarkGray
        $lastPulse = $pulse
    }
}

$hubPass = $pass
if ($ViaChat -and -not $fail) {
    # Wait briefly for overlay/mic teardown after answer TTS.
    $closeDeadline = (Get-Date).AddSeconds(20)
    $closed = $false
    while ((Get-Date) -lt $closeDeadline) {
        $logs = (adb -s $Device logcat -d -s SpokeChat SpokeAudioAssistant) -join "`n"
        if ($logs -match "TEST_CHAT_VOICE_CLOSED") { $closed = $true; break }
        Start-Sleep -Seconds 2
    }
    if ($closed) {
        Write-Host "  Voice session closed (no leftover mic)" -ForegroundColor Gray
    } else {
        Write-Host "  [WARN] TEST_CHAT_VOICE_CLOSED not seen; forcing stop via fallback path" -ForegroundColor Yellow
    }

    Write-Host "Dispatching TEST_PLATFORM_STT_FALLBACK (Hub STT unavailable -> privacy + platform STT)" -ForegroundColor Gray
    adb -s $Device shell "am broadcast -a io.aihub.sample.chat.TEST_PLATFORM_STT_FALLBACK --es text 'Platform speech fallback.'" | Out-Null
    $fbDeadline = (Get-Date).AddSeconds(30)
    $privacyOk = $false
    $platformOk = $false
    while ((Get-Date) -lt $fbDeadline) {
        Start-Sleep -Seconds 2
        $logs = (adb -s $Device logcat -d -s ChatViewModel SpokeAudioAssistant SpokeChat) -join "`n"
        if (-not $privacyOk -and $logs -match "TEST_PRIVACY_SHOWN: (.+)") {
            $privacyLine = $Matches[1]
            if ($privacyLine -match "hasLocalStt=false") {
                $privacyOk = $true
                Write-Host ("  Privacy notice: {0}" -f $privacyLine) -ForegroundColor Gray
            } else {
                Write-Host ("  [FAIL] Privacy shown but Hub STT still on: {0}" -f $privacyLine) -ForegroundColor Red
                $fail = $true
                $detail = "privacy did not treat Hub STT as unavailable"
                break
            }
        }
        if (-not $platformOk -and $logs -match "TEST_PLATFORM_STT_SUCCESS: (.+)") {
            $platformOk = $true
            Write-Host ("  Platform STT: {0}" -f $Matches[1]) -ForegroundColor Gray
        }
        if ($privacyOk -and $platformOk) { break }
    }
    if (-not $fail -and $privacyOk -and $platformOk -and $hubPass) {
        Write-Host "[PASS] Hub STT E2E + platform fallback/privacy. $detail" -ForegroundColor Green
        exit 0
    }
    if (-not $fail) {
        $detail = "fallback missing privacy=$privacyOk platform=$platformOk hub=$hubPass"
        $fail = $true
    }
}

if ($pass -and -not $ViaChat) {
    Write-Host "[PASS] $detail" -ForegroundColor Green
    exit 0
}
if ($fail) {
    Write-Host "[FAIL] $detail" -ForegroundColor Red
    exit 1
}
Write-Host "[FAIL] Timed out after ${TimeoutSec}s waiting for ${successTag} / ${failTag}" -ForegroundColor Red
adb -s $Device logcat -d -s $logTags.Split(" ") | Select-Object -Last 40
exit 1
