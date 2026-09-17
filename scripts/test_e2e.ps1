<#
.SYNOPSIS
    Automated ADB-driven integration test runner for AI Hub Android.
.DESCRIPTION
    Runs end-to-end testing against an emulator or physical device.
    Monitors logcat for native engine and inference milestones, captures step
    screenshots into a clean report directory, and reports PASS/FAIL with latency.
.PARAMETER Device
    The ADB device serial. Defaults to 'emulator-5554'.
.PARAMETER CleanReport
    Switch to clean previous reports before running. Default is true.
.PARAMETER TimeoutSec
    Maximum time to wait for model inference to complete. Default 60s.
#>
param(
    [string]$Device = "emulator-5554",
    [switch]$CleanReport = $true,
    [int]$TimeoutSec = 60
)

$ErrorActionPreference = "Continue"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectRoot = Resolve-Path "$ScriptDir\.."
$ReportDir = "$ProjectRoot\build\reports\e2e"

Write-Host "==================================================" -ForegroundColor Cyan
Write-Host "  AI Hub Android - E2E Integration Test Runner" -ForegroundColor Cyan
Write-Host "  Target Device: $Device" -ForegroundColor Cyan
Write-Host "==================================================" -ForegroundColor Cyan

# 1. Device Connectivity Check
Write-Host "[1/6] Checking ADB device connectivity..." -ForegroundColor Yellow
$devices = adb devices
$deviceFound = ($devices -match "$Device\s+device").Count -gt 0
if (-not $deviceFound) {
    Write-Error "Device '$Device' is not connected or unauthorized. Found devices:`n$($devices -join "`n")"
    exit 1
}
Write-Host "       Device $Device is connected and authorized." -ForegroundColor Green

# 2. Setup Report Directory
if ($CleanReport -and (Test-Path $ReportDir)) {
    Remove-Item -Recurse -Force $ReportDir
}
New-Item -ItemType Directory -Force -Path $ReportDir | Out-Null
$ReportFile = "$ReportDir\report.md"

$StepResults = @()

function Take-StepScreenshot([string]$stepName) {
    $remotePath = "/data/local/tmp/${stepName}.png"
    $localPath = "$ReportDir\${stepName}.png"
    adb -s $Device shell screencap -p $remotePath
    adb -s $Device pull $remotePath $localPath 2>$null | Out-Null
    adb -s $Device shell rm $remotePath 2>$null | Out-Null
    return $localPath
}

# 3. Check App Installation
Write-Host "[2/6] Verifying installed packages..." -ForegroundColor Yellow
$packages = adb -s $Device shell pm list packages
$hubInstalled = ($packages -match "package:com\.aihub\.daemon").Count -gt 0
$spokeInstalled = ($packages -match "package:io\.aihub\.sample\.chat").Count -gt 0

if (-not $hubInstalled) {
    Write-Error "Package com.aihub.daemon is NOT installed on $Device!"
    exit 1
}
if (-not $spokeInstalled) {
    Write-Error "Package io.aihub.sample.chat is NOT installed on $Device!"
    exit 1
}
Write-Host "       com.aihub.daemon and io.aihub.sample.chat are installed." -ForegroundColor Green

function Handle-PendingConsent {
    $focus = (adb -s $Device shell dumpsys window | Select-String "mCurrentFocus") -join "`n"
    if ($focus -match "ConsentActivity") {
        Write-Host "       Detected ConsentActivity! Auto-approving authorization..." -ForegroundColor Yellow
        # Tap 'Always' option at (300, 1600)
        adb -s $Device shell input tap 300 1600
        Start-Sleep -Milliseconds 400
        # Tap 'Grant Access' at (765, 1900)
        adb -s $Device shell input tap 765 1900
        Start-Sleep -Seconds 1
        adb -s $Device shell am start -n io.aihub.sample.chat/.MainActivity | Out-Null
        Start-Sleep -Seconds 1
        return $true
    }
    return $false
}

# 4. Launch AI Hub and Spoke Chat Fresh
Write-Host "[3/6] Launching AI Hub and Spoke Chat fresh..." -ForegroundColor Yellow
adb -s $Device shell am force-stop io.aihub.sample.chat
Start-Sleep -Milliseconds 500
adb -s $Device logcat -c
adb -s $Device shell am start -n com.aihub.daemon/.ui.MainActivity | Out-Null
Start-Sleep -Seconds 2
adb -s $Device shell am start -n io.aihub.sample.chat/.MainActivity | Out-Null
Start-Sleep -Seconds 3

# Check if ConsentActivity appeared immediately on bind
if (Handle-PendingConsent) {
    Take-StepScreenshot "01b_consent_approved" | Out-Null
    $StepResults += [PSCustomObject]@{ Step = "Authorization Request"; Status = "PASS"; Details = "Granted access for Spoke Chat in ConsentActivity"; Screenshot = "01b_consent_approved.png" }
}

$shot1 = Take-StepScreenshot "01_chat_launched"
$StepResults += [PSCustomObject]@{ Step = "Launch Apps"; Status = "PASS"; Details = "AI Hub & Spoke Chat launched fresh"; Screenshot = "01_chat_launched.png" }

# 5. Trigger Inference
Write-Host "[4/6] Triggering inference prompt..." -ForegroundColor Yellow
# Tap 'Brainstorm ideas' chip (x=250, y=1270 on 1080x2400)
adb -s $Device shell input tap 250 1270
Start-Sleep -Milliseconds 800

