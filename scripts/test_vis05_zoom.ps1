param(
    [string]$Serial = "",
    [ValidateSet("zoom", "point", "tile", "baseline", "both")]
    [string]$Mode = "zoom",
    [int]$TimeoutSec = 180,
    [switch]$SkipPush
)

$ErrorActionPreference = "Stop"

function Resolve-Serial {
    if ($Serial) { return $Serial }
    $lines = adb devices | Select-String -Pattern "\tdevice$"
    if (-not $lines) { throw "No ADB device connected." }
    return ($lines[0].Line -split "\t")[0].Trim()
}

$dev = Resolve-Serial
Write-Host "Using device: $dev"

$repoRoot = Split-Path -Parent $PSScriptRoot
$localPackDir = Join-Path $repoRoot "scripts\vis05_test_images"
$galleryDir = "/sdcard/Pictures/vis05_test_images"
$appCacheDir = "/sdcard/Android/data/org.bindx.chat/cache/vis05_test_images"

$cases = @(
    @{
        File = "01_code_grid_4k.png"
        Prompt = "Read every code in the CENTER and BOT-RIGHT cells, including the 13px line."
        Expected = @("A5-44-E8G", "B5-28-645", "C5-18-Y9M", "D5-13-L2H7", "A9-44-J4Y", "B9-28-902", "C9-18-T5Z", "D9-13-M1Q8")
    },
    @{
        File = "02_dense_receipt_4k.png"
        Prompt = "What is the TOTAL PAID, the last 4 digits of the card, and the VERIFICATION and SERIAL codes at the bottom?"
        Expected = @("184.73", "8821", "AUTH-7749-K2M8", "SN-904812-BX")
    },
    @{
        File = "03_multicolumn_datasheet_4k.png"
        Prompt = "According to Note 3 at the bottom, what is the max I2C clock and recommended pull-up resistor? Also give the Deep Sleep Current Typ/Max."
        Expected = @("3.4", "1.2", "1.8", "4.0")
    },
    @{
        File = "04_wide_scene_small_sign_4k.png"
        Prompt = "What gate, access code, and hours are printed on the small white sign on the right building?"
        Expected = @("B-14", "583-917", "06:30", "21:45")
    },
    @{
        File = "05_control_simple_shapes.png"
        Prompt = "List the three shapes and their colors from left to right."
        Expected = @("red", "circle", "blue", "square", "green", "triangle")
    }
)

if (-not $SkipPush) {
    Write-Host "Pushing VIS-05.2 test images to Gallery ($galleryDir) and Spoke cache ($appCacheDir)..."
    adb -s $dev shell "mkdir -p '$galleryDir' '$appCacheDir'" | Out-Null
    foreach ($c in $cases) {
        $src = Join-Path $localPackDir $c.File
        if (-not (Test-Path $src)) { throw "Missing test image: $src" }
        adb -s $dev push $src "$galleryDir/$($c.File)" | Out-Null
        adb -s $dev push $src "$appCacheDir/$($c.File)" | Out-Null
        adb -s $dev shell "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d 'file://$galleryDir/$($c.File)'" | Out-Null
    }
    Write-Host "Pushed $($cases.Count) images."
}

$spokePid = ("$((adb -s $dev shell "pidof org.bindx.chat") -join '')").Trim()
if (-not $spokePid) {
    Write-Host ""
    Write-Host "Spoke Chat (org.bindx.chat) is not currently running on $dev." -ForegroundColor Yellow
    Write-Host "Open Spoke Chat on the phone, then re-run:" -ForegroundColor Yellow
    Write-Host "  powershell -ExecutionPolicy Bypass -File .\scripts\test_vis05_zoom.ps1 -Serial $dev -Mode $Mode -SkipPush"
    exit 2
}

$modesToRun = if ($Mode -eq "both") { @("baseline", "zoom") } else { @($Mode) }
$results = @()

