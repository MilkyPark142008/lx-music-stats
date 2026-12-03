#!/usr/bin/env bash
# 一次性授权。先按 README 完成无线调试配对与连接，再执行本脚本。
set -euo pipefail

PKG="com.lxstats"
SVC="$PKG/.StatsListenerService"

echo "[1/5] 当前已授权的监听器"
adb shell settings get secure enabled_notification_listeners || true

echo "[2/5] 授予通知监听权限"
if ! adb shell cmd notification allow_listener "$SVC"; then
  echo "    cmd 不可用，改用 settings 拼接（保留已有监听器）"
  CUR=$(adb shell settings get secure enabled_notification_listeners | tr -d '\r')
  if [[ -z "$CUR" || "$CUR" == "null" ]]; then
    NEW="$SVC"
  elif [[ "$CUR" == *"$SVC"* ]]; then
    NEW="$CUR"
  else
    NEW="$CUR:$SVC"
  fi
  adb shell settings put secure enabled_notification_listeners "$NEW"
fi

echo "[3/5] 通知权限（Android 13+）"
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb shell pm grant "$PKG" android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null || true

echo "[4/5] 加入电池优化白名单"
adb shell dumpsys deviceidle whitelist +"$PKG" || true

echo "[5/5] 启动 App 并校验"
adb shell am start -n "$PKG/.MainActivity" || true
adb shell settings get secure enabled_notification_listeners || true

echo
echo "完成。放一首 LX Music 后执行：bash selfcheck.sh，或打开 App 点「刷新」。"
