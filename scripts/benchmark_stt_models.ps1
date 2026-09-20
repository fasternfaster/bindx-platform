<#
.SYNOPSIS
    Benchmark multiple Sherpa-ONNX streaming STT models on Android device or emulator.
.DESCRIPTION
    Pushes candidate streaming STT models and audio fixtures to target device,
    executes streaming recognition in 100ms PCM chunks via TestControlReceiver,
    measures per-chunk latency, real-time factor (RTF), partial token emissions,
    and accuracy against ground truth transcript.
.PARAMETER Device
    ADB serial. Defaults to first available device or emulator-5554.
.PARAMETER FixturePath
    Local WAV file to benchmark (16 kHz mono).
.PARAMETER GroundTruth
    Ground truth transcript text for accuracy / word error rate evaluation.
#>
param(
    [string]$Device = "",
    [string]$FixturePath = "models\sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile\test_wavs\1.wav",
    [string]$GroundTruth = "",
    [string]$GroundTruthFile = "",
    [int]$TimeoutSec = 300
)

$ErrorActionPreference = "Stop"

if ($GroundTruthFile -and (Test-Path $GroundTruthFile)) {
    $GroundTruth = (Get-Content -Path $GroundTruthFile -Raw).Trim()
} elseif (-not $GroundTruth) {
    $GroundTruth = "GOD AS A DIRECT CONSEQUENCE OF THE SIN WHICH MAN THUS PUNISHED HAD GIVEN HER A LOVELY CHILD WHOSE PLACE WAS ON THAT SAME DISHONOURED BOSOM TO CONNECT HER PARENT FOR EVER WITH THE RACE AND DESCENT OF MORTALS AND TO BE FINALLY A BLESSED SOUL IN HEAVEN"
}

function Get-AdbDevice {
    param([string]$Preferred)
    $lines = adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" }
    $serials = @($lines | ForEach-Object { ($_ -split "\s+")[0] })
    if ($Preferred -and $serials -contains $Preferred) { return $Preferred }
    if ($serials.Count -eq 0) { throw "No authorized ADB devices found." }
    return $serials[0]
}

function Compute-WordMetrics {
    param(
        [string]$Reference,
        [string]$Hypothesis
    )
    $refWords = ($Reference.ToUpper() -replace "[^A-Z0-9\s]", "") -split "\s+" | Where-Object { $_ }
    $hypWords = ($Hypothesis.ToUpper() -replace "[^A-Z0-9\s]", "") -split "\s+" | Where-Object { $_ }

    if ($refWords.Count -eq 0) { return @{ Accuracy = 0.0; Matched = 0; Total = 0 } }

    $matched = 0
    $hypList = [System.Collections.Generic.List[string]]::new()
    foreach ($w in $hypWords) { $hypList.Add($w) }
    foreach ($w in $refWords) {
        $idx = $hypList.IndexOf($w)
        if ($idx -ge 0) {
            $matched++
            $hypList.RemoveAt($idx)
        }
    }

    $acc = [math]::Round(($matched / $refWords.Count) * 100.0, 1)
    return @{
        Accuracy = $acc
        Matched = $matched
        Total = $refWords.Count
    }
}

$Device = Get-AdbDevice -Preferred $Device
Write-Host "============================================================" -ForegroundColor Cyan
Write-Host " Sherpa-ONNX Streaming STT Multi-Model Benchmark Harness" -ForegroundColor Cyan
Write-Host " Target Device: $Device" -ForegroundColor Cyan
Write-Host " Audio Fixture: $FixturePath" -ForegroundColor Cyan
Write-Host "============================================================" -ForegroundColor Cyan

if (-not (Test-Path $FixturePath)) {
    throw "Fixture file not found: $FixturePath"
}

# Push audio fixture to device
$remoteAudio = "/sdcard/Documents/LLM Models/benchmark_fixture.wav"
Write-Host "Deploying benchmark audio fixture to $remoteAudio..." -ForegroundColor Yellow
adb -s $Device push $FixturePath $remoteAudio | Out-Null

# Discover available candidate models in models/ directory
$modelsBase = "models"
$candidateDirs = Get-ChildItem -Directory -Path $modelsBase | Where-Object {
    (Test-Path (Join-Path $_.FullName "tokens.txt")) -or (Test-Path (Join-Path $_.FullName "decoder*.onnx"))
}

