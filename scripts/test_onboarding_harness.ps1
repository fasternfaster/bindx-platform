<#
.SYNOPSIS
    End-to-end onboarding harness (AST-04.4):
    Spoke App (missing BindX) -> Mock Play Store -> Install BindX Service + Referrer -> Wishlist -> Model Manager.
    Emulator-only: refuses to run against a physical phone unless -Serial targets an emulator.
#>
param(
    [string]$Serial = "",
    [switch]$SkipBuild,
    [switch]$FastRestoreModels
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot

if (-not $Serial) {
    $emu = adb devices | Select-String -Pattern '^(emulator-\d+)\s+device' | Select-Object -First 1
    if (-not $emu) {
        throw "No running Android emulator found. Start an AVD first or pass -Serial emulator-XXXX."
    }
    $Serial = $emu.Matches[0].Groups[1].Value
}
if ($Serial -notmatch '^emulator-') {
    throw "Refusing to run onboarding uninstall/reset harness against non-emulator '$Serial'."
}
Write-Host "Targeting emulator: $Serial"

$MockStoreDir = Join-Path (Split-Path -Parent $RepoRoot) "bindx-plan\tools\mock-play-store"

if (-not $SkipBuild) {
    Push-Location $RepoRoot
    try {
        .\gradlew -p $MockStoreDir assembleDebug
        if ($LASTEXITCODE -ne 0) { throw "Mock Play Store assembleDebug failed." }
        .\gradlew :apps:spoke-chat:assembleDebug :bindx-service:assembleDebug :bindx-ui:assembleDebug
        if ($LASTEXITCODE -ne 0) { throw "Gradle assembleDebug failed." }
    } finally {
        Pop-Location
    }
}

$mockStoreApk = Join-Path $MockStoreDir "build\outputs\apk\debug\mock-play-store-debug.apk"
$spokeApk = Join-Path $RepoRoot "apps\spoke-chat\build\outputs\apk\debug\spoke-chat-debug.apk"
$serviceApk = Join-Path $RepoRoot "bindx-service\build\outputs\apk\debug\bindx-service-debug.apk"
$managerApk = Join-Path $RepoRoot "bindx-ui\build\outputs\apk\debug\bindx-ui-debug.apk"

# 1. Clean pre-installed state: non-destructively hide existing models (.ignore), uninstall BindX Service, install Mock Play Store & Spoke Chat
& (Join-Path $PSScriptRoot "manage_staging.ps1") -Action StageClean -Serial $Serial
adb -s $Serial install -r -d $mockStoreApk | Out-Null
adb -s $Serial install -r -d $spokeApk | Out-Null
adb -s $Serial install -r -d $managerApk | Out-Null

# 2. Launch Spoke Chat with Mock Play Store debug flag
adb -s $Serial logcat -c
adb -s $Serial shell am start -n org.bindx.chat/.MainActivity --ez EXTRA_DEBUG_MOCK_STORE true
Start-Sleep -Seconds 2
Write-Host "Spoke Chat launched in missing-service state. Tap 'Continue' -> 'Install' in Mock Play Store (or harness waits for BINDX_MOCK_STORE_INSTALL)."

# 3. Wait up to 30s for BINDX_MOCK_STORE_INSTALL in logcat
$referrer = ""
$deadline = (Get-Date).AddSeconds(30)
while ((Get-Date) -lt $deadline) {
    $line = adb -s $Serial logcat -d -s BindXMockStore:I | Select-String -Pattern 'BINDX_MOCK_STORE_INSTALL package=org\.bindx\.runtime referrer=(.*)$' | Select-Object -Last 1
    if ($line) {
        $referrer = $line.Matches[0].Groups[1].Value.Trim()
        break
    }
    Start-Sleep -Milliseconds 500
}

if (-not $referrer) {
    Write-Host "No interactive Install tap observed within 30s; skipping automatic APK push."
    exit 0
}

Write-Host "Captured referrer: $referrer"

# 4. Install BindX Service and inject captured referrer
adb -s $Serial install -r -d $serviceApk | Out-Null
adb -s $Serial shell "am start -n org.bindx.runtime/.ui.MainActivity --es EXTRA_DEBUG_REFERRER '$referrer'"
Write-Host "BindX Service installed and launched with seeded Recipe Wishlist."

if ($FastRestoreModels) {
    Start-Sleep -Seconds 2
    & (Join-Path $PSScriptRoot "manage_staging.ps1") -Action RestoreAll -Serial $Serial
    Write-Host "Fast-restored staged models and triggered rescan for wishlist auto-clear."
}
