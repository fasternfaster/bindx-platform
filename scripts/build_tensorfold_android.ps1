<#
.SYNOPSIS
    Cross-compiles libtensorfold_vulkan.so (arm64-v8a, Android API 28, 16 KB page-aligned)
    from ThinkOffApp/TensorFold (branch android-0.6, Apache-2.0) and places it into
    engine-tensorfold/src/main/jniLibs/arm64-v8a/.
#>
param(
    [string]$TensorFoldSrc = "c:\Users\levst\source\repos\tensorfold-src",
    [string]$ZigExe = "C:\Users\levst\tools\zig-0.17.0\zig.exe",
    [string]$NdkHome = "C:\Users\levst\AppData\Local\Android\Sdk\ndk\27.0.12077973",
    [string]$OutDir = "c:\Users\levst\source\repos\bindx-platform\engine-tensorfold\src\main\jniLibs\arm64-v8a",
    [string]$WorkDir = "$env:TEMP\bindx-tensorfold-build"
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path $TensorFoldSrc)) { throw "TensorFold source not found at $TensorFoldSrc" }
if (-not (Test-Path $ZigExe)) { throw "Zig 0.17.0 not found at $ZigExe" }
if (-not (Test-Path $NdkHome)) { throw "Android NDK not found at $NdkHome" }

$HostTag = "windows-x86_64"
$Tool = Join-Path $NdkHome "toolchains\llvm\prebuilt\$HostTag"
$Sysroot = Join-Path $Tool "sysroot"
$Glslc = Join-Path $NdkHome "shader-tools\$HostTag\glslc.exe"
$ClangExe = Join-Path $Tool "bin\clang.exe"
$ClangTarget = "--target=aarch64-linux-android28"
$Lib28 = Join-Path $Sysroot "usr\lib\aarch64-linux-android\28"

if (-not (Test-Path $Glslc)) { throw "glslc not found at $Glslc" }
if (-not (Test-Path $ClangExe)) { throw "clang.exe not found at $ClangExe" }

New-Item -ItemType Directory -Force -Path $WorkDir | Out-Null
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

# 1. Compile Vulkan compute shaders to SPIR-V (embedded by Zig @embedFile)
$ShaderDir = Join-Path $TensorFoldSrc "vulkan_m1\shaders"
$SpvDir = Join-Path $ShaderDir "spv"
New-Item -ItemType Directory -Force -Path $SpvDir | Out-Null

Get-ChildItem -Path $ShaderDir -Filter "*.comp" | ForEach-Object {
    $spv = Join-Path $SpvDir ($_.BaseName + ".spv")
    # Dense engine shaders (dn_*) must be compiled without glslc -O (upstream toolchain.sh rule)
    if ($_.BaseName -like "dn_*") {
        & $Glslc "--target-env=vulkan1.2" $_.FullName "-o" $spv
    } else {
        & $Glslc "--target-env=vulkan1.2" "-O" $_.FullName "-o" $spv
    }
    if ($LASTEXITCODE -ne 0) { throw "glslc failed on $($_.Name)" }
}

# 2. Write Bionic libc28.txt for Zig
$SysInc = ($Sysroot -replace "\\", "/") + "/usr/include"
$ArchInc = "$SysInc/aarch64-linux-android"
$CrtDir = ($Lib28 -replace "\\", "/")
$LibcFile = Join-Path $WorkDir "libc28.txt"
$libcContent = @"
include_dir=$SysInc
sys_include_dir=$ArchInc
crt_dir=$CrtDir
msvc_lib_dir=
kernel32_lib_dir=
gcc_dir=
darwin_sdk_dir=
cc_dir=$CrtDir
"@
[System.IO.File]::WriteAllText($LibcFile, ($libcContent -replace "`r`n", "`n"), [System.Text.UTF8Encoding]::new($false))

# 3. Compile C runtime helpers (layer0 + HMX bridge)
$Layer0Obj = Join-Path $WorkDir "vk_layer0_pic.o"
$HmxObj = Join-Path $WorkDir "vk_hmx_bridge_pic.o"
& $ClangExe $ClangTarget "-O3" "-fPIC" "-c" (Join-Path $TensorFoldSrc "vulkan_m1\vk_layer0.c") "-o" $Layer0Obj
if ($LASTEXITCODE -ne 0) { throw "clang failed on vk_layer0.c" }
& $ClangExe $ClangTarget "-O3" "-fPIC" "-march=armv8.2-a+fp16" "-c" (Join-Path $TensorFoldSrc "vulkan_m1\vk_hmx_bridge.c") "-o" $HmxObj
if ($LASTEXITCODE -ne 0) { throw "clang failed on vk_hmx_bridge.c" }

# 4. Build libtensorfold_vulkan.so with Zig 0.17.0
$OutSo = Join-Path $OutDir "libtensorfold_vulkan.so"
$zigArgs = @(
    "build-lib", "-dynamic", "--name", "tensorfold_vulkan", "-O", "ReleaseFast",
    "-target", "aarch64-linux-android", "-mcpu", "baseline",
    "--libc", $LibcFile,
    "-I", ((Join-Path $TensorFoldSrc "vulkan_m1") -replace "\\", "/"),
    "-I", $SysInc,
    "-L", $CrtDir,
    "-lc",
    "$CrtDir/libvulkan.so", "$CrtDir/libm.so",
    $Layer0Obj, $HmxObj,
    "--dep", "qwen4", "--dep", "hybrid_ngram", "--dep", "tokenizer", "--dep", "template",
    "-Mroot=$TensorFoldSrc\vulkan_m1\vk_android_chat.zig",
    "--dep", "core", "--dep", "hybrid_ngram", "--dep", "sys",
    "-Mqwen4=$TensorFoldSrc\zig\qwen4_family.zig",
    "-Mhybrid_ngram=$TensorFoldSrc\zig\src\families\flashnext\ngram_geometry.zig",
    "--dep", "checkpoint_eos",
    "-Mtokenizer=$TensorFoldSrc\zig\src\core\tokenizer\tokenizer.zig",
    "-Mcheckpoint_eos=$TensorFoldSrc\zig\src\core\tokenizer\eos.zig",
    "--dep", "sys",
    "-Mtemplate=$TensorFoldSrc\zig\src\core\template\template.zig",
    "--dep", "bf16_round", "--dep", "sys", "--dep", "profile", "--dep", "save_guard", "--dep", "checkpoint_config",
    "-Mcore=$TensorFoldSrc\zig\src\core\root.zig",
    "-Mbf16_round=$TensorFoldSrc\zig\src\core\bf16_round.zig",
    "-Msys=$TensorFoldSrc\zig\src\platform\sys.zig",
    "-Mprofile=$TensorFoldSrc\zig\src\core\profile.zig",
    "-Msave_guard=$TensorFoldSrc\zig\src\core\save_guard.zig",
    "-Mcheckpoint_config=$TensorFoldSrc\zig\src\core\checkpoint_config.zig",
    "-z", "max-page-size=16384", "-z", "common-page-size=16384",
    "-femit-bin=$OutSo"
)

& $ZigExe @zigArgs
if ($LASTEXITCODE -ne 0) { throw "zig build-lib failed with exit code $LASTEXITCODE" }

Get-Item $OutSo | Select-Object FullName, @{N='SizeMB';E={[math]::Round($_.Length/1MB,2)}}