# Check if consent prompt intercepted the request
if (Handle-PendingConsent) {
    Take-StepScreenshot "01b_consent_approved" | Out-Null
    $StepResults += [PSCustomObject]@{ Step = "Authorization Request"; Status = "PASS"; Details = "Granted access for Spoke Chat during inference request"; Screenshot = "01b_consent_approved.png" }
    # Re-trigger prompt after consent
    adb -s $Device shell input tap 250 1270
    Start-Sleep -Milliseconds 800
}

# Fallback: if chip was not present, type into the message input field (y=2220, x=400) and send (y=2220, x=900)
$recentLogs = (adb -s $Device logcat -d -s "InferencePipeline") -join "`n"
if ($recentLogs -notmatch "Loading model") {
    Write-Host "       Suggestion chip did not trigger; entering text into chat input..." -ForegroundColor Yellow
    adb -s $Device shell input tap 400 2220
    Start-Sleep -Milliseconds 500
    adb -s $Device shell input text "Tell%sme%sa%sjoke"
    Start-Sleep -Milliseconds 500
    adb -s $Device shell input tap 900 2220
}

$shot2 = Take-StepScreenshot "02_prompt_triggered"

# 6. Poll Logcat for Inference Milestones
Write-Host "[5/6] Waiting for model loading and token generation (Timeout: ${TimeoutSec}s)..." -ForegroundColor Yellow
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$loaded = $false
$generationStarted = $false
$generationFinished = $false
$modelName = "Unknown"
$tokensPerSec = "N/A"

while ($sw.Elapsed.TotalSeconds -lt $TimeoutSec) {
    $rawLogs = adb -s $Device logcat -d -s "InferencePipeline" "AIHubNative"
    $logsStr = ($rawLogs -join "`n")
    
    if (-not $loaded) {
        if ($logsStr -match "Loading model:\s+([^\r\n]+)") {
            $modelName = $Matches[1].Trim()
        }
        if ($logsStr -match "Model successfully resident in memory!") {
            $loaded = $true
            Write-Host "       Model loaded: $modelName ($([math]::Round($sw.Elapsed.TotalSeconds, 1))s)" -ForegroundColor Green
        }
    }

    if ($loaded -and -not $generationStarted) {
        if ($logsStr -match "Starting generation") {
            $generationStarted = $true
            Write-Host "       Generation started ($([math]::Round($sw.Elapsed.TotalSeconds, 1))s)" -ForegroundColor Green
        }
    }

    if ($generationStarted) {
        if ($logsStr -match "Prompt prefill:\s+([^\r\n]+)") {
            $tokensPerSec = $Matches[1].Trim()
        }
        # Wait a reasonable window for tokens to accumulate
        if ($sw.Elapsed.TotalSeconds -gt 15) {
            $generationFinished = $true
            break
        }
    }

    Start-Sleep -Seconds 1
}

$shot3 = Take-StepScreenshot "03_inference_streaming"

if ($loaded -and $generationStarted) {
    Write-Host "       Inference executed successfully!" -ForegroundColor Green
    $StepResults += [PSCustomObject]@{ 
        Step = "Inference Execution"
        Status = "PASS"
        Details = "Model: $modelName | Prefill: $tokensPerSec | Elapsed: $([math]::Round($sw.Elapsed.TotalSeconds, 1))s"
        Screenshot = "03_inference_streaming.png"
    }
} else {
    Write-Host "       Inference failed or timed out! Loaded: $loaded, Started: $generationStarted" -ForegroundColor Red
    $StepResults += [PSCustomObject]@{ 
        Step = "Inference Execution"
        Status = "FAIL"
        Details = "Timeout after ${TimeoutSec}s (Loaded: $loaded, Started: $generationStarted)"
        Screenshot = "03_inference_streaming.png"
    }
}

# 7. Generate Test Report
Write-Host "[6/6] Generating test report..." -ForegroundColor Yellow
$md = @"
# AI Hub Android - E2E Integration Test Report

- **Date / Time**: $(Get-Date -Format "yyyy-MM-dd HH:mm:ss")
- **Target Device**: $Device
- **Overall Result**: $(if ($StepResults.Status -contains "FAIL") { "❌ FAIL" } else { "✅ PASS" })

## Test Steps

| Step | Status | Details | Screenshot |
|---|---|---|---|
"@

foreach ($res in $StepResults) {
    $statusIcon = if ($res.Status -eq "PASS") { "✅ PASS" } else { "❌ FAIL" }
    $md += "`n| $($res.Step) | $statusIcon | $($res.Details) | ![$($res.Step)]($($res.Screenshot)) |"
}

$logTail = ($logs | Select-Object -Last 30) -join "`r`n"
$md += "`r`n`r`n## Relevant Logcat Snippet`r`n`r`n``````text`r`n$logTail`r`n```````r`n"

Set-Content -Path $ReportFile -Value $md -Encoding UTF8
Write-Host "       Report saved to: $ReportFile" -ForegroundColor Green

Write-Host "`n==================================================" -ForegroundColor Cyan
Write-Host "  TEST SUMMARY" -ForegroundColor Cyan
Write-Host "==================================================" -ForegroundColor Cyan
$StepResults | Format-Table -AutoSize

if ($StepResults.Status -contains "FAIL") {
    exit 1
} else {
    exit 0
}
