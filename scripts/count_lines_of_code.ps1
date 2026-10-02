<#
.SYNOPSIS
    Calculates total lines of code, characters, and estimated LLM tokens.
.DESCRIPTION
    Scans first-party source files using the Spotless exclusion rules,
    reporting line totals, raw character sizes, and token count estimates.
#>
[CmdletBinding()]
param(
    [string]$Root = ""
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($Root)) {
    $scriptDir = $PSScriptRoot
    if ([string]::IsNullOrWhiteSpace($scriptDir)) {
        $scriptDir = Split-Path -Parent -Path $MyInvocation.MyCommand.Path
    }
    $Root = Split-Path -Parent -Path $scriptDir
}

$ExcludedDirectoryNames = [System.Collections.Generic.HashSet[string]]::new(
    [string[]]@(
        ".git", ".gradle", ".kotlin", ".cxx", "archive", "build",
        "external", "generated", "third_party", "third-party", "vendor",
        "vendored", "qnn", "sherpa", "sherpa-onnx", "whisper.cpp",
        "llama.cpp", "stable-diffusion.cpp", "vulkan_include", "node_modules"
    ),
    [System.StringComparer]::OrdinalIgnoreCase
)

$SourceExtensions = [System.Collections.Generic.HashSet[string]]::new(
    [string[]]@(
        ".kt", ".java", ".c", ".cc", ".cpp", ".cxx", ".h", ".hh", ".hpp", ".hxx"
    ),
    [System.StringComparer]::OrdinalIgnoreCase
)

function Get-SourceFiles {
    param([string]$Directory)

    foreach ($Entry in [System.IO.Directory]::EnumerateFileSystemEntries($Directory)) {
        if ([System.IO.Directory]::Exists($Entry)) {
            $dirName = [System.IO.Path]::GetFileName($Entry)
            if (-not $ExcludedDirectoryNames.Contains($dirName)) {
                foreach ($Child in Get-SourceFiles -Directory $Entry) {
                    $Child
                }
            }
        }
        else {
            $ext = [System.IO.Path]::GetExtension($Entry)
            if ($SourceExtensions.Contains($ext)) {
                $Entry
            }
        }
    }
}

$RootPath = (Resolve-Path -LiteralPath $Root -ErrorAction Stop).Path.TrimEnd([char]'\', [char]'/')

Write-Host "Scanning repository under: $RootPath ..." -ForegroundColor Cyan

$TotalFiles = 0
$TotalLines = 0
$TotalChars = 0

$ByExtension = @{}

foreach ($FilePath in Get-SourceFiles -Directory $RootPath) {
    try {
        # Read raw content to compute accurate char count and line count without pipeline overhead
        $content = [System.IO.File]::ReadAllText($FilePath)
    }
    catch {
        Write-Warning ("Skipping unreadable file '{0}': {1}" -f $FilePath, $_.Exception.Message)
        continue
    }

    $ext = [System.IO.Path]::GetExtension($FilePath).ToLowerInvariant()
    $charCount = $content.Length
    
    # Fast newline count
    $lineCount = 0
    if ($charCount -gt 0) {
        $lineCount = 1
        for ($i = 0; $i -lt $charCount; $i++) {
            if ($content[$i] -eq "`n") { $lineCount++ }
        }
    }

    $TotalFiles++
    $TotalLines += $lineCount
    $TotalChars += $charCount

    if (-not $ByExtension.ContainsKey($ext)) {
        $ByExtension[$ext] = [PSCustomObject]@{ Files = 0; Lines = 0; Chars = 0 }
    }
    $ByExtension[$ext].Files++
    $ByExtension[$ext].Lines += $lineCount
    $ByExtension[$ext].Chars += $charCount
}

# Source code LLM tokenization heuristics:
# Optimistic: ~3.8 chars/token
# Realistic / BPE average for code: ~3.4 chars/token
# Conservative / High-symbol/comment: ~3.0 chars/token
$TokensOptimistic   = [math]::Round($TotalChars / 3.8)
$TokensRealistic    = [math]::Round($TotalChars / 3.4)
$TokensConservative = [math]::Round($TotalChars / 3.0)

Write-Host ""
Write-Host "=================== REPOSITORY SUMMARY ===================" -ForegroundColor Green
Write-Host ("Total Files Scanned : {0:N0}" -f $TotalFiles)
Write-Host ("Total Lines of Code : {0:N0}" -f $TotalLines)
Write-Host ("Total Characters    : {0:N0} ({1:N2} MB)" -f $TotalChars, ($TotalChars / 1MB))
Write-Host "---------------------------------------------------------"

Write-Host "Breakdown by Language Extension:" -ForegroundColor Yellow
"{0,-8} {1,8} {2,12} {3,14}" -f "Ext", "Files", "Lines", "Est. Tokens"
"{0,-8} {1,8} {2,12} {3,14}" -f "---", "-----", "-----", "-----------"
foreach ($extKey in ($ByExtension.Keys | Sort-Object)) {
    $item = $ByExtension[$extKey]
    $extTokens = [math]::Round($item.Chars / 3.4)
    "{0,-8} {1,8:N0} {2,12:N0} {3,14:N0}" -f $extKey, $item.Files, $item.Lines, $extTokens
}

Write-Host "---------------------------------------------------------"
Write-Host "Estimated Context Window Consumption:" -ForegroundColor Cyan
Write-Host ("  Best-case  (~3.8 char/tok): {0:N0} tokens" -f $TokensOptimistic)
Write-Host ("  Likely avg (~3.4 char/tok): {0:N0} tokens" -f $TokensRealistic)
Write-Host ("  Worst-case (~3.0 char/tok): {0:N0} tokens" -f $TokensConservative)
Write-Host "========================================================="