param(
    [switch]$BuildOnly
)

$ErrorActionPreference = "Stop"

function Invoke-Checked([string]$Exe, [string[]]$CmdArgs) {
    & $Exe @CmdArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Command failed with exit code ${LASTEXITCODE}: $Exe $($CmdArgs -join ' ')"
    }
}

$Root       = (Split-Path -Parent $MyInvocation.MyCommand.Path).Replace('\', '/')
$HexSdk     = "C:/Qualcomm/Hexagon_SDK/6.7.0.1"
$HexTools   = "$HexSdk/tools/HEXAGON_Tools/21.0.04"
$Ndk        = "$HexSdk/tools/android-ndk-r27d"
$Cmake      = "$HexSdk/tools/cmake-3.28.3-windows-x86_64/bin/cmake.exe"
$Ninja      = (Get-Command ninja -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source)
if (-not $Ninja) {
    $Ninja = "C:/Users/levst/AppData/Local/Android/Sdk/cmake/3.22.1/bin/ninja.exe"
}
$Ninja      = $Ninja.Replace('\', '/')
$GgmlHtp    = ((Resolve-Path "$Root/../llama.cpp/ggml/src/ggml-hexagon/htp").Path).Replace('\', '/')

$DspBuild   = "$Root/build_dsp_v79"
$HostBuild  = "$Root/build_host_arm64"

$env:HEXAGON_SDK_ROOT   = $HexSdk
$env:HEXAGON_TOOLS_ROOT = $HexTools

Write-Host "=== [1/2] Building DSP skel liblfm3_htp_v79.so ===" -ForegroundColor Cyan
Invoke-Checked $Cmake @(
    "-S", "$Root/dsp",
    "-B", $DspBuild,
    "-G", "Ninja",
    "-DCMAKE_MAKE_PROGRAM=$Ninja",
    "-DCMAKE_TOOLCHAIN_FILE=$GgmlHtp/cmake-toolchain.cmake",
    "-DCMAKE_BUILD_TYPE=Release",
    "-DHEXAGON_SDK_ROOT=$HexSdk",
    "-DHEXAGON_TOOLS_ROOT=$HexTools",
    "-DDSP_VERSION=v79"
)
Invoke-Checked $Cmake @("--build", $DspBuild, "-j")

Write-Host "=== [2/2] Building Host arm64 lfm3_htp_bench ===" -ForegroundColor Cyan
Invoke-Checked $Cmake @(
    "-S", "$Root/bench",
    "-B", $HostBuild,
    "-G", "Ninja",
    "-DCMAKE_MAKE_PROGRAM=$Ninja",
    "-DCMAKE_TOOLCHAIN_FILE=$Ndk/build/cmake/android.toolchain.cmake",
    "-DANDROID_ABI=arm64-v8a",
    "-DANDROID_PLATFORM=android-31",
    "-DCMAKE_BUILD_TYPE=Release",
    "-DHEXAGON_SDK_ROOT=$HexSdk",
    "-DDSP_BUILD_DIR=$DspBuild"
)
Invoke-Checked $Cmake @("--build", $HostBuild, "-j")

if ($BuildOnly) {
    Write-Host "Build succeeded (BuildOnly)." -ForegroundColor Green
    exit 0
}

Write-Host "=== Pushing & Running Stage 0 Bench on SM_S938U ===" -ForegroundColor Cyan
Invoke-Checked adb @("shell", "mkdir -p /data/local/tmp/lfm3_htp")
Invoke-Checked adb @("push", "$DspBuild/liblfm3_htp_v79.so", "/data/local/tmp/lfm3_htp/")
Invoke-Checked adb @("push", "$HostBuild/lfm3_htp_bench",    "/data/local/tmp/lfm3_htp/")
Invoke-Checked adb @("shell", "chmod +x /data/local/tmp/lfm3_htp/lfm3_htp_bench")
Invoke-Checked adb @("shell", "ADSP_LIBRARY_PATH='/data/local/tmp/lfm3_htp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp' DSP_LIBRARY_PATH='/data/local/tmp/lfm3_htp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp' /data/local/tmp/lfm3_htp/lfm3_htp_bench")
