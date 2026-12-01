@echo off
setlocal enabledelayedexpansion

set "JAVA_HOME=C:\Program Files\Microsoft\jdk-17.0.20.101-hotspot"
if not defined ANDROID_HOME set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
set "ADB=%ANDROID_HOME%\platform-tools\adb.exe"
set "EMULATOR=%ANDROID_HOME%\emulator\emulator.exe"
set "PATH=%JAVA_HOME%\bin;%ANDROID_HOME%\platform-tools;%PATH%"

call :set_variant debug

set "PKG_HUB=org.bindx.runtime"
set "PKG_MANAGER=org.bindx.manager"
set "PKG_CHAT=org.bindx.chat"
set "PKG_NOTES=org.bindx.notes"
set "PKG_SAMPLE_CHAT=org.bindx.sample.chat"
set "PKG_SAMPLE_TTS=org.bindx.sample.tts"
set "PKG_SAMPLE_STT=org.bindx.sample.stt"
set "PKG_SAMPLE_IMAGE=org.bindx.sample.image"

cd /d "%~dp0"

if not "%~1"=="" goto %~1

call :init_device

:menu
cls
set "choice="
call :check_mock_listener
echo ======================================================================
echo       BINDX PLATFORM: TEST PROFILES ^& MISSING COMPONENT RUNNER
echo ======================================================================
if defined TARGET_DEVICE echo  ACTIVE TARGET DEVICE: [!TARGET_DEVICE!] [!TARGET_DESC!]
if not defined TARGET_DEVICE echo  ACTIVE TARGET DEVICE: [None Selected / Default Emulator]
echo  ACTIVE BUILD VARIANT: [!BUILD_VARIANT_UPPER!]
if "!MOCK_LISTENER_RUNNING!"=="1" echo  MOCK PLAY STORE LISTENER: [RUNNING]
if not "!MOCK_LISTENER_RUNNING!"=="1" echo  MOCK PLAY STORE LISTENER: [STOPPED]
echo.
echo  [0] Switch / Connect Target Device (Physical USB / Wi-Fi / Emulator)
echo  [V] Switch Build Variant (Debug / Release)
echo ======================================================================
echo.
echo --- TEST PROFILES (Simulate Missing Components) ---
echo  [1] PROFILE A: Spoke App ONLY (Missing BindX ^& BindX Manager)
echo      -^> Tests first-run user experience: missing engine banner, install prompt
echo.
echo  [2] PROFILE B: Spoke App + BindX ONLY (Missing BindX Manager)
echo      -^> Tests standalone local zero-internet mode with manual SAF storage
echo.
echo  [3] PROFILE C: BindX + BindX Manager ONLY (Missing Spoke App)
echo      -^> Tests daemon administration, model downloads, and keystore vault
echo.
echo  [4] PROFILE D: Full Ecosystem (Install All 4 Apps)
echo      -^> Complete end-to-end integration: Local LLM, Cloud Fallback, Notes
echo.
echo --- SELECTIVE MANAGEMENT ---
echo  [5] Custom Install: Pick specific app(s) to install
echo  [6] Simulate Uninstall: Remove specific app from device
echo  [7] Wipe All: Cleanly remove all 4 apps from device
echo  [8] Manage Models Storage: Fast Wipe [.ignore], Restore, or Hard Delete
echo  [20] Onboarding Clean Stage: Uninstall Apps + Hide Models [.ignore]
echo  [21] Restore All: Reinstall Apps + Unhide Models [.ignore] + Rescan
echo.
echo --- APP LAUNCHERS ---
echo  [9] Launch Spoke Chat
echo  [10] Launch Smart Notes
echo  [11] Launch BindX Dashboard
echo  [12] Launch BindX Manager
echo.
echo --- UTILITIES ---
echo  [13] Run Smoke Unit Tests
echo  [14] Rebuild All APKs [!BUILD_VARIANT_UPPER!]
echo  [15] Push Local Models to Target Device (GGUF LLM / Piper TTS / Whisper STT)
echo  [16] Download ^& Push Mobile Starter Pack (1-Click curl + adb)
echo  [17] Reset App Authorizations (Test Spoke Consent Sheet Flow)
echo  [18] Restart / Unfreeze Emulator (Kill Stale Processes ^& Fresh Boot)
echo  [22] Start / Stop Mock Play Store Listener (Auto-install APKs on Install tap)
echo  [23] Install All 4 Sample Apps (bindx-open: Chat / TTS / STT / Image)
echo  [24] Rebuild Sample Apps (bindx-open) [!BUILD_VARIANT_UPPER!]
echo  [19] Exit
echo.
set /p choice="Select an option (0-24, V): "

if /i "%choice%"=="v" goto toggle_variant

if "%choice%"=="0" goto select_device
if "%choice%"=="1" goto profile_a
if "%choice%"=="2" goto profile_b
if "%choice%"=="3" goto profile_c
if "%choice%"=="4" goto profile_d
if "%choice%"=="5" goto custom_install
if "%choice%"=="6" goto selective_uninstall
if "%choice%"=="7" goto wipe_all
if "%choice%"=="8" goto clear_models
if "%choice%"=="9" goto launch_chat
if "%choice%"=="10" goto launch_notes
if "%choice%"=="11" goto launch_hub
if "%choice%"=="12" goto launch_manager
if "%choice%"=="13" goto run_tests
if "%choice%"=="14" goto rebuild
if "%choice%"=="15" goto push_model
if "%choice%"=="16" goto download_starter_pack
if "%choice%"=="17" goto reset_auth
if "%choice%"=="18" goto restart_emulator
if "%choice%"=="19" goto end
if "%choice%"=="20" goto stage_clean_onboarding
if "%choice%"=="21" goto restore_all_ecosystem
if "%choice%"=="22" goto toggle_mock_listener
if "%choice%"=="23" goto install_samples
if "%choice%"=="24" goto rebuild_samples
goto menu

:: ======================================================================
:: BUILD VARIANT SELECTION (DEBUG / RELEASE)
:: ======================================================================

:set_variant
if /i "%~1"=="release" (
    set "BUILD_VARIANT=release"
    set "BUILD_VARIANT_CAP=Release"
    set "BUILD_VARIANT_UPPER=RELEASE"
) else (
    set "BUILD_VARIANT=debug"
    set "BUILD_VARIANT_CAP=Debug"
    set "BUILD_VARIANT_UPPER=DEBUG"
)
set "APK_HUB=bindx-service\build\outputs\apk\%BUILD_VARIANT%\bindx-service-%BUILD_VARIANT%.apk"
set "APK_MANAGER=bindx-ui\build\outputs\apk\%BUILD_VARIANT%\bindx-ui-%BUILD_VARIANT%.apk"
set "APK_CHAT=apps\spoke-chat\build\outputs\apk\%BUILD_VARIANT%\spoke-chat-%BUILD_VARIANT%.apk"
set "APK_NOTES=apps\smart-notes\build\outputs\apk\%BUILD_VARIANT%\smart-notes-%BUILD_VARIANT%.apk"
set "APK_SAMPLE_CHAT=..\bindx-open\sample-chat\build\outputs\apk\%BUILD_VARIANT%\sample-chat-%BUILD_VARIANT%.apk"
set "APK_SAMPLE_TTS=..\bindx-open\sample-tts\build\outputs\apk\%BUILD_VARIANT%\sample-tts-%BUILD_VARIANT%.apk"
set "APK_SAMPLE_STT=..\bindx-open\sample-stt\build\outputs\apk\%BUILD_VARIANT%\sample-stt-%BUILD_VARIANT%.apk"
set "APK_SAMPLE_IMAGE=..\bindx-open\sample-image\build\outputs\apk\%BUILD_VARIANT%\sample-image-%BUILD_VARIANT%.apk"
exit /b 0