foreach ($m in $modesToRun) {
    $zoomOn = ($m -eq "zoom")
    $pointOn = ($m -eq "point")
    $tileOn = ($m -eq "tile")
    Write-Host ""
    Write-Host "=== Running VIS-05.2 suite: mode=$m (zoom_image=$zoomOn, zoom_point=$pointOn, zoom_tile=$tileOn) ===" -ForegroundColor Cyan

    foreach ($c in $cases) {
        $imgPath = "$appCacheDir/$($c.File)"
        adb -s $dev logcat -c
        $sw = [System.Diagnostics.Stopwatch]::StartNew()

        $zoomStr = if ($zoomOn) { "true" } else { "false" }
        $pointStr = if ($pointOn) { "true" } else { "false" }
        $tileStr = if ($tileOn) { "true" } else { "false" }
        $safePath = $imgPath -replace "'", "'\''"
        $safePrompt = $c.Prompt -replace "'", "'\''"
        $shellCmd = "am broadcast -a org.bindx.chat.TEST_VISION_TURN -p org.bindx.chat --es image_path '$safePath' --es prompt '$safePrompt' --ez new_chat true --ez zoom_image $zoomStr --ez zoom_point $pointStr --ez zoom_tile $tileStr"
        adb -s $dev shell $shellCmd | Out-Null

        $doneLine = $null
        $errLine = $null
        while ($sw.Elapsed.TotalSeconds -lt $TimeoutSec) {
            Start-Sleep -Seconds 2
            $logs = adb -s $dev logcat -d -s SpokeChat:V
            $doneMatch = $logs | Select-String -Pattern "TEST_VISION_TURN_DONE " | Select-Object -Last 1
            $errMatch = $logs | Select-String -Pattern "TEST_VISION_TURN_ERROR " | Select-Object -Last 1
            if ($doneMatch) { $doneLine = $doneMatch.Line; break }
            if ($errMatch) { $errLine = $errMatch.Line; break }
        }
        $sw.Stop()
        $elapsedSec = [Math]::Round($sw.Elapsed.TotalSeconds, 1)

        if ($doneLine) {
            $rounds = if ($doneLine -match "rounds=(\d+)") { $Matches[1] } else { "?" }
            $tools = if ($doneLine -match "tools=([^\s]*)") { $Matches[1] } else { "" }
            $answer = if ($doneLine -match "answer=(.*)$") { $Matches[1] } else { "" }
            $missing = @($c.Expected | Where-Object { $answer.IndexOf($_, [System.StringComparison]::OrdinalIgnoreCase) -lt 0 })
            $passed = ($missing.Count -eq 0)
            $status = if ($passed) { "PASS" } else { "MISS($($missing -join ','))" }
            Write-Host ("[{0}] {1} ({2}s, rounds={3}, tools={4})" -f $status, $c.File, $elapsedSec, $rounds, $tools)
            if (-not $passed) {
                Write-Host "  Answer: $answer" -ForegroundColor DarkGray
            }
            $results += [pscustomobject]@{
                Image = $c.File; Mode = $m; Status = $status; Rounds = $rounds; Tools = $tools; Sec = $elapsedSec
            }
        } elseif ($errLine) {
            Write-Host ("[ERROR] {0} ({1}s): {2}" -f $c.File, $elapsedSec, $errLine) -ForegroundColor Red
            $results += [pscustomobject]@{
                Image = $c.File; Mode = $m; Status = "ERROR"; Rounds = "-"; Tools = "-"; Sec = $elapsedSec
            }
        } else {
            Write-Host ("[TIMEOUT] {0} ({1}s)" -f $c.File, $elapsedSec) -ForegroundColor Yellow
            $results += [pscustomobject]@{
                Image = $c.File; Mode = $m; Status = "TIMEOUT"; Rounds = "-"; Tools = "-"; Sec = $elapsedSec
            }
        }
    }
}

Write-Host ""
$results | Format-Table -AutoSize
