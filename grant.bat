@echo off
REM 一次性授权。先按 README 完成无线调试配对与连接，再执行本脚本。
setlocal
set "PKG=com.lxstats"
set "SVC=%PKG%/.StatsListenerService"

echo [1/5] 当前已授权的监听器
adb shell settings get secure enabled_notification_listeners

echo [2/5] 授予通知监听权限
adb shell cmd notification allow_listener %SVC%
if errorlevel 1 (
  echo    cmd 不可用，请改用 grant.sh 的拼接方式授权
)

echo [3/5] 通知权限（Android 13+）
adb shell pm grant %PKG% android.permission.POST_NOTIFICATIONS
adb shell pm grant %PKG% android.permission.WRITE_EXTERNAL_STORAGE 2>nul

echo [4/5] 加入电池优化白名单
adb shell dumpsys deviceidle whitelist +%PKG%

echo [5/5] 启动 App 并校验
adb shell am start -n %PKG%/.MainActivity
adb shell settings get secure enabled_notification_listeners

echo.
echo 完成。放一首 LX Music 后打开 App 点「刷新」查看自检信息。
endlocal
