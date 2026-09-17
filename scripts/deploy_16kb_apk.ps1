# ==============================================================================
# BindX - 16KB Page Alignment Build, Verify & Deploy Script
# ==============================================================================
# Android 15+ devices (such as Samsung Galaxy S25 Ultra running One UI 7) require
# native .so binaries to have PT_LOAD segments aligned to 16KB (0x4000) and
# uncompressed zip data offsets aligned to 16384 bytes.
#
# Usage:
#   .\scripts\deploy_16kb_apk.ps1                          # Builds, verifies, and installs on detected device
#   .\scripts\deploy_16kb_apk.ps1 -DeviceId "100.90.133.113:34991"  # Target specific device
#   .\scripts\deploy_16kb_apk.ps1 -SkipBuild              # Skip Gradle assemble, only verify & push
#   .\scripts\deploy_16kb_apk.ps1 -VerifyOnly             # Only check 16KB alignment of existing APK
#   .\scripts\deploy_16kb_apk.ps1 -InstallSpoke           # Also install sample-spoke-chat APK
# ==============================================================================

param(
    [string]$DeviceId = "",
    [switch]$SkipBuild,
    [switch]$VerifyOnly,
    [switch]$InstallSpoke,
    [switch]$LaunchApp
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $RepoRoot

Write-Host "=================================================================" -ForegroundColor Cyan
Write-Host "       BindX: 16KB Page-Size Compatibility Deployer" -ForegroundColor Cyan
Write-Host "=================================================================" -ForegroundColor Cyan

# 1. Device Selection
if (-not $VerifyOnly) {
    if ([string]::IsNullOrWhiteSpace($DeviceId)) {
        Write-Host "`n[1/4] Detecting connected ADB devices..." -ForegroundColor Yellow
        $rawDevices = & adb devices | Select-String -Pattern "^\s*([^\s]+)\s+device\s*$"
        if (-not $rawDevices) {
            Write-Error "No connected ADB devices found! Ensure USB/Wi-Fi debugging is active."
        }
        $deviceList = @()
        foreach ($match in $rawDevices) {
            if ($match.Line -match "^\s*([^\s]+)\s+device") {
                $deviceList += $Matches[1]
            }
        }

        # Prioritize physical device over emulator
        $targetDevice = $deviceList | Where-Object { $_ -notlike "emulator-*" } | Select-Object -First 1
        if (-not $targetDevice) {
            $targetDevice = $deviceList[0]
        }
        $DeviceId = $targetDevice
    }
    Write-Host "Target Device: $DeviceId" -ForegroundColor Green
}

# 2. Build APKs
$DaemonApkPath = Join-Path $RepoRoot "bindx-service\build\outputs\apk\debug\bindx-service-debug.apk"
$SpokeApkPath = Join-Path $RepoRoot "samples\sample-spoke-chat\build\outputs\apk\debug\sample-spoke-chat-debug.apk"

if (-not $SkipBuild -and -not $VerifyOnly) {
    Write-Host "`n[2/4] Compiling 16KB-compatible APKs with Gradle..." -ForegroundColor Yellow
    $gradleTasks = @(":bindx-service:assembleDebug")
    if ($InstallSpoke) {
        $gradleTasks += ":samples:sample-spoke-chat:assembleDebug"
    }
    $buildCmd = ".\gradlew.bat " + ($gradleTasks -join " ")
    Write-Host "Running: $buildCmd" -ForegroundColor DarkGray
    & .\gradlew.bat $gradleTasks
    if ($LASTEXITCODE -ne 0) {
        Write-Error "Gradle build failed with exit code $LASTEXITCODE"
    }
    Write-Host "Build complete: $DaemonApkPath" -ForegroundColor Green
} else {
    Write-Host "`n[2/4] Skipping build step (using existing APK artifacts)..." -ForegroundColor Yellow
}

if (-not (Test-Path $DaemonApkPath)) {
    Write-Error "APK not found at $DaemonApkPath. Run without -SkipBuild to compile it."
}

# 3. Verify 16KB Alignment (ELF PT_LOAD and Zip Offsets)
Write-Host "`n[3/4] Verifying 16KB (0x4000) Page Alignment in APK..." -ForegroundColor Yellow

$pythonVerifyScript = @"
import zipfile, struct, sys

apk_path = sys.argv[1]
all_pass = True
print(f'Inspecting: {apk_path}')
print('-' * 70)
print(f'{"Binary":<42} | {"Zip Align":<11} | {"PT_LOAD Max Align"}')
print('-' * 70)

with zipfile.ZipFile(apk_path, 'r') as z:
    for info in z.infolist():
        if info.filename.endswith('.so') and 'arm64-v8a' in info.filename:
            data = z.read(info.filename)
            e_phoff = struct.unpack('<Q', data[32:40])[0]
            e_phentsize = struct.unpack('<H', data[54:56])[0]
            e_phnum = struct.unpack('<H', data[56:58])[0]
            
            header_offset = info.header_offset
            with open(apk_path, 'rb') as f:
                f.seek(header_offset)
                local_hdr = f.read(30)
                nlen, elen = struct.unpack('<HH', local_hdr[26:30])
                data_offset = header_offset + 30 + nlen + elen
                
            zip_aligned = (data_offset % 16384 == 0)
            
            max_align = 0
            for i in range(e_phnum):
                ph = data[e_phoff + i * e_phentsize : e_phoff + (i + 1) * e_phentsize]
                p_type = struct.unpack('<I', ph[0:4])[0]
                if p_type == 1:
                    p_align = struct.unpack('<Q', ph[48:56])[0]
                    if p_align > max_align:
                        max_align = p_align
            
            elf_aligned = (max_align >= 16384)
            if not (zip_aligned and elf_aligned):
                all_pass = False
            
            status = 'OK (16KB)' if (zip_aligned and elf_aligned) else 'FAIL (4KB)'
            short_name = info.filename.replace('lib/arm64-v8a/', '')
            print(f'{short_name:<42} | {str(zip_aligned):<11} | {hex(max_align)} [{status}]')

print('-' * 70)
if not all_pass:
    print('ERROR: One or more native libraries are NOT 16KB compatible!')
    sys.exit(1)
else:
    print('SUCCESS: All arm64-v8a binaries are 16KB (0x4000) page-aligned.')
    sys.exit(0)
"@

$pyTemp = Join-Path $env:TEMP "verify_16kb_apk.py"
[System.IO.File]::WriteAllText($pyTemp, $pythonVerifyScript)
try {
    & python $pyTemp $DaemonApkPath
    if ($LASTEXITCODE -ne 0) {
        Write-Error "16KB compatibility verification failed on $DaemonApkPath"
    }
} finally {
    if (Test-Path $pyTemp) { Remove-Item $pyTemp -Force }
}

if ($VerifyOnly) {
    Write-Host "`n[Done] Verification complete." -ForegroundColor Cyan
    exit 0
}

# 4. Install onto Device
Write-Host "`n[4/4] Installing 16KB APK onto device $DeviceId..." -ForegroundColor Yellow
$installOutput = & adb -s $DeviceId install -r $DaemonApkPath
Write-Host $installOutput -ForegroundColor Green
$installText = $installOutput -join " "
if ($installText -notmatch "Success") {
    Write-Error "Failed to install $DaemonApkPath on ${DeviceId}: $installText"
}

if ($InstallSpoke -and (Test-Path $SpokeApkPath)) {
    Write-Host "Installing Spoke Chat APK onto device $DeviceId..." -ForegroundColor Yellow
    $spokeOutput = & adb -s $DeviceId install -r $SpokeApkPath
    Write-Host $spokeOutput -ForegroundColor Green
}

# 5. Launch app / service if requested
if ($LaunchApp) {
    Write-Host "`nLaunching BindX on device $DeviceId..." -ForegroundColor Yellow
    & adb -s $DeviceId shell am start -n org.bindx.runtime/.ui.MainActivity
}

Write-Host "`n=================================================================" -ForegroundColor Cyan
Write-Host "Deployment SUCCESSFUL! APK is running with 16KB page alignment." -ForegroundColor Cyan
Write-Host "=================================================================" -ForegroundColor Cyan
