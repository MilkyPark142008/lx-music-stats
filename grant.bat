@echo off
REM One-time explicit grant. Never overwrite global listener/accessibility lists.
setlocal
set "PKG=com.lxstats"
where adb >nul 2>nul
if errorlevel 1 (
  echo adb not found.
  exit /b 1
)
adb get-state >nul 2>nul
if errorlevel 1 (
  echo Connect and authorize one device first. Set ANDROID_SERIAL for multiple devices.
  exit /b 1
)
echo [1/4] Grant WRITE_SECURE_SETTINGS
adb shell pm grant %PKG% android.permission.WRITE_SECURE_SETTINGS
if errorlevel 1 (
  echo Grant rejected. Check debugging security options or enable notification access manually.
  exit /b 1
)
set "SDK=0"
for /f "delims=" %%S in ('adb shell getprop ro.build.version.sdk') do set "SDK=%%S"
echo [2/4] Optional version-specific permissions
if %SDK% GEQ 33 adb shell pm grant %PKG% android.permission.POST_NOTIFICATIONS
if %SDK% LEQ 28 adb shell pm grant %PKG% android.permission.WRITE_EXTERNAL_STORAGE

echo [3/4] Battery whitelist
adb shell dumpsys deviceidle whitelist +%PKG%
echo [4/4] Open application
adb shell am start -n %PKG%/.MainActivity
echo Open Settings in LXstats and explicitly tap local registration to register services.
echo Permissions do not prove connection. Verify a new heartbeat or playback status.
echo You may instead enable notification access manually without the optional guard.
endlocal