:toggle_variant
if /i "%BUILD_VARIANT%"=="debug" (
    call :set_variant release
) else (
    call :set_variant debug
)
goto menu

:: ======================================================================
:: ADB DEVICE DISCOVERY & SELECTION
:: ======================================================================

:refresh_device_list
set "DEV_COUNT=0"
for /f "skip=1 tokens=1,2*" %%a in ('"%ADB%" devices -l 2^>nul') do (
    if not "%%a"=="" if not "%%b"=="" (
        set /a DEV_COUNT+=1
        set "DEV_SER_!DEV_COUNT!=%%a"
        set "DEV_STAT_!DEV_COUNT!=%%b"
        set "DEV_INFO_!DEV_COUNT!=%%c"
        
        set "DEV_TYPE_!DEV_COUNT!=Physical USB"
        echo %%a | findstr /i "^emulator-" >nul && set "DEV_TYPE_!DEV_COUNT!=Emulator"
        echo %%a | findstr /c:":" >nul && set "DEV_TYPE_!DEV_COUNT!=Wi-Fi"

        set "DEV_MODEL_!DEV_COUNT!="
        for %%m in (%%c) do (
            echo %%m | findstr /i "^model:" >nul && (
                for /f "tokens=2 delims=:" %%p in ("%%m") do set "DEV_MODEL_!DEV_COUNT!=%%p"
            )
        )
    )
)
exit /b 0

:init_device
call :refresh_device_list
if !DEV_COUNT! equ 0 (
    set "TARGET_DEVICE="
    set "TARGET_DESC=None connected (Will launch medium_phone on demand)"
    set "ANDROID_SERIAL="
    exit /b 0
)
if !DEV_COUNT! equ 1 (
    set "TARGET_DEVICE=!DEV_SER_1!"
    set "TARGET_DESC=!DEV_TYPE_1! - !DEV_MODEL_1!"
    set "ANDROID_SERIAL=!TARGET_DEVICE!"
    exit /b 0
)
:: Multiple devices detected on startup:
cls
echo ======================================================================
echo  MULTIPLE ADB DEVICES DETECTED
echo ======================================================================
echo Please select which device you want to control:
echo.
for /l %%i in (1,1,!DEV_COUNT!) do (
    echo  [%%i] !DEV_SER_%%i! [!DEV_TYPE_%%i!] - Model: !DEV_MODEL_%%i! [State: !DEV_STAT_%%i!]
)
echo.
echo  [Default: 1]
echo ======================================================================
set "init_choice="
set /p init_choice="Select device (1-!DEV_COUNT!) [Enter for 1]: "
if "!init_choice!"=="" set "init_choice=1"
if defined DEV_SER_!init_choice! (
    set "TARGET_DEVICE=!DEV_SER_%init_choice%!"
    set "TARGET_DESC=!DEV_TYPE_%init_choice%! - !DEV_MODEL_%init_choice%!"
    set "ANDROID_SERIAL=!TARGET_DEVICE!"
) else (
    set "TARGET_DEVICE=!DEV_SER_1!"
    set "TARGET_DESC=!DEV_TYPE_1! - !DEV_MODEL_1!"
    set "ANDROID_SERIAL=!TARGET_DEVICE!"
)
exit /b 0

:select_device
cls
echo ======================================================================
echo                   SELECT ADB TARGET DEVICE
echo ======================================================================
if defined TARGET_DEVICE echo Currently Active Target: [!TARGET_DEVICE!] [!TARGET_DESC!]
if not defined TARGET_DEVICE echo Currently Active Target: [None]
echo.
call :refresh_device_list
if !DEV_COUNT! equ 0 (
    echo  (No ADB devices currently detected)
) else (
    echo Connected Devices:
    for /l %%i in (1,1,!DEV_COUNT!) do (
        set "marker= "
        if "!DEV_SER_%%i!"=="!TARGET_DEVICE!" set "marker=*"
        echo  [!marker!%%i] !DEV_SER_%%i! [!DEV_TYPE_%%i!] - Model: !DEV_MODEL_%%i! [State: !DEV_STAT_%%i!]
    )
)
echo.
echo Options:
if !DEV_COUNT! gtr 0 (
    echo  [1-!DEV_COUNT!] Select device as active target
)
echo  [W] Connect to a Phone via Wi-Fi (IP:Port)
echo  [D] Disconnect a Wi-Fi Device
echo  [E] Launch Android Emulator (AVD 'medium_phone')
echo  [R] Refresh Device List
echo  [B] Back to Main Menu
echo.
set "dev_sel="
set /p dev_sel="Choose an option: "

if /i "!dev_sel!"=="b" goto menu
if /i "!dev_sel!"=="r" goto select_device
if /i "!dev_sel!"=="w" goto wifi_connect
if /i "!dev_sel!"=="d" goto wifi_disconnect
if /i "!dev_sel!"=="e" goto launch_emulator_target

if defined DEV_SER_!dev_sel! (
    set "TARGET_DEVICE=!DEV_SER_%dev_sel%!"
    set "TARGET_DESC=!DEV_TYPE_%dev_sel%! - !DEV_MODEL_%dev_sel%!"
    set "ANDROID_SERIAL=!TARGET_DEVICE!"
    echo.
    echo Active target set to: !TARGET_DEVICE! [!TARGET_DESC!]
    timeout /t 1 /nobreak >nul 2>&1 || ping -n 2 127.0.0.1 >nul
    goto menu
)
goto select_device

:wifi_connect
echo.
echo ======================================================================
echo CONNECT TO PHONE VIA WI-FI
echo ======================================================================
echo Make sure 'Wireless debugging' is turned ON in Developer options on your phone.
set "wifi_ip="
set /p wifi_ip="Enter phone IP:Port (e.g. 192.168.1.50:5555 or 192.168.1.50:38351): "
if not defined wifi_ip goto select_device
echo Connecting to !wifi_ip!...
"%ADB%" connect !wifi_ip!
timeout /t 2 /nobreak >nul 2>&1 || ping -n 3 127.0.0.1 >nul
:: Auto-select the newly connected Wi-Fi device
call :refresh_device_list
for /l %%i in (1,1,!DEV_COUNT!) do (
    if "!DEV_SER_%%i!"=="!wifi_ip!" (
        set "TARGET_DEVICE=!DEV_SER_%%i!"
        set "TARGET_DESC=!DEV_TYPE_%%i%! - !DEV_MODEL_%%i!"
        set "ANDROID_SERIAL=!TARGET_DEVICE!"
    )
)
goto select_device

