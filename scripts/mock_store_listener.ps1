<#
.SYNOPSIS
    Watches ADB logcat for Mock Play Store install taps (BindXMockStore:I) and
    automatically installs the target debug APK and launches it with EXTRA_DEBUG_REFERRER.
#>
param(
    [string]$Serial = ""
)

$ErrorActionPreference = "Continue"
$RepoRoot = Split-Path -Parent $PSScriptRoot

if (-not $Serial) {
    $Serial = $env:ANDROID_SERIAL
}
if (-not $Serial) {
    $devLine = adb devices | Select-String -Pattern '^([^\s]+)\s+device$' | Select-Object -First 1
    if ($devLine) {
        $Serial = $devLine.Matches[0].Groups[1].Value
    }
}
if (-not $Serial) {
    Write-Error "No connected ADB device found. Connect a device or start an emulator first."
    exit 1
}

$Targets = @{
    "org.bindx.runtime" = @{
        Apk = Join-Path $RepoRoot "bindx-service\build\outputs\apk\debug\bindx-service-debug.apk"
        Component = "org.bindx.runtime/.ui.MainActivity"
    }
    "org.bindx.manager" = @{
        Apk = Join-Path $RepoRoot "bindx-ui\build\outputs\apk\debug\bindx-ui-debug.apk"
        Component = "org.bindx.manager/.ui.MainActivity"
    }
    "org.bindx.chat" = @{
        Apk = Join-Path $RepoRoot "apps\spoke-chat\build\outputs\apk\debug\spoke-chat-debug.apk"
        Component = "org.bindx.chat/.MainActivity"
    }
    "org.bindx.notes" = @{
        Apk = Join-Path $RepoRoot "apps\smart-notes\build\outputs\apk\debug\smart-notes-debug.apk"
        Component = "org.bindx.notes/.MainActivity"
    }
}

# Ensure Mock Play Store is installed on the target device if the APK is available
$installedMock = adb -s $Serial shell pm list packages org.bindx.mockstore 2>$null
if (-not ($installedMock -match "org\.bindx\.mockstore")) {
    $mockApk = Join-Path (Split-Path -Parent $RepoRoot) "bindx-plan\tools\mock-play-store\build\outputs\apk\debug\mock-play-store-debug.apk"
    if (Test-Path $mockApk) {
        Write-Host "[MockStoreListener] Installing Mock Play Store onto $Serial..."
        adb -s $Serial install -r -d $mockApk | Out-Host
    } else {
        Write-Warning "[MockStoreListener] org.bindx.mockstore is not installed and APK not found at: $mockApk"
    }
}

adb -s $Serial logcat -c
Write-Host "======================================================================"
Write-Host " BindX Mock Play Store Listener"
Write-Host " Target Device : $Serial"
Write-Host " Listening for Mock Play Store taps on $Serial..."
Write-Host " Close this window or toggle [22] in install-and-run.bat to stop."
Write-Host "======================================================================"

& adb -s $Serial logcat -v raw -s BindXMockStore:I | ForEach-Object {
    $line = $_
    if ($line -match 'BINDX_MOCK_STORE_INSTALL package=([^\s]+)(?:\s+referrer=(.*))?$') {
        $pkg = $Matches[1].Trim()
        $referrer = if ($Matches[2]) { $Matches[2].Trim() } else { "" }
        Write-Host ""
        Write-Host "[MockStoreListener] Install requested for: $pkg"
        if (-not $Targets.ContainsKey($pkg)) {
            Write-Warning "[MockStoreListener] Unknown package '$pkg' - skipping."
            return
        }
        $target = $Targets[$pkg]
        $apkPath = $target.Apk
        if (-not (Test-Path $apkPath)) {
            Write-Warning "[MockStoreListener] Debug APK missing: $apkPath"
            Write-Warning "Rebuild APKs first (option [14] in install-and-run.bat or ./gradlew assembleDebug)."
            return
        }
        Write-Host "[MockStoreListener] Installing $apkPath..."
        & adb -s $Serial install -r -d $apkPath | Out-Host
        if ($LASTEXITCODE -ne 0) {
            Write-Warning "[MockStoreListener] adb install failed (exit $LASTEXITCODE)."
            return
        }
        $component = $target.Component
        if ($pkg -eq "org.bindx.runtime" -and $referrer) {
            Write-Host "[MockStoreListener] Launching $component with EXTRA_DEBUG_REFERRER..."
            & adb -s $Serial shell "am start -n $component --es EXTRA_DEBUG_REFERRER '$referrer'" | Out-Host
        } else {
            Write-Host "[MockStoreListener] Launching $component..."
            & adb -s $Serial shell am start -n $component | Out-Host
        }
    }
}
