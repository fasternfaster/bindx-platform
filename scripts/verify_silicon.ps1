<#
.SYNOPSIS
    Fast (< 30s) QDC / Android silicon recon script for Qualcomm Hexagon HTP & QNN verification.

.DESCRIPTION
    Queries SoC properties, RAM, FastRPC kernel nodes, vendor QNN/DSP libraries,
    Hugging Face outbound Wi-Fi reachability, and runs QAIRT `qnn-platform-validator`
    against the HTP backend over ADB. Saves a timestamped report and cleans up /data/local/tmp/qnn_recon.

.EXAMPLE
    .\scripts\verify_silicon.ps1
    .\scripts\verify_silicon.ps1 -Serial f3b4a4c5 -QairtRoot "C:\qairt\2.52.1.261105"
#>
param(
    [string]$Serial = "",
    [string]$QairtRoot = "C:\qairt\2.52.1.261105",
    [string]$OutDir = "scratch\qdc_recon"
)

$ErrorActionPreference = "Continue"

function Invoke-Adb {
    param([string[]]$AdbArgs)
    if ($Serial) {
        & adb -s $Serial @AdbArgs
    } else {
        & adb @AdbArgs
    }
}

$socModel = (Invoke-Adb @("shell", "getprop", "ro.soc.model") | Out-String).Trim()
if (-not $socModel) { $socModel = "unknown_soc" }
$stamp = Get-Date -Format "yyyyMMdd_HHmmss"

if (-not (Test-Path $OutDir)) {
    New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
}
$reportPath = Join-Path $OutDir "recon_${socModel}_${stamp}.txt"

$lines = [System.Collections.Generic.List[string]]::new()
function Log-Line {
    param([string]$Text = "")
    [Console]::Out.WriteLine($Text)
    $lines.Add($Text)
}

Log-Line "=========================================================="
Log-Line "  BindX QDC Silicon Recon - $stamp"
Log-Line "=========================================================="

Log-Line ""
Log-Line "--- Device & SoC Properties ---"
$props = @(
    "ro.soc.manufacturer",
    "ro.soc.model",
    "ro.board.platform",
    "ro.hardware",
    "ro.product.model",
    "ro.build.version.release",
    "ro.build.version.sdk",
    "ro.build.fingerprint"
)
foreach ($p in $props) {
    $val = (Invoke-Adb @("shell", "getprop", $p) | Out-String).Trim()
    Log-Line ("{0,-26}: {1}" -f $p, $val)
}

Log-Line ""
Log-Line "--- Memory (/proc/meminfo) ---"
(Invoke-Adb @("shell", "head -n 5 /proc/meminfo") | Out-String).TrimEnd() | ForEach-Object { Log-Line $_ }

Log-Line ""
Log-Line "--- Kernel Acceleration Nodes ---"
$nodes = @(
    "/dev/*dsprpc*",
    "/dev/fastrpc*",
    "/dev/kgsl-3d0"
)
foreach ($n in $nodes) {
    $res = (Invoke-Adb @("shell", "ls -la $n 2>/dev/null") | Out-String).Trim()
    if ($res) {
        Log-Line "FOUND ($n):"
        $res -split "`r?`n" | ForEach-Object { Log-Line "  $_" }
    } else {
        Log-Line "NOT FOUND: $n"
    }
}

Log-Line ""
Log-Line "--- Vendor QNN / FastRPC Libraries ---"
$vendorCmd = "ls -la /vendor/lib64/libQnn* 2>/dev/null; ls -la /vendor/lib64/rfs/dsp/snap/ 2>/dev/null | head -n 20; ls -la /vendor/lib64/rfsa/adsp/ 2>/dev/null | head -n 20; ls -la /vendor/dsp/cdsp/ 2>/dev/null | head -n 20; grep -E 'OpenCL|qnn|vulkan|cdsprpc' /vendor/etc/public.libraries.txt 2>/dev/null"
(Invoke-Adb @("shell", $vendorCmd) | Out-String).TrimEnd() | ForEach-Object { Log-Line $_ }

Log-Line ""
Log-Line "--- Outbound Internet / Hugging Face Check ---"
$hfCheck = (Invoke-Adb @("shell", "curl -sI --max-time 5 https://huggingface.co 2>&1 | head -n 5") | Out-String).Trim()
if ($hfCheck) {
    Log-Line $hfCheck
} else {
    Log-Line "(curl unavailable or timed out)"
}

Log-Line ""
Log-Line "--- QAIRT qnn-platform-validator (HTP) ---"
$validatorBin = Join-Path $QairtRoot "bin\aarch64-android\qnn-platform-validator"
$androidLibDir = Join-Path $QairtRoot "lib\aarch64-android"

if (Test-Path $validatorBin) {
    $remoteDir = "/data/local/tmp/qnn_recon"
    Invoke-Adb @("shell", "rm -rf $remoteDir && mkdir -p $remoteDir") | Out-Null
    Invoke-Adb @("push", $validatorBin, "$remoteDir/") | Out-Null

    $htpVersions = switch -Regex ($socModel.ToUpper()) {
        "SM8750" { @(@{ ver = "79"; dir = "hexagon-v79" }) }
        "SM8850" { @(@{ ver = "81"; dir = "hexagon-v81" }) }
        "SM8975" { @(@{ ver = "85"; dir = "hexagon-v85" }) }
        default  {
            @(
                @{ ver = "79"; dir = "hexagon-v79" },
                @{ ver = "81"; dir = "hexagon-v81" },
                @{ ver = "85"; dir = "hexagon-v85" }
            )
        }
    }

    $runtimeLibs = [System.Collections.Generic.List[string]]@(
        (Join-Path $androidLibDir "libQnnHtp.so"),
        (Join-Path $androidLibDir "libQnnSystem.so")
    )
    foreach ($h in $htpVersions) {
        $runtimeLibs.Add((Join-Path $androidLibDir "libQnnHtpV$($h.ver)Stub.so"))
        $runtimeLibs.Add((Join-Path $QairtRoot "lib\$($h.dir)\unsigned\libQnnHtpV$($h.ver)Skel.so"))
    }

    foreach ($lib in $runtimeLibs) {
        if (Test-Path $lib) {
            Invoke-Adb @("push", $lib, "$remoteDir/") | Out-Null
        }
    }

    $valCmd = "chmod +x $remoteDir/qnn-platform-validator && " +
              "LD_LIBRARY_PATH=${remoteDir}:/vendor/lib64:/system/lib64 " +
              "ADSP_LIBRARY_PATH='${remoteDir};/vendor/lib64/rfs/dsp/snap;/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp' " +
              "timeout 30 $remoteDir/qnn-platform-validator --backend dsp --coreVersion --libVersion --testBackend 2>&1"
    $valOut = (Invoke-Adb @("shell", $valCmd) | Out-String).TrimEnd()
    Log-Line $valOut

    Invoke-Adb @("shell", "rm -rf $remoteDir") | Out-Null
} else {
    Log-Line "SKIPPED: qnn-platform-validator not found at $validatorBin"
}

$lines | Set-Content -Path $reportPath -Encoding UTF8
Log-Line ""
Log-Line "Saved recon report: $reportPath"