:wifi_disconnect
echo.
echo ======================================================================
echo DISCONNECT WI-FI DEVICE
echo ======================================================================
echo  [1] Disconnect all Wi-Fi devices
if defined TARGET_DEVICE (
    echo !TARGET_DEVICE! | findstr /c:":" >nul && echo  [2] Disconnect current target (!TARGET_DEVICE!)
)
echo  [3] Back
set "dc_choice="
set /p dc_choice="Choose option (1-3): "
if "%dc_choice%"=="1" (
    "%ADB%" disconnect
    set "TARGET_DEVICE="
    set "TARGET_DESC="
    set "ANDROID_SERIAL="
) else if "%dc_choice%"=="2" (
    if defined TARGET_DEVICE (
        "%ADB%" disconnect !TARGET_DEVICE!
        set "TARGET_DEVICE="
        set "TARGET_DESC="
        set "ANDROID_SERIAL="
    )
)
goto select_device

:launch_emulator_target
echo.
echo ======================================================================
echo LAUNCHING EMULATOR AVD 'medium_phone'
echo ======================================================================
set "PROC_FOUND=0"
tasklist /fi "imagename eq qemu-system-x86_64.exe" 2>nul | findstr /i "qemu" >nul
if not errorlevel 1 set "PROC_FOUND=1"
tasklist /fi "imagename eq emulator.exe" 2>nul | findstr /i "emulator" >nul
if not errorlevel 1 set "PROC_FOUND=1"

if "%PROC_FOUND%"=="0" (
    echo Starting AVD 'medium_phone'...
    start "" "%EMULATOR%" -avd medium_phone
) else (
    echo Emulator process is already running.
)
echo Waiting for emulator device to register with ADB...
"%ADB%" wait-for-device
call :refresh_device_list
for /l %%i in (1,1,!DEV_COUNT!) do (
    echo !DEV_SER_%%i! | findstr /i "^emulator-" >nul && (
        set "TARGET_DEVICE=!DEV_SER_%%i!"
        set "TARGET_DESC=!DEV_TYPE_%%i%! - !DEV_MODEL_%%i!"
        set "ANDROID_SERIAL=!TARGET_DEVICE!"
    )
)
goto select_device

:: ======================================================================
:: DEVICE VERIFICATION & READINESS
:: ======================================================================

:check_device
if not defined TARGET_DEVICE (
    call :refresh_device_list
    if !DEV_COUNT! gtr 0 (
        set "TARGET_DEVICE=!DEV_SER_1!"
        set "TARGET_DESC=!DEV_TYPE_1! - !DEV_MODEL_1!"
        set "ANDROID_SERIAL=!TARGET_DEVICE!"
    )
)

set "DEV_READY=0"

:: Step 1: Fast check - is ADB connected and has Android finished booting?
for /f "tokens=1" %%s in ('"%ADB%" get-state 2^>nul') do (
    if /i "%%s"=="device" (
        for /f "tokens=1" %%b in ('"%ADB%" shell getprop sys.boot_completed 2^>nul') do (
            if "%%b"=="1" set "DEV_READY=1"
        )
    )
)
if "%DEV_READY%"=="1" exit /b 0

:: Step 2: Device not immediately ready - determine if physical phone or emulator
set "IS_EMULATOR=0"
if defined TARGET_DEVICE (
    echo !TARGET_DEVICE! | findstr /i "^emulator-" >nul && set "IS_EMULATOR=1"
) else (
    set "IS_EMULATOR=1"
)

if "%IS_EMULATOR%"=="1" goto check_emulator

echo.
echo ======================================================================
echo Verifying Physical Device Connection: [!TARGET_DEVICE!]
echo ======================================================================

:: If Wi-Fi device, try reconnecting once
echo !TARGET_DEVICE! | findstr /c:":" >nul
if not errorlevel 1 (
    echo Attempting Wi-Fi reconnect to !TARGET_DEVICE!...
    "%ADB%" connect !TARGET_DEVICE! >nul 2>&1
    timeout /t 1 /nobreak >nul 2>&1 || ping -n 2 127.0.0.1 >nul
    for /f "tokens=1" %%s in ('"%ADB%" get-state 2^>nul') do (
        if /i "%%s"=="device" (
            for /f "tokens=1" %%b in ('"%ADB%" shell getprop sys.boot_completed 2^>nul') do (
                if "%%b"=="1" (
                    echo Wi-Fi connection re-established!
                    exit /b 0
                )
            )
        )
    )
)

:: Check ADB status of the physical device
set "DEV_STATE=unknown"
for /f "skip=1 tokens=1,2*" %%a in ('"%ADB%" devices -l 2^>nul') do (
    if /i "%%a"=="!TARGET_DEVICE!" set "DEV_STATE=%%b"
)

echo.
echo ERROR: Cannot communicate with physical device [!TARGET_DEVICE!].
echo Current device state: [!DEV_STATE!]
if /i "!DEV_STATE!"=="unauthorized" echo -^> The phone is UNAUTHORIZED. Unlock the phone and accept 'Allow USB debugging'.
if /i "!DEV_STATE!"=="offline" echo -^> The device is OFFLINE. Re-plug USB cable or re-enable Wi-Fi debugging.
if /i not "!DEV_STATE!"=="unauthorized" if /i not "!DEV_STATE!"=="offline" echo -^> Device not found. Ensure USB/Wi-Fi debugging is enabled or select another device (Option 0).
echo.
pause
exit /b 1

:check_emulator
echo.
echo ======================================================================
echo Verifying Android Emulator Status...
echo ======================================================================

:: Clean up stale offline emulator connections if any
"%ADB%" devices 2>nul | findstr /i "emulator.*offline" >nul
if not errorlevel 1 (
    echo Stale offline emulator connection detected. Reconnecting...
    "%ADB%" reconnect >nul 2>&1
)

:: Check if emulator process is currently running in Windows
set "PROC_FOUND=0"
tasklist /fi "imagename eq qemu-system-x86_64.exe" 2>nul | findstr /i "qemu" >nul
if not errorlevel 1 set "PROC_FOUND=1"

tasklist /fi "imagename eq emulator.exe" 2>nul | findstr /i "emulator" >nul
if not errorlevel 1 set "PROC_FOUND=1"

if "%PROC_FOUND%"=="0" (
    echo No running emulator detected. Starting AVD 'medium_phone'...
    start "" "%EMULATOR%" -avd medium_phone
    echo Waiting for emulator device to register with ADB...
    "%ADB%" wait-for-device
    goto wait_boot
)

:: Process exists but Android is still booting or catching up
echo Emulator process is running. Waiting for ADB connection...
"%ADB%" wait-for-device

:wait_boot
echo Waiting for Android OS boot completion...
set /a BOOT_WAIT_COUNT=0

:boot_check_loop
set /a BOOT_WAIT_COUNT+=1
if !BOOT_WAIT_COUNT! gtr 60 (
    echo.
    echo WARNING: Emulator did not report boot completion within 120 seconds.
    echo If the emulator is frozen, select option 18 to force restart it.
    goto device_ready
)
timeout /t 2 /nobreak >nul
"%ADB%" shell getprop sys.boot_completed 2>nul | findstr "1" >nul
if errorlevel 1 goto boot_check_loop

echo Emulator is online and ready!
echo.

