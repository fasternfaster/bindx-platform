<#
.SYNOPSIS
    Non-destructive staging, dynamic catalog/models listing, and Restore-All helper (AST-04.4).
#>
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet("CatalogList", "StageClean", "RestoreAll", "RestoreModel")]
    [string]$Action,
    [string]$Serial = "",
    [string]$ModelId = "",
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$CatalogPath = Join-Path $RepoRoot "bindx-ui\src\main\assets\catalog\model_catalog.json"
$ModelsDir = Join-Path $RepoRoot "models"
$DeviceModelsDir = "/sdcard/Documents/LLM Models"

function Resolve-AdbArgs {
    if ($Serial) { return @("-s", $Serial) }
    return @()
}

function Invoke-Adb {
    param([string[]]$CmdArgs)
    $all = (Resolve-AdbArgs) + $CmdArgs
    if ($DryRun) {
        Write-Host "[DRY-RUN] adb $($all -join ' ')"
        return
    }
    & adb @all
}

function Get-DynamicModels {
    $items = @()
    if (Test-Path $ModelsDir) {
        Get-ChildItem -Path $ModelsDir | Sort-Object Name | ForEach-Object {
            $items += [PSCustomObject]@{
                Source = if ($_.PSIsContainer) { "repo/dir" } else { "repo/file" }
                Id     = $_.Name
                Path   = $_.FullName
                Title  = $_.Name
            }
        }
    }
    if (Test-Path $CatalogPath) {
        $json = Get-Content -Raw -Encoding UTF8 $CatalogPath | ConvertFrom-Json
        $catalogList = if ($json -is [System.Array]) { $json } elseif ($json.models) { $json.models } else { @() }
        foreach ($entry in $catalogList) {
            if ($entry.id) {
                $items += [PSCustomObject]@{
                    Source = "catalog"
                    Id     = $entry.id
                    Path   = $entry.hf_repo
                    Title  = if ($entry.display_name) { "$($entry.display_name) [$($entry.modality)]" } else { $entry.id }
                }
            }
        }
    }
    return $items
}

switch ($Action) {
    "CatalogList" {
        $models = Get-DynamicModels
        Write-Host "=== Dynamic Models ($($models.Count) entries from models/ + model_catalog.json) ==="
        for ($i = 0; $i -lt $models.Count; $i++) {
            $m = $models[$i]
            Write-Host (" [{0,2}] ({1}) {2} -> {3}" -f ($i + 1), $m.Source, $m.Id, $m.Title)
        }
        if ($DryRun) { exit 0 }
        $pick = Read-Host "Enter number of a repo/dir or repo/file entry to push to $DeviceModelsDir (or Enter to cancel)"
        if ($pick -match '^\d+$') {
            $idx = [int]$pick - 1
            if ($idx -ge 0 -and $idx -lt $models.Count) {
                $chosen = $models[$idx]
                if ($chosen.Source -like "repo/*") {
                    Invoke-Adb @("shell", "mkdir -p '$DeviceModelsDir'")
                    Invoke-Adb @("push", $chosen.Path, "$DeviceModelsDir/")
                    Invoke-Adb @("shell", "am broadcast -a org.bindx.runtime.ACTION_RESCAN_MODELS -n org.bindx.runtime/.service.TestControlReceiver")
                    Write-Host "Pushed $($chosen.Id) and triggered rescan."
                } else {
                    Write-Host "Catalog entry '$($chosen.Id)' is hosted at '$($chosen.Path)' (download via Model Manager)."
                }
            }
        }
    }

    "StageClean" {
        Write-Host "Non-destructively hiding on-device models (.ignore) and uninstalling ecosystem apps..."
        Invoke-Adb @("shell", "am broadcast -a org.bindx.runtime.ACTION_FAST_WIPE_MODELS -n org.bindx.runtime/.service.TestControlReceiver")
        Invoke-Adb @("shell", "for f in '$DeviceModelsDir'/*; do [ -e `"`$f`" ] || continue; case `"`$f`" in *.ignore) ;; *) mv `"`$f`" `"`$f.ignore`";; esac; done")
        foreach ($pkg in @("org.bindx.runtime", "org.bindx.manager", "org.bindx.chat", "org.bindx.notes")) {
            Invoke-Adb @("uninstall", $pkg)
        }
        Write-Host "Clean onboarding stage ready (existing model weights preserved as *.ignore)."
    }

    "RestoreAll" {
        Write-Host "Restoring ecosystem apps and unhiding all *.ignore models..."
        Invoke-Adb @("shell", "for f in '$DeviceModelsDir'/*.ignore; do [ -e `"`$f`" ] || continue; mv `"`$f`" `"`${f%.ignore}`"; done")
        $apks = @(
            (Join-Path $RepoRoot "bindx-service\build\outputs\apk\debug\bindx-service-debug.apk"),
            (Join-Path $RepoRoot "bindx-ui\build\outputs\apk\debug\bindx-ui-debug.apk"),
            (Join-Path $RepoRoot "apps\spoke-chat\build\outputs\apk\debug\spoke-chat-debug.apk"),
            (Join-Path $RepoRoot "apps\smart-notes\build\outputs\apk\debug\smart-notes-debug.apk")
        )
        foreach ($apk in $apks) {
            if (Test-Path $apk) {
                Invoke-Adb @("install", "-r", "-d", $apk)
            }
        }
        Invoke-Adb @("shell", "appops set org.bindx.runtime MANAGE_EXTERNAL_STORAGE allow")
        Invoke-Adb @("shell", "am broadcast -a org.bindx.runtime.ACTION_CONFIGURE_FOLDER -n org.bindx.runtime/.service.TestControlReceiver --es folder_uri 'file:///sdcard/Documents/LLM Models'")
        Invoke-Adb @("shell", "am broadcast -a org.bindx.runtime.ACTION_RESTORE_MODELS -n org.bindx.runtime/.service.TestControlReceiver")
        Invoke-Adb @("shell", "am broadcast -a org.bindx.runtime.ACTION_RESCAN_MODELS -n org.bindx.runtime/.service.TestControlReceiver")
        Write-Host "Restore All complete!"
    }

    "RestoreModel" {
        if (-not $ModelId) { throw "-ModelId is required for RestoreModel." }
        Write-Host "Fast-restoring model matching '$ModelId' from *.ignore..."
        Invoke-Adb @("shell", "for f in '$DeviceModelsDir'/*'$ModelId'*.ignore; do [ -e `"`$f`" ] || continue; mv `"`$f`" `"`${f%.ignore}`"; done")
        Invoke-Adb @("shell", "am broadcast -a org.bindx.runtime.ACTION_RESTORE_MODELS -n org.bindx.runtime/.service.TestControlReceiver")
        Invoke-Adb @("shell", "am broadcast -a org.bindx.runtime.ACTION_RESCAN_MODELS -n org.bindx.runtime/.service.TestControlReceiver")
        Write-Host "Simulated install / fast restore complete for '$ModelId'."
    }
}
