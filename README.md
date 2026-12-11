# LXstats

Android 上的 LX Music 本地听歌统计工具。

- 包名：`com.lxstats`；Android 8.0+
- 版本：`1.5`，versionCode `6`
- 保留原版图标、调试签名及 `lxstats.db` v5 数据结构

## 功能

- 今日、累计听歌时长、曲目排行、播放次数及明细
- 实时播放/暂停/缓冲状态
- 暂停、缓冲、拖动和过长采样间隔不计时；未知中断不补记
- CSV 导出：`daily.csv`、`tracks.csv`、`events.csv`、`diagnostics.csv`
- 前台通知、可选透明保活悬浮窗及无障碍保活
- 可选特权服务：Shizuku / 无线 ADB / Root 授权、连接及后台重连

只读取 LX Music 系列媒体会话，不读取屏幕，不执行自动点击，不采集音频，也不上传听歌记录。跨午夜的播放记录仍按会话开始日期归档。

## 使用

1. 在设置中开启系统「通知使用权」。
2. 开启「启用听歌统计」，在 LX Music 播放并核对时长增加。
3. 特权服务、无障碍保活和透明悬浮窗均为可选；普通通知使用权即可统计。
4. 按机型允许自启动、后台运行，避免被电池策略冻结。

特权连接后可主动提交统计权限授权，再返回系统设置核对。后台不会自动重授用户撤销的通知使用权。强制停止、撤销权限、系统限制和厂商冻结仍可能造成漏记。

默认导出路径为 `Download/lxstats/`；失败会回退到应用私有导出目录，界面显示实际位置。

## 工程

```text
app/                       应用配置、Manifest、图标、签名
core/src/main/java/        统计、界面、后台及特权运行代码
core/src/main/aidl/        特权启动桥 IPC
core/src/test/java/        统计与数据库测试
.github/workflows/         GitHub Actions
```

所有项目自身 Kotlin 类均位于 `com.lxstats` 下，后台运行代码位于 `com.lxstats.runtime`。旧工程副本、移植目录、压缩包和无用恢复实现已删除。

## GitHub 构建

推送到 `main`、创建以 `v` 开头的标签，或在 Actions 中手动运行 **Build and test APK**。

工作流执行源码预检、单元测试、Lint 和 `:app:assembleDebug`，成功后上传：

- `lx-music-stats-debug`：Debug APK
- `build-diagnostics`：构建日志和测试报告

`v*` 标签成功构建后发布 GitHub Release。未进行本地 Gradle 构建、提交或推送。

工具链：JDK 25、Gradle 9.8.2、AGP 9.5.0、Kotlin / Compose compiler 2.4.21、compileSdk 37、targetSdk 34。Gradle Wrapper JAR 和分发包哈希已经核对官方值；版本在官方仓库元数据中存在，完整解析与编译结果仍以 Actions 为准。

可在不构建的情况下运行预检：

```sh
python3 tools/check_project.py
```

## 覆盖安装和数据

保持原 `com.lxstats` 包名及公开 Debug 密钥，理论上可同签名覆盖安装并保留数据库；尚未真机验证。不同签名不能覆盖。升级前建议导出，不要直接卸载旧版，卸载会删除私有统计数据。

无障碍组件内部名称已统一为本应用命名，若升级后未连接，请在系统设置重新开启。公开调试密钥仅用于兼容 Debug 构建，不可用于正式市场签名。

## 许可

项目按 [GPL-3.0-only](LICENSE) 分发，原统计实现 MIT 许可见 [LICENSE-LXSTATS](LICENSE-LXSTATS)。第三方来源和必要署名集中保留在 [NOTICE.md](NOTICE.md)。