:device_ready
:: Ensure newly booted emulator is registered as active target
if not defined TARGET_DEVICE (
    call :refresh_device_list
    for /l %%i in (1,1,!DEV_COUNT!) do (
        echo !DEV_SER_%%i! | findstr /i "^emulator-" >nul && (
            set "TARGET_DEVICE=!DEV_SER_%%i!"
            set "TARGET_DESC=!DEV_TYPE_%%i%! - !DEV_MODEL_%%i!"
            set "ANDROID_SERIAL=!TARGET_DEVICE!"
        )
    )
)
exit /b 0

:: ======================================================================
:: PROFILES
:: ======================================================================

:profile_a
call :check_device
if errorlevel 1 goto menu
echo.
echo ======================================================================
echo Setting up PROFILE A: Spoke App ONLY (Missing Hub ^& Manager) [!BUILD_VARIANT_UPPER!]
echo ======================================================================
echo Uninstalling Hub, Manager, and Notes to simulate fresh device...
"%ADB%" uninstall %PKG_HUB% >nul 2>&1
"%ADB%" uninstall %PKG_MANAGER% >nul 2>&1
"%ADB%" uninstall %PKG_NOTES% >nul 2>&1

echo Installing Spoke Chat ONLY...
"%ADB%" install -r -d "%APK_CHAT%"
echo.
echo PROFILE A Active! Launching Spoke Chat...
"%ADB%" shell am force-stop %PKG_CHAT% >nul 2>&1
"%ADB%" shell am start -n %PKG_CHAT%/.MainActivity
pause
goto menu

:profile_b
call :check_device
if errorlevel 1 goto menu
echo.
echo ======================================================================
echo Setting up PROFILE B: Spoke App + BindX ONLY (Missing Manager) [!BUILD_VARIANT_UPPER!]
echo ======================================================================
echo Uninstalling BindX Manager to simulate missing cloud bridge...
"%ADB%" uninstall %PKG_MANAGER% >nul 2>&1

echo Installing BindX Daemon...
"%ADB%" install -r -d "%APK_HUB%"
echo Installing Spoke Chat...
"%ADB%" install -r -d "%APK_CHAT%"
echo Installing Smart Notes...
"%ADB%" install -r -d "%APK_NOTES%"
echo.
echo PROFILE B Active! (Zero-Internet Standalone Daemon). Launching Spoke Chat...
"%ADB%" shell am force-stop %PKG_CHAT% >nul 2>&1
"%ADB%" shell am force-stop %PKG_HUB% >nul 2>&1
"%ADB%" shell am start -n %PKG_CHAT%/.MainActivity
pause
goto menu

:profile_c
call :check_device
if errorlevel 1 goto menu
echo.
echo ======================================================================
echo Setting up PROFILE C: BindX + BindX Manager ONLY (No Spoke Apps) [!BUILD_VARIANT_UPPER!]
echo ======================================================================
echo Uninstalling Spoke Apps...
"%ADB%" uninstall %PKG_CHAT% >nul 2>&1
"%ADB%" uninstall %PKG_NOTES% >nul 2>&1

echo Installing BindX Daemon...
"%ADB%" install -r -d "%APK_HUB%"
echo Installing BindX Manager...
"%ADB%" install -r -d "%APK_MANAGER%"
echo.
echo PROFILE C Active! Launching BindX Dashboard...
"%ADB%" shell am force-stop %PKG_HUB% >nul 2>&1
"%ADB%" shell am start -n %PKG_HUB%/.ui.MainActivity
pause
goto menu

:profile_d
call :check_device
if errorlevel 1 goto menu
echo.
echo ======================================================================
echo Setting up PROFILE D: Full Ecosystem (All 4 Apps) [!BUILD_VARIANT_UPPER!]
echo ======================================================================
echo 1/4 Installing BindX Daemon...
"%ADB%" install -r -d "%APK_HUB%"
echo 2/4 Installing BindX Manager...
"%ADB%" install -r -d "%APK_MANAGER%"
echo 3/4 Installing Spoke Chat Demo...
"%ADB%" install -r -d "%APK_CHAT%"
echo 4/4 Installing Smart Notes Demo...
"%ADB%" install -r -d "%APK_NOTES%"
echo.
echo PROFILE D Active! All apps installed. Launching Spoke Chat...
"%ADB%" shell am force-stop %PKG_CHAT% >nul 2>&1
"%ADB%" shell am start -n %PKG_CHAT%/.MainActivity
pause
goto menu

:: ======================================================================
:: SELECTIVE MANAGEMENT
:: ======================================================================

:custom_install
call :check_device
if errorlevel 1 goto menu
echo.
echo Which app do you want to install? [!BUILD_VARIANT_UPPER!]
echo  [1] BindX Daemon (org.bindx.runtime)
echo  [2] BindX Manager (org.bindx.manager)
echo  [3] Spoke Chat Demo (org.bindx.chat)
echo  [4] Smart Notes Demo (org.bindx.notes)
echo  [5] Sample Chat (org.bindx.sample.chat)
echo  [6] Sample TTS (org.bindx.sample.tts)
echo  [7] Sample STT (org.bindx.sample.stt)
echo  [8] Sample Image Gen (org.bindx.sample.image)
echo  [9] All 4 Sample Apps
echo  [10] Back
set /p app_pick="Choose (1-10): "
if "%app_pick%"=="1" "%ADB%" install -r -d "%APK_HUB%"
if "%app_pick%"=="2" "%ADB%" install -r -d "%APK_MANAGER%"
if "%app_pick%"=="3" "%ADB%" install -r -d "%APK_CHAT%"
if "%app_pick%"=="4" "%ADB%" install -r -d "%APK_NOTES%"
if "%app_pick%"=="5" call :install_apk_if_exists "%APK_SAMPLE_CHAT%" "Sample Chat"
if "%app_pick%"=="6" call :install_apk_if_exists "%APK_SAMPLE_TTS%" "Sample TTS"
if "%app_pick%"=="7" call :install_apk_if_exists "%APK_SAMPLE_STT%" "Sample STT"
if "%app_pick%"=="8" call :install_apk_if_exists "%APK_SAMPLE_IMAGE%" "Sample Image Gen"
if "%app_pick%"=="9" goto install_samples_inner
if "%app_pick%"=="10" goto menu
pause
goto menu

:install_apk_if_exists
if not exist "%~1" (
    echo [Missing APK] %~2 not built yet: %~1
    echo Run option [24] Rebuild Sample Apps first.
    exit /b 1
)
echo Installing %~2...
"%ADB%" install -r -d "%~1"
exit /b 0

:install_samples
call :check_device
if errorlevel 1 goto menu
:install_samples_inner
echo.
echo Installing all 4 bindx-open sample apps [!BUILD_VARIANT_UPPER!]...
call :install_apk_if_exists "%APK_SAMPLE_CHAT%" "Sample Chat"
call :install_apk_if_exists "%APK_SAMPLE_TTS%" "Sample TTS"
call :install_apk_if_exists "%APK_SAMPLE_STT%" "Sample STT"
call :install_apk_if_exists "%APK_SAMPLE_IMAGE%" "Sample Image Gen"
pause
goto menu

