#!/system/bin/sh
# 在 Android 的 adb shell / Shizuku shell 中主动执行，只读诊断，不修改权限或启动服务。
# adb shell sh /data/local/tmp/collect_background.sh before > before.txt
# 手动只划掉 LXstats，保持 LX Music 有声；勿重开 LXstats，再执行 after。
# adb shell sh /data/local/tmp/collect_background.sh after > after.txt

label="${1:-snapshot}"
case "$label" in before|after|snapshot) ;; *) echo '参数仅支持 before / after / snapshot' >&2; exit 2 ;; esac

printf '\n== LXstats background snapshot: %s ==\n' "$label"
date '+%Y-%m-%d %H:%M:%S %z'
printf '\n== Device (no serial/account identifiers) ==\n'
for key in ro.product.brand ro.product.model ro.build.version.release ro.build.version.sdk ro.build.version.incremental; do
    printf '%s=' "$key"
    getprop "$key"
done
printf '\n== Uptime ==\n'
cat /proc/uptime
printf '\n== Relevant processes (absence may mean killed or not started) ==\n'
ps -A | grep -E 'com\.lxstats(:stats|:guard|:status|:listener)?([[:space:]]|$)|cn\.toside\.music' || echo 'No matching process; ps output may be restricted'
printf '\n== LXstats services (foreground/lifecycle) ==\n'
dumpsys activity services com.lxstats 2>&1
printf '\n== LXstats process exit history (may predate this test) ==\n'
dumpsys activity exit-info com.lxstats 2>&1
printf '\n== LXstats package version / stopped state ==\n'
dumpsys package com.lxstats 2>&1 | grep -E 'versionCode=|versionName=|User [0-9]+:|stopped=|not found|Unable|Permission Denial' || echo 'No matching package fields'
printf '\n== LXstats granted components / battery (only this app) ==\n'
for key in enabled_notification_listeners enabled_accessibility_services; do
    printf '%s: ' "$key"
    settings get secure "$key" 2>&1 | tr ':' '\n' | grep -F 'com.lxstats/' || echo 'not present / cannot read'
done
printf 'accessibility_enabled='; settings get secure accessibility_enabled 2>&1
dumpsys deviceidle whitelist 2>&1 | grep -F 'com.lxstats' || echo 'LXstats battery whitelist not found / cannot read'
printf '\n== LXstats alarm references (not a full system alarm dump) ==\n'
dumpsys alarm 2>&1 | grep -F 'com.lxstats' || echo 'No matching alarm references; may be restricted'
printf '\n== LXstats app operations ==\n'
cmd appops get com.lxstats 2>&1
printf '\n== Recent LXstats-tagged log (last 120 lines, not full system log) ==\n'
logcat -d -v threadtime -s LXstats:V LXstats-Runtime:V PrivKitServer:V '*:S' 2>&1 | tail -n 120
printf '\n== End ==\n'
printf '%s\n' 'This is a read-only snapshot. Inspect locally before sharing: song titles or crash messages may appear.'
printf '%s\n' 'ADB / Shizuku and USB charging can affect background behaviour; also repeat the test without them.'
