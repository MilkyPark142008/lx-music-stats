#!/usr/bin/env bash
# 仅主动的一次性授权；不读取/覆盖全局服务列表，登记交给 App 用户操作。
set -u
PKG="com.lxstats"
command -v adb >/dev/null 2>&1 || { echo "未找到 adb"; exit 1; }
adb get-state >/dev/null 2>&1 || { echo "请先连接并授权一台设备（多设备请设置 ANDROID_SERIAL）"; exit 1; }

echo "[1/4] 授予写入安全设置权限"
if ! adb shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS; then
  echo "授权被拒绝；请检查开发者选项的调试安全设置，或直接手动开启通知使用权。"
  exit 1
fi
sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
echo "[2/4] 按 Android 版本尝试通知/公共目录权限"
if [[ "$sdk" =~ ^[0-9]+$ ]]; then
  if (( sdk >= 33 )); then adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true; fi
  if (( sdk <= 28 )); then adb shell pm grant "$PKG" android.permission.WRITE_EXTERNAL_STORAGE || true; fi
fi

echo "[3/4] 尝试电池优化白名单"
adb shell dumpsys deviceidle whitelist +"$PKG" || true

echo "[4/4] 打开应用"
adb shell am start -n "$PKG/.MainActivity" || true
echo "请进设置与权限，主动点一次「本机补全」登记监听器与可选守护。"
echo "高级权限不等于服务已连接；请检查播放状态/新心跳。"
echo "也可在系统中只开启通知使用权，不开启可选无障碍守护。"