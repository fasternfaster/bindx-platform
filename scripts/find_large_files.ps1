<#
.SYNOPSIS
    Lists oversized first-party source files for refactor hygiene.
.DESCRIPTION
    Recursively scans first-party Kotlin, Java, and native source files while
    skipping build output, generated code, submodules, and vendored trees that
    are excluded by Spotless. Results are sorted by line count descending.
.PARAMETER Threshold
    Minimum number of lines to report. Defaults to 800.
.PARAMETER OutFile
    Optional .md or .txt path for a copy of the report. The parent directory is
    created when needed.
.PARAMETER Root
    Repository root to scan. Defaults to the repository containing this script.

Usage: .\scripts\find_large_files.ps1 [-Threshold 800] [-OutFile scripts\out\large-files.md]
#>
[CmdletBinding()]
param(
    [ValidateRange(1, [int]::MaxValue)]
    [int]$Threshold = 800,
    [string]$OutFile = "",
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

# Keep this list aligned with build.gradle.kts Spotless targetExclude entries.
$ExcludedDirectoryNames = @(
    ".git",
    ".gradle",
    ".kotlin",
    ".cxx",
    "archive",
    "build",
    "external",
    "generated",
    "third_party",
    "third-party",
    "vendor",
    "vendored",
    "qnn",
    "sherpa",
    "sherpa-onnx",
    "whisper.cpp",
    "llama.cpp",
    "stable-diffusion.cpp",
    "vulkan_include",
    "node_modules"
)

$SourceExtensions = @(
    ".kt",
    ".java",
    ".c",
    ".cc",
    ".cpp",
    ".cxx",
    ".h",
    ".hh",
    ".hpp",
    ".hxx"
)

function Get-SourceFiles {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Directory
    )

    foreach ($Entry in @(Get-ChildItem -LiteralPath $Directory -Force -ErrorAction Stop)) {
        if ($Entry.PSIsContainer) {
            if ($ExcludedDirectoryNames -notcontains $Entry.Name) {
                foreach ($Child in @(Get-SourceFiles -Directory $Entry.FullName)) {
                    $Child
                }
            }
            continue
        }

        if ($SourceExtensions -contains $Entry.Extension.ToLowerInvariant()) {
            $Entry
        }
    }
}

$RootPath = (Resolve-Path -LiteralPath $Root -ErrorAction Stop).Path.TrimEnd([char]'\', [char]'/')
$Rows = @()

foreach ($File in @(Get-SourceFiles -Directory $RootPath)) {
    try {
        $LineCount = @(Get-Content -LiteralPath $File.FullName -ErrorAction Stop).Count
    }
    catch {
        Write-Warning ("Skipping unreadable source file '{0}': {1}" -f $File.FullName, $_.Exception.Message)
        continue
    }

    if ($LineCount -lt $Threshold) {
        continue
    }

    $RelativePath = $File.FullName.Substring($RootPath.Length).TrimStart([char]'\', [char]'/') -replace '\\', '/'
    $Rows += [PSCustomObject]@{
        Lines = $LineCount
        Path  = $RelativePath
    }
}

$Rows = @($Rows | Sort-Object -Property @{Expression = "Lines"; Descending = $true}, @{Expression = "Path"; Descending = $false})

$ConsoleLines = @(
    ("Large files (threshold: {0} lines)" -f $Threshold),
    ("Root: {0}" -f $RootPath),
    ""
)
if ($Rows.Count -eq 0) {
    $ConsoleLines += "No matching files found."
}
else {
    $ConsoleLines += ("{0,8}  {1}" -f "Lines", "Path")
    $ConsoleLines += ("{0,8}  {1}" -f ("-" * 8), ("-" * 4))
    foreach ($Row in $Rows) {
        $ConsoleLines += ("{0,8}  {1}" -f $Row.Lines, $Row.Path)
    }
}

Write-Output ($ConsoleLines -join [Environment]::NewLine)

if (-not [string]::IsNullOrWhiteSpace($OutFile)) {
    $OutParent = Split-Path -Parent -Path $OutFile
    if ([string]::IsNullOrWhiteSpace($OutParent)) {
        $OutParent = "."
    }
    if (-not (Test-Path -LiteralPath $OutParent)) {
        New-Item -ItemType Directory -Path $OutParent -Force | Out-Null
    }

    if ([IO.Path]::GetExtension($OutFile).ToLowerInvariant() -eq ".md") {
        $ReportLines = @(
            "# Large-file inventory",
            "",
            ("Threshold: **{0} lines**" -f $Threshold),
            ('Root: `{0}`' -f $RootPath),
            "",
            "| Lines | Path |",
            "| ---: | --- |"
        )
        foreach ($Row in $Rows) {
            $ReportLines += ('| {0} | `{1}` |' -f $Row.Lines, $Row.Path)
        }
    }
    else {
        $ReportLines = $ConsoleLines
    }

    $outPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutFile)
    $utf8NoBom = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText($outPath, ($ReportLines -join [Environment]::NewLine) + [Environment]::NewLine, $utf8NoBom)
}