:selective_uninstall
call :check_device
if errorlevel 1 goto menu
echo.
echo Which component do you want to uninstall to test missing state?
echo  [1] BindX Daemon (org.bindx.runtime)
echo  [2] BindX Manager (org.bindx.manager)
echo  [3] Spoke Chat Demo (org.bindx.chat)
echo  [4] Smart Notes Demo (org.bindx.notes)
echo  [5] Sample Chat (org.bindx.sample.chat)
echo  [6] Sample TTS (org.bindx.sample.tts)
echo  [7] Sample STT (org.bindx.sample.stt)
echo  [8] Sample Image Gen (org.bindx.sample.image)
echo  [9] All 4 Sample Apps
echo  [10] Back
set /p un_pick="Choose (1-10): "
if "%un_pick%"=="1" "%ADB%" uninstall %PKG_HUB%
if "%un_pick%"=="2" "%ADB%" uninstall %PKG_MANAGER%
if "%un_pick%"=="3" "%ADB%" uninstall %PKG_CHAT%
if "%un_pick%"=="4" "%ADB%" uninstall %PKG_NOTES%
if "%un_pick%"=="5" "%ADB%" uninstall %PKG_SAMPLE_CHAT%
if "%un_pick%"=="6" "%ADB%" uninstall %PKG_SAMPLE_TTS%
if "%un_pick%"=="7" "%ADB%" uninstall %PKG_SAMPLE_STT%
if "%un_pick%"=="8" "%ADB%" uninstall %PKG_SAMPLE_IMAGE%
if "%un_pick%"=="9" (
    "%ADB%" uninstall %PKG_SAMPLE_CHAT% >nul 2>&1
    "%ADB%" uninstall %PKG_SAMPLE_TTS% >nul 2>&1
    "%ADB%" uninstall %PKG_SAMPLE_STT% >nul 2>&1
    "%ADB%" uninstall %PKG_SAMPLE_IMAGE% >nul 2>&1
    echo Sample apps removed.
)
if "%un_pick%"=="10" goto menu
pause
goto menu

:wipe_all
call :check_device
if errorlevel 1 goto menu
echo.
echo Uninstalling all BindX ecosystem applications...
"%ADB%" uninstall %PKG_HUB%
"%ADB%" uninstall %PKG_MANAGER%
"%ADB%" uninstall %PKG_CHAT%
"%ADB%" uninstall %PKG_NOTES%
"%ADB%" uninstall %PKG_SAMPLE_CHAT% >nul 2>&1
"%ADB%" uninstall %PKG_SAMPLE_TTS% >nul 2>&1
"%ADB%" uninstall %PKG_SAMPLE_STT% >nul 2>&1
"%ADB%" uninstall %PKG_SAMPLE_IMAGE% >nul 2>&1
echo All applications removed from device.
pause
goto menu

:stage_clean_onboarding
call :check_device
if errorlevel 1 goto menu
echo.
powershell -ExecutionPolicy Bypass -File "%~dp0scripts\manage_staging.ps1" -Action StageClean -Serial "%TARGET_SERIAL%"
pause
goto menu

:restore_all_ecosystem
call :check_device
if errorlevel 1 goto menu
echo.
powershell -ExecutionPolicy Bypass -File "%~dp0scripts\manage_staging.ps1" -Action RestoreAll -Serial "%TARGET_SERIAL%"
pause
goto menu

:: ======================================================================
:: LAUNCHERS & TESTS
:: ======================================================================

:launch_chat
call :check_device
if errorlevel 1 goto menu
"%ADB%" shell am start -n %PKG_CHAT%/.MainActivity
goto menu

:launch_notes
call :check_device
if errorlevel 1 goto menu
"%ADB%" shell am start -n %PKG_NOTES%/.MainActivity
goto menu

:launch_hub
call :check_device
if errorlevel 1 goto menu
"%ADB%" shell am start -n %PKG_HUB%/.ui.MainActivity
goto menu

:launch_manager
call :check_device
if errorlevel 1 goto menu
"%ADB%" shell am start -n %PKG_MANAGER%/.ui.MainActivity
goto menu

:run_tests
call run-gradle.bat :bindx-service:testDebugUnitTest :apps:spoke-chat:testDebugUnitTest :bindx-open:spec:testDebugUnitTest :bindx-open:sdk:testDebugUnitTest
pause
goto menu

:rebuild
echo.
echo Building all APKs [!BUILD_VARIANT_UPPER!]...
call run-gradle.bat assemble!BUILD_VARIANT_CAP!
pause
goto menu

:rebuild_samples
echo.
echo Building bindx-open sample APKs [!BUILD_VARIANT_UPPER!]...
pushd ..\bindx-open
call gradlew.bat :sample-chat:assemble!BUILD_VARIANT_CAP! :sample-tts:assemble!BUILD_VARIANT_CAP! :sample-stt:assemble!BUILD_VARIANT_CAP! :sample-image:assemble!BUILD_VARIANT_CAP!
popd
pause
goto menu

:setup_hub_storage
"%ADB%" shell "mkdir -p '/sdcard/Documents/LLM Models'" >nul 2>&1
"%ADB%" shell "rm -rf /sdcard/Android/data/org.bindx.runtime/files/models" >nul 2>&1
"%ADB%" shell "appops set %PKG_HUB% MANAGE_EXTERNAL_STORAGE allow" >nul 2>&1
"%ADB%" shell "am broadcast -a org.bindx.runtime.ACTION_CONFIGURE_FOLDER -n %PKG_HUB%/.service.TestControlReceiver --es folder_uri 'file:///sdcard/Documents/LLM Models'" >nul 2>&1
exit /b 0

:: Helper: Deploys a file to /sdcard/Documents/LLM Models/
:: Automatically restores from .ignore if present, avoiding multi-gigabyte re-transfers!
:deploy_file
:: Usage: call :deploy_file <local_path> <remote_filename>
if not exist "%~1" (
    echo  [Missing Local File] %~1
    exit /b 1
)
"%ADB%" shell "[ -f '/sdcard/Documents/LLM Models/%~2.ignore' ]" >nul 2>&1
if not errorlevel 1 (
    "%ADB%" shell "mv '/sdcard/Documents/LLM Models/%~2.ignore' '/sdcard/Documents/LLM Models/%~2'" >nul 2>&1
    echo  [Fast Restore] Restored '%~2' from .ignore without ADB transfer!
    exit /b 0
)

"%ADB%" shell "[ -f '/sdcard/Documents/LLM Models/%~2' ]" >nul 2>&1
if not errorlevel 1 (
    echo  [Existing] '%~2' is already present in /Documents/LLM Models.
    exit /b 0
)
echo  [ADB Transfer] Pushing '%~2' to /Documents/LLM Models...
"%ADB%" push "%~1" "/sdcard/Documents/LLM Models/%~2"
exit /b 0

:push_model
call :check_device
if errorlevel 1 goto menu
call :setup_hub_storage
echo.
echo ======================================================================
echo PUSH LOCAL MODELS TO TARGET DEVICE [Fast ADB Transfer ^& Restore]
echo ======================================================================
echo.
echo Target device folder: /sdcard/Documents/LLM Models/
echo [Fast Restore: automatically restores *.ignore without re-transferring]
echo.

