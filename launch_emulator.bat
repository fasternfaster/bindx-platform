@echo off
echo Starting Android Emulator (medium_phone) with 6 GB RAM...
start "" "%LOCALAPPDATA%\Android\Sdk\emulator\emulator.exe" -avd medium_phone

echo Waiting for device to register...
"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" wait-for-device

echo Waiting for Android boot completion...
:wait_boot
"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" shell getprop sys.boot_completed 2>nul | findstr "1" >nul
if errorlevel 1 (
    timeout /t 2 /nobreak >nul
    goto wait_boot
)

echo Device ready! Launching Spoke Chat...
"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" shell am start -n io.aihub.sample.chat/.MainActivity
echo Done! The emulator window is visible on your desktop.
