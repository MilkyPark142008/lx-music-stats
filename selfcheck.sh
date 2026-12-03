#!/usr/bin/env bash
# 放一首 LX Music 后执行，确认媒体会话吐出的字段
echo "== LX Music 媒体会话 =="
adb shell dumpsys media_session | grep -A 60 'cn.toside.music.mobile' || \
  echo "未发现活跃会话：请先在 LX Music 播放一首歌，再重跑本脚本"