set "LM_BONSAI=%USERPROFILE%\.lmstudio\models\prism-ml\Bonsai-1.7B-gguf\Bonsai-1.7B-Q1_0.gguf"
set "LM_QWEN=%USERPROFILE%\.lmstudio\models\Qwen\Qwen2.5-0.5B-Instruct-GGUF\qwen2.5-0.5b-instruct-q4_k_m.gguf"
set "LM_GEMMA=%USERPROFILE%\.lmstudio\models\lmstudio-community\gemma-4-E2B-it-GGUF\gemma-4-E2B-it-Q4_K_M.gguf"
set "REPO_BONSAI=%~dp0models\Bonsai-1.7B-Q1_0.json"
set "REPO_QWEN=%~dp0models\qwen2.5-0.5b-instruct-q4_k_m.json"
set "PIPER_LESSAC_ONNX=%~dp0piper-en_US-lessac-low.onnx"
set "PIPER_LESSAC_JSON=%~dp0piper-en_US-lessac-low.json"
set "PIPER_LESSAC_ONNX_JSON=%~dp0piper-en_US-lessac-low.onnx.json"
set "PIPER_AMY_ONNX=%~dp0en_US-amy-medium.onnx"
set "PIPER_AMY_JSON=%~dp0en_US-amy-medium.onnx.json"
set "PIPER_RYAN_ONNX=%~dp0en_US-ryan-medium.onnx"
set "PIPER_RYAN_JSON=%~dp0en_US-ryan-medium.onnx.json"

REM Whisper GGML .bin is classified from its header; no sidecar is needed (AST-02.2.5).
set "WHISPER_BIN=%~dp0models\whisper-tiny.en.bin"

echo Discovered Local Models on your PC:
if exist "%LM_BONSAI%"        echo  [1] Bonsai-1.7B-Q1_0.gguf [236 MB - Prism ML LLM]
if exist "%LM_QWEN%"          echo  [2] Qwen 2.5 0.5B Instruct [468 MB - Qwen LLM]
if exist "%PIPER_LESSAC_ONNX%" echo  [3] Piper TTS: Lessac Voice [63 MB - Offline Neural Speech ONNX]
if exist "%PIPER_AMY_ONNX%"    echo  [4] Piper TTS: Amy Voice [63 MB - Offline Neural Speech ONNX]
if exist "%PIPER_RYAN_ONNX%"   echo  [5] Piper TTS: Ryan Voice [63 MB - Offline Neural Speech ONNX]
echo  [6] Whisper Tiny STT [75 MB - Offline Speech-to-Text]
if exist "%LM_GEMMA%"         echo  [7] Gemma-4-E2B-it [3.2 GB - LM Studio Community]
echo  [8] Core Audio Combo: Qwen 2.5 LLM + Piper TTS Lessac
echo  [9] Full Tri-Modal Combo: Qwen 2.5 LLM + Piper TTS + Whisper STT
echo  [10] Manage Models Storage [Fast Wipe .ignore, Restore, Hard Delete]
echo  [11] Enter custom path to any .gguf or .onnx file on your PC
echo  [D] Dynamic Catalog ^& Repo Models (model_catalog.json + models/)
echo  [Q] Deploy Qwen 3.4B Snapdragon 8 Elite GenieX QAIRT (QNN NPU)
echo  [12] Back to main menu
echo.
set "model_choice="
set /p model_choice="Choose option (1-12, D, Q): "

if /i "%model_choice%"=="d" goto push_dynamic_catalog
if /i "%model_choice%"=="q" goto push_snapdragon_qwen
if "%model_choice%"=="1" goto push_bonsai
if "%model_choice%"=="2" goto push_qwen
if "%model_choice%"=="3" goto push_piper_lessac
if "%model_choice%"=="4" goto push_piper_amy
if "%model_choice%"=="5" goto push_piper_ryan
if "%model_choice%"=="6" goto push_whisper
if "%model_choice%"=="7" goto push_gemma
if "%model_choice%"=="8" goto push_core_combo
if "%model_choice%"=="9" goto push_tri_modal
if "%model_choice%"=="10" goto clear_models
if "%model_choice%"=="11" goto push_custom
if "%model_choice%"=="12" goto menu
goto push_model

:push_dynamic_catalog
echo.
powershell -ExecutionPolicy Bypass -File "%~dp0scripts\manage_staging.ps1" -Action CatalogList -Serial "%TARGET_SERIAL%"
pause
goto push_model

:push_snapdragon_qwen
echo.
echo Deploying Qwen 3.4B Snapdragon 8 Elite GenieX QAIRT model...
powershell -ExecutionPolicy Bypass -File "%~dp0pushmodels.ps1"
goto push_done

:push_bonsai
echo.
echo Deploying Bonsai-1.7B-Q1_0.gguf to target device...
call :deploy_file "%LM_BONSAI%" "Bonsai-1.7B-Q1_0.gguf"
if exist "%REPO_BONSAI%" call :deploy_file "%REPO_BONSAI%" "Bonsai-1.7B-Q1_0.json"
goto push_done

:push_qwen
echo.
echo Deploying Qwen 2.5 0.5B Instruct to target device...
call :deploy_file "%LM_QWEN%" "qwen2.5-0.5b-instruct-q4_k_m.gguf"
if exist "%REPO_QWEN%" call :deploy_file "%REPO_QWEN%" "qwen2.5-0.5b-instruct-q4_k_m.json"
goto push_done

:push_piper_lessac
echo.
echo Deploying Piper TTS Lessac voice to target device...
if exist "%PIPER_LESSAC_ONNX%" (
    call :deploy_file "%PIPER_LESSAC_ONNX%" "piper-en_US-lessac-low.onnx"
    if exist "%PIPER_LESSAC_JSON%" call :deploy_file "%PIPER_LESSAC_JSON%" "piper-en_US-lessac-low.json"
    if exist "%PIPER_LESSAC_ONNX_JSON%" call :deploy_file "%PIPER_LESSAC_ONNX_JSON%" "piper-en_US-lessac-low.onnx.json"
) else (
    echo File not found: %PIPER_LESSAC_ONNX%
)
goto push_done

:push_piper_amy
echo.
echo Deploying Piper TTS Amy voice to target device...
if exist "%PIPER_AMY_ONNX%" (
    call :deploy_file "%PIPER_AMY_ONNX%" "en_US-amy-medium.onnx"
    if exist "%PIPER_AMY_JSON%" call :deploy_file "%PIPER_AMY_JSON%" "en_US-amy-medium.onnx.json"
) else (
    echo File not found: %PIPER_AMY_ONNX%
)
goto push_done

:push_piper_ryan
echo.
echo Deploying Piper TTS Ryan voice to target device...
if exist "%PIPER_RYAN_ONNX%" (
    call :deploy_file "%PIPER_RYAN_ONNX%" "en_US-ryan-medium.onnx"
    if exist "%PIPER_RYAN_JSON%" call :deploy_file "%PIPER_RYAN_JSON%" "en_US-ryan-medium.onnx.json"
) else (
    echo File not found: %PIPER_RYAN_ONNX%
)
goto push_done

:push_gemma
echo.
echo Deploying Gemma-4-E2B-it to target device [3.2 GB]...
call :deploy_file "%LM_GEMMA%" "gemma-4-E2B-it-Q4_K_M.gguf"
goto push_done

