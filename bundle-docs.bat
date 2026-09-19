@echo off
setlocal enabledelayedexpansion

echo ============================================================
echo   BindX Documentation Bundler for Gemini / LLM Ingestion
echo ============================================================
echo.

:: Detect Python executable
where python >nul 2>nul
if %ERRORLEVEL% equ 0 (
    set "PY_CMD=python"
    goto :found_python
)

where py >nul 2>nul
if %ERRORLEVEL% equ 0 (
    set "PY_CMD=py"
    goto :found_python
)

echo [ERROR] Python 3 was not found on your system PATH.
echo Please ensure Python is installed and accessible from command line.
echo.
pause
exit /b 1

:found_python
set "SCRIPT_DIR=%~dp0"
set "OUT_FILE=%~1"

if "%OUT_FILE%"=="" (
    set "OUT_FILE=%SCRIPT_DIR%BINDX_ALL_DOCS.md"
)

echo [INFO] Generating consolidated documentation bundle...
echo [INFO] Target output: "%OUT_FILE%"
echo.

"%PY_CMD%" "%SCRIPT_DIR%scripts\bundle_docs.py" "%OUT_FILE%"

if %ERRORLEVEL% equ 0 (
    echo ============================================================
    echo [SUCCESS] Documentation bundle created:
    echo   "%OUT_FILE%"
    echo.
    echo You can now upload this single file directly to Gemini!
    echo ============================================================
) else (
    echo ============================================================
    echo [ERROR] Documentation bundling failed with exit code %ERRORLEVEL%.
    echo ============================================================
)

endlocal