if ($candidateDirs.Count -eq 0) {
    Write-Warning "No model directories found in $modelsBase"
    exit 0
}

Write-Host "Discovered $($candidateDirs.Count) candidate models for benchmark:`n" -ForegroundColor Green
$candidateDirs | ForEach-Object { Write-Host " - $($_.Name)" -ForegroundColor Gray }
Write-Host ""

$results = [System.Collections.Generic.List[PSCustomObject]]::new()

foreach ($modelDir in $candidateDirs) {
    $modelName = $modelDir.Name
    $remoteModelDir = "/sdcard/Documents/LLM Models/$modelName"
    Write-Host "------------------------------------------------------------" -ForegroundColor DarkGray
    Write-Host "Evaluating: $modelName" -ForegroundColor Yellow

    # Check if model exists on device; push if missing
    $exists = (adb -s $Device shell "if [ -f '$remoteModelDir/tokens.txt' ]; then echo 1; else echo 0; fi").Trim()
    if ($exists -ne "1") {
        Write-Host "  Model missing on device, pushing $modelName..." -ForegroundColor Gray
        adb -s $Device shell "mkdir -p '/sdcard/Documents/LLM Models/$modelName'" | Out-Null
        Get-ChildItem -Path $modelDir.FullName -File | Where-Object { $_.Extension -match "onnx|txt|model" } | ForEach-Object {
            adb -s $Device push $_.FullName "/sdcard/Documents/LLM Models/$modelName/$($_.Name)" | Out-Null
        }
    }

    # Clear logcat and dispatch benchmark broadcast
    adb -s $Device logcat -c | Out-Null
    adb -s $Device shell "am broadcast -a org.bindx.TEST_SHERPA_STT -n org.bindx.runtime/.service.TestControlReceiver --es model_dir '$remoteModelDir' --es fixture '$remoteAudio'" | Out-Null

    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $done = $false
    $success = $false
    $transcript = ""
    $avgMs = 0.0
    $maxMs = 0
    $chunks = 0
    $err = ""

    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Milliseconds 1500
        $logs = (adb -s $Device logcat -d -s TestControlReceiver) -join "`n"

        if ($logs -match "TEST_SHERPA_STT_FAILED: (.+)") {
            $err = $Matches[1]
            $done = $true
            break
        }

        if ($logs -match "TEST_SHERPA_STT_SUCCESS: .*avgLatencyMs=([0-9\.]+) .*transcript='(.*)'") {
            $avgMs = [double]$Matches[1]
            $transcript = $Matches[2]
            if ($logs -match "chunkMaxMs=(\d+)") { $maxMs = [int]$Matches[1] }
            if ($logs -match "chunks=(\d+)") { $chunks = [int]$Matches[1] }
            $success = $true
            $done = $true
            break
        }
    }

    if ($success) {
        $metrics = Compute-WordMetrics -Reference $GroundTruth -Hypothesis $transcript
        $rtf = [math]::Round(($avgMs / 100.0), 3)
        Write-Host ("  [PASS] Latency: avg {0}ms / max {1}ms | RTF: {2} | Words: {3}/{4} ({5}%)" -f `
            $avgMs, $maxMs, $rtf, $metrics.Matched, $metrics.Total, $metrics.Accuracy) -ForegroundColor Green

        $results.Add([PSCustomObject]@{
            Model = $modelName
            AvgChunkMs = $avgMs
            MaxChunkMs = $maxMs
            RTF = $rtf
            Chunks = $chunks
            WordMatch = "$($metrics.Matched)/$($metrics.Total)"
            Accuracy = "$($metrics.Accuracy)%"
        })
    } else {
        Write-Host ("  [FAIL] $err`n") -ForegroundColor Red
        $results.Add([PSCustomObject]@{
            Model = $modelName
            AvgChunkMs = "-"
            MaxChunkMs = "-"
            RTF = "-"
            Chunks = "-"
            WordMatch = "-"
            Accuracy = "FAILED"
        })
    }
}

Write-Host "`n============================================================" -ForegroundColor Cyan
Write-Host " STT BENCHMARK COMPARATIVE SUMMARY" -ForegroundColor Cyan
Write-Host "============================================================" -ForegroundColor Cyan
$results | Format-Table -Property Model, AvgChunkMs, MaxChunkMs, RTF, WordMatch, Accuracy -AutoSize