:push_core_combo
echo.
echo ======================================================================
echo DEPLOYING CORE COMBO: Qwen 2.5 0.5B [LLM] + Piper TTS Lessac [Voice]
echo ======================================================================
echo [1/2] Deploying Qwen 2.5 0.5B Instruct GGUF...
call :deploy_file "%LM_QWEN%" "qwen2.5-0.5b-instruct-q4_k_m.gguf"
if exist "%REPO_QWEN%" call :deploy_file "%REPO_QWEN%" "qwen2.5-0.5b-instruct-q4_k_m.json"
echo [2/2] Deploying Piper TTS Lessac ONNX...
call :deploy_file "%PIPER_LESSAC_ONNX%" "piper-en_US-lessac-low.onnx"
if exist "%PIPER_LESSAC_JSON%" call :deploy_file "%PIPER_LESSAC_JSON%" "piper-en_US-lessac-low.json"
if exist "%PIPER_LESSAC_ONNX_JSON%" call :deploy_file "%PIPER_LESSAC_ONNX_JSON%" "piper-en_US-lessac-low.onnx.json"
echo Core combo deployed!
goto push_done

:push_whisper
echo.
echo ======================================================================
echo DEPLOY WHISPER TINY STT [Offline Speech-to-Text]
echo ======================================================================
if not exist "%WHISPER_BIN%" (
    if not exist "%~dp0models" mkdir "%~dp0models"
    echo Whisper model not found locally. Downloading Whisper Tiny [75 MB] via curl...
    curl -L --fail -o "%WHISPER_BIN%" "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin"
)
call :deploy_file "%WHISPER_BIN%" "whisper-tiny.en.bin"
goto push_done

:push_tri_modal
echo.
echo ======================================================================
echo DEPLOYING FULL TRI-MODAL COMBO: LLM + TTS + STT
echo ======================================================================
echo [1/3] Deploying Qwen 2.5 0.5B Instruct GGUF...
call :deploy_file "%LM_QWEN%" "qwen2.5-0.5b-instruct-q4_k_m.gguf"
if exist "%REPO_QWEN%" call :deploy_file "%REPO_QWEN%" "qwen2.5-0.5b-instruct-q4_k_m.json"
echo [2/3] Deploying Piper TTS Lessac ONNX...
call :deploy_file "%PIPER_LESSAC_ONNX%" "piper-en_US-lessac-low.onnx"
if exist "%PIPER_LESSAC_JSON%" call :deploy_file "%PIPER_LESSAC_JSON%" "piper-en_US-lessac-low.json"
if exist "%PIPER_LESSAC_ONNX_JSON%" call :deploy_file "%PIPER_LESSAC_ONNX_JSON%" "piper-en_US-lessac-low.onnx.json"
echo [3/3] Deploying Whisper Tiny STT...
if not exist "%WHISPER_BIN%" (
    if not exist "%~dp0models" mkdir "%~dp0models"
    curl -L --fail -o "%WHISPER_BIN%" "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin"
)
call :deploy_file "%WHISPER_BIN%" "whisper-tiny.en.bin"
echo Full tri-modal suite installed!
goto push_done

:clear_models
call :check_device
if errorlevel 1 goto menu
call :setup_hub_storage
echo.
echo ======================================================================
echo MANAGE ON-DEVICE MODEL STORAGE [/Documents/LLM Models]
echo ======================================================================
echo.
echo  [1] Fast Wipe [Soft Disable]: Rename models to *.ignore [instant, preserves gigabytes]
echo  [2] Restore All Models: Unhide all *.ignore models back to active [instant]
echo  [3] Actual Wipe [Hard Delete]: Permanently delete all files from device
echo  [4] Simulate SAF Folder Grant: Configure /Documents/LLM Models in BindX
echo  [5] Back to main menu
echo.
set "cm_choice="
set /p cm_choice="Choose option (1-5): "

if "%cm_choice%"=="1" goto fast_wipe
if "%cm_choice%"=="2" goto restore_models
if "%cm_choice%"=="3" goto actual_wipe
if "%cm_choice%"=="4" goto simulate_saf
if "%cm_choice%"=="5" goto menu
goto clear_models

:fast_wipe
echo.
echo Fast Wiping models via BindX Daemon [renaming to *.ignore in milliseconds]...
"%ADB%" shell "am broadcast -a org.bindx.runtime.ACTION_FAST_WIPE_MODELS -n %PKG_HUB%/.service.TestControlReceiver"
echo Fast Wipe complete! All models soft-disabled. Model count is 0. Files preserved on device.
pause
goto clear_models

:restore_models
echo.
echo Restoring models via BindX Daemon [unhiding *.ignore and re-indexing in milliseconds]...
"%ADB%" shell "am broadcast -a org.bindx.runtime.ACTION_RESTORE_MODELS -n %PKG_HUB%/.service.TestControlReceiver"
echo All models restored and re-indexed!
pause
goto clear_models

:actual_wipe
echo.
echo Performing ACTUAL WIPE [Permanently deleting all files from /Documents/LLM Models]...
"%ADB%" shell "am broadcast -a org.bindx.runtime.ACTION_ACTUAL_WIPE_MODELS -n %PKG_HUB%/.service.TestControlReceiver"
echo Reset complete! /Documents/LLM Models is empty.
pause
goto clear_models

:simulate_saf
echo.
echo Simulating SAF Folder Grant to /Documents/LLM Models...
"%ADB%" shell "appops set %PKG_HUB% MANAGE_EXTERNAL_STORAGE allow && am broadcast -a org.bindx.runtime.ACTION_CONFIGURE_FOLDER -n %PKG_HUB%/.service.TestControlReceiver --es folder_uri 'file:///sdcard/Documents/LLM Models'"
echo Folder 'file:///sdcard/Documents/LLM Models' configured in BindX Daemon!
pause
goto clear_models

:push_custom
echo.
set "custom_path="
set /p custom_path="Enter full path to .gguf or .onnx file: "
if not exist "!custom_path!" (
    echo File does not exist: !custom_path!
    pause
    goto push_model
)
for %%F in ("!custom_path!") do set "c_name=%%~nxF"
call :deploy_file "!custom_path!" "!c_name!"
for %%F in ("!custom_path!") do (
    set "sidecar1=%%~dpnF.json"
    set "sidecar2=%%~dpnF%%~xF.json"
    if exist "!sidecar1!" call :deploy_file "!sidecar1!" "%%~nF.json"
    if exist "!sidecar2!" call :deploy_file "!sidecar2!" "%%~nF%%~xF.json"
)
goto push_done

:push_done
echo.
echo Syncing models with BindX Daemon...
"%ADB%" shell "am broadcast -a org.bindx.runtime.ACTION_CONFIGURE_FOLDER -n %PKG_HUB%/.service.TestControlReceiver --es folder_uri 'file:///sdcard/Documents/LLM Models'" >nul 2>&1
"%ADB%" shell "am broadcast -a org.bindx.runtime.ACTION_RESCAN_MODELS -n %PKG_HUB%/.service.TestControlReceiver" >nul 2>&1
echo Done! BindX model catalog updated.
pause
goto menu

:download_starter_pack
call :check_device
if errorlevel 1 goto menu
call :setup_hub_storage
echo.
echo ======================================================================
echo DOWNLOAD ^& PUSH MOBILE STARTER PACK [Direct 1-Click curl + adb]
echo ======================================================================
echo  [1] Qwen 2.5 0.5B Instruct [398 MB - Fast Text Assistant]
echo  [2] Whisper Tiny STT [75 MB - Offline Speech Recognition]
echo  [3] BK-SDM-Tiny LCM Image Gen [320 MB - Text-to-Image Diffusion]
echo  [4] Download ALL Starter Models [Total: ~793 MB]
echo  [5] Back to main menu
echo.
set "dl_choice="
set /p dl_choice="Choose option (1-5): "

if "%dl_choice%"=="1" goto dl_qwen
if "%dl_choice%"=="2" goto dl_whisper
if "%dl_choice%"=="3" goto dl_sdm
if "%dl_choice%"=="4" goto dl_all
if "%dl_choice%"=="5" goto menu
goto download_starter_pack

:dl_qwen
if not exist "%~dp0models" mkdir "%~dp0models"
echo.
echo [1/2] Downloading Qwen 2.5 0.5B Instruct via curl...
if not exist "%~dp0models\qwen2.5-0.5b-instruct-q4_k_m.gguf" (
    curl -L --fail --output "%~dp0models\qwen2.5-0.5b-instruct-q4_k_m.gguf" "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf"
)
echo [2/2] Deploying model to /Documents/LLM Models...
call :deploy_file "%~dp0models\qwen2.5-0.5b-instruct-q4_k_m.gguf" "qwen2.5-0.5b-instruct-q4_k_m.gguf"
goto dl_done

:dl_whisper
if not exist "%~dp0models" mkdir "%~dp0models"
echo.
echo [1/2] Downloading Whisper Tiny STT via curl...
if not exist "%~dp0models\ggml-tiny.en.bin" (
    curl -L --fail --output "%~dp0models\ggml-tiny.en.bin" "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin"
)
echo [2/2] Deploying model to /Documents/LLM Models...
call :deploy_file "%~dp0models\ggml-tiny.en.bin" "ggml-tiny.en.bin"
goto dl_done

:dl_sdm
if not exist "%~dp0models" mkdir "%~dp0models"
echo.
echo [1/2] Downloading BK-SDM-Tiny LCM Image Gen via curl...
if not exist "%~dp0models\bk-sdm-tiny-lcm.safetensors" (
    curl -L --fail --output "%~dp0models\bk-sdm-tiny-lcm.safetensors" "https://huggingface.co/nota-ai/bk-sdm-tiny-lcm/resolve/main/unet/diffusion_pytorch_model.safetensors"
)
echo [2/2] Deploying model to /Documents/LLM Models...
call :deploy_file "%~dp0models\bk-sdm-tiny-lcm.safetensors" "bk-sdm-tiny-lcm.safetensors"
goto dl_done

:dl_all
call :dl_qwen
call :dl_whisper
call :dl_sdm
goto dl_done

:dl_done
echo.
echo Starter models deployed successfully! Syncing BindX...
"%ADB%" shell "am broadcast -a org.bindx.runtime.ACTION_CONFIGURE_FOLDER -n %PKG_HUB%/.service.TestControlReceiver --es folder_uri 'file:///sdcard/Documents/LLM Models'" >nul 2>&1
"%ADB%" shell "am broadcast -a org.bindx.runtime.ACTION_RESCAN_MODELS -n %PKG_HUB%/.service.TestControlReceiver" >nul 2>&1
pause
goto menu

:reset_auth
call :check_device
if errorlevel 1 goto menu
echo.
echo ======================================================================
echo RESET APP AUTHORIZATIONS (Consent Sheet Test Flow)
echo ======================================================================
echo Clearing authorized apps database from BindX (preserving model files)...
"%ADB%" shell "run-as %PKG_HUB% rm -f /data/data/%PKG_HUB%/databases/bindx_daemon.db /data/data/%PKG_HUB%/databases/bindx_daemon.db-wal /data/data/%PKG_HUB%/databases/bindx_daemon.db-shm" 2>nul
"%ADB%" shell am force-stop %PKG_HUB%
echo.
echo BindX database and permissions reset! (Model GGUFs preserved)
echo Next time Spoke Chat or Smart Notes connects, the user consent bottom-sheet will be presented.
echo Launching BindX Daemon...
"%ADB%" shell am start -n %PKG_HUB%/.ui.MainActivity
pause
goto menu

:restart_emulator
echo.
echo ======================================================================
echo RESTART / UNFREEZE EMULATOR
echo ======================================================================
echo Terminating any hung emulator processes...
taskkill /f /im qemu-system-x86_64.exe >nul 2>&1
taskkill /f /im emulator.exe >nul 2>&1
timeout /t 2 /nobreak >nul
echo Launching fresh instance of AVD 'medium_phone'...
start "" "%EMULATOR%" -avd medium_phone
echo Waiting for emulator device to register with ADB...
"%ADB%" wait-for-device
echo Waiting for Android OS boot completion...
:restart_wait_loop
timeout /t 2 /nobreak >nul
"%ADB%" shell getprop sys.boot_completed 2>nul | findstr "1" >nul
if errorlevel 1 goto restart_wait_loop
set "TARGET_DEVICE="
set "ANDROID_SERIAL="
call :refresh_device_list
for /l %%i in (1,1,!DEV_COUNT!) do (
    echo !DEV_SER_%%i! | findstr /i "^emulator-" >nul && (
        set "TARGET_DEVICE=!DEV_SER_%%i!"
        set "TARGET_DESC=!DEV_TYPE_%%i%! - !DEV_MODEL_%%i!"
        set "ANDROID_SERIAL=!TARGET_DEVICE!"
    )
)
echo.
echo Emulator restarted successfully and set as active target: [!TARGET_DEVICE!]
pause
goto menu

:check_mock_listener
set "MOCK_LISTENER_RUNNING=0"
tasklist /FI "WINDOWTITLE eq BindX Mock Play Store Listener*" 2>nul | find /I "powershell.exe" >nul
if not errorlevel 1 set "MOCK_LISTENER_RUNNING=1"
exit /b 0

:toggle_mock_listener
call :check_mock_listener
if "!MOCK_LISTENER_RUNNING!"=="1" (
    echo.
    echo Stopping Mock Play Store Listener...
    taskkill /FI "WINDOWTITLE eq BindX Mock Play Store Listener*" /T /F >nul 2>&1
    echo Mock Play Store Listener stopped.
    pause
    goto menu
)
call :check_device
if errorlevel 1 goto menu
echo.
echo Starting Mock Play Store Listener for [!TARGET_DEVICE!]...
start "BindX Mock Play Store Listener" powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\mock_store_listener.ps1" -Serial "!TARGET_DEVICE!"
echo Mock Play Store Listener started in a new window.
echo Tap "Install" in Mock Play Store on the device to auto-install ^& launch.
pause
goto menu

:end
taskkill /FI "WINDOWTITLE eq BindX Mock Play Store Listener*" /T /F >nul 2>&1
echo Goodbye.
exit /b 0
