# LXstats · LX Music 听歌时长统计

独立安装的 Android 应用，通过标准媒体会话接口记录 LX Music 的实际播放时间、曲目和播放次数。**不修改、不重编译 LX Music，也不收集音频、歌词、屏幕内容或上传统计数据。**

- 应用：LXstats；包名：`com.lxstats`
- Android 8.0+，当前版本 `1.3` / versionCode `4`
- 构建方式：**GitHub Actions**，无需在手机或本地配置构建环境
- 修改说明：[BUGFIXES.md](BUGFIXES.md)

## 1. 工程位置与提交

**仓库根目录就是工程根目录**，应直接包含 `app/`、`gradle/`、`gradlew` 和 `.github/workflows/build.yml`。

工作区曾包含一个 `lx-music-stats/` 嵌套旧工程。它保留原样，已加入 `.gitignore`，不会用于本次构建。**不要进入该子目录修改、提交或构建**；也不要只上传子目录里的旧文件。

现有远端：`https://github.com/MilkyPark142008/lx-music-stats.git`。
在根目录提交代码（这不是本地构建）：

```bash
git status
git add .
git commit -m "fix: stabilize background recovery and playback timing"
git push origin main
```

必须一起提交新增 Kotlin 源码、测试、`tools/` 和隐藏目录 `.github/`。`app/debug.keystore` 与 `gradle/wrapper/gradle-wrapper.jar` 已纳入版本控制，不应漏传。

## 2. 在 GitHub 构建和下载 APK

工作流：`.github/workflows/build.yml`，名称 **Build and test APK**。

| 操作 | 结果 |
|---|---|
| push 到 `main` | 预检、单元测试、Lint、Debug APK |
| 向 `main` 提 PR | 相同检查，仅只读权限，不发布 |
| Actions → Build and test APK → Run workflow | 手动触发 |
| push `v*` 标签 | 检查成功后单独发布 Release，并附 APK |

下载路径：仓库 **Actions → 对应成功运行 → Artifacts → `lx-music-stats-debug`**。解压后安装 `app-debug.apk`。

诊断制品 **`build-diagnostics`** 包含 Gradle 日志、单元测试结果和 Lint 报告。失败时先打开失败步骤，再下载该制品；SDK/预检阶段失败可能还没有 Gradle 日志。

标签发版（先确保 main 构建通过）：

```bash
git tag v1.3.0
git push origin v1.3.0
```

GitHub runner 使用 JDK 17、Android SDK 34、Gradle wrapper 8.2。工作流修复 wrapper 执行位/CRLF，并单独处理 `yes | sdkmanager` 的 SIGPIPE，不把 `yes` 的 141 退出码误当 SDK 安装失败。

**APK 使用仓库内固定的公开调试密钥，可覆盖同签名的旧版 `com.lxstats`。该密钥不能用于正式发布或市场上架。** 若原 APK 来自其它签名，不能直接覆盖；卸载会清空私有数据库，先导出备份。

## 3. 首次使用

1. 安装 APK，手动打开 LXstats 一次。
2. 进入「设置与权限」，在系统中开启 **通知使用权**（核心必需权限）。
3. 允许显示通知，将电池策略设为无限制/忽略优化，并按机型允许自启动和后台活动。
4. 在 LX Music 播放歌曲；首页应显示 `PLAYING`、曲目以及递增的听歌时间。

通知使用权允许应用访问系统媒体会话。仅打开普通通知权限不能替代它。
Android 13+ 拒绝普通通知权限不代表前台服务必然启动失败，但会隐藏通知栏入口，建议允许。
侧载应用若权限页被限制，请按系统提示进入应用详情允许受限制的设置；本应用不承诺绕过系统安全限制。

### 可选：高级授权（Shizuku / ADB）

普通通知使用权即可记录，**不强制要求 Shizuku 或无障碍**。

高级授权仅用于用户主动点击「一键授权 / 本机补全」时登记监听器与可选守护，并尝试通知权限和电池白名单：

- Shizuku 已启动并授权 LXstats 后，点一次顶部按钮。
- 或电脑执行 `grant.sh` / Windows `grant.bat`；然后回 App 点「本机补全」。
- 权限 `WRITE_SECURE_SETTINGS` 通常保留到卸载或手动撤销，之后不需要 Shizuku 保持在线。
- **高级权限有效、服务已登记、服务已连接是三种不同状态。** 必须以实际心跳/播放显示判断是否恢复。
- 点击「本机补全」是明确的重新登记操作，可能重新开启该监听器和可选守护；不想开启守护请使用系统手动通知使用权路径。

可选无障碍守护不读取屏幕内容、不点击、不执行手势，只提供一个系统绑定的恢复入口。是否开启在系统无障碍设置中由用户决定。

## 4. 后台实现与恢复边界

计时引擎是独立 `:stats` 进程中的 sticky 前台服务，**不依赖首页保持打开**。通知监听器只是入口，短暂重绑不会直接结算歌曲或重置累计。

- 每秒查询媒体会话并提交统计/明细，播放时使用有超时的局部唤醒锁，暂停释放。
- 心跳使用数据库在主进程、计时进程与可选 `:guard` 之间传递，并同时检查 uptime 和墙钟时间。
- 可选守护每 15 秒检查，周期闹钟约 15 分钟；检查本身不重新排期，避免频繁心跳无限推迟闹钟。广播到达后续约周期；**非精确闹钟可能被系统延迟**。
- 恢复尝试跨进程用文件锁协调，自动尝试至少相隔 60 秒。
- 划掉任务 / 监听断开后的短期闹钟携带有限复查次数，被节流时按剩余冷却时间登记复查，最多附加两次，不无限快速拉起。
- 引擎仍运行但媒体访问失效时，自行节流请求重绑，不依赖打开首页或开启无障碍。
- 首页和通知区分「媒体声称播放」与「已确认有效计时」；首页显示最近心跳、最近有效计时和历史后台事件。
- 后台只请求标准 `NotificationListenerService.requestRebind`，**不再反复“关→开”安全设置，也不补回被用户关闭的授权**。
- 撤销通知使用权后计时停止、守护闹钟取消。强制停止后通常需要用户再次打开 App。

「立即重新连接」会请求启动/重绑、显示日志，并等待操作之后的新心跳。仅有旧的在线状态或 API 调用成功不会直接显示“已恢复”。

**独立进程、前台通知、无障碍、高级授权都不能保证所有 ROM 永不杀后台。** 系统冻结或进程不运行时不会根据过期 PLAYING 状态虚构停机期间的听歌时间。标准重绑失败时请手动关闭再开启通知使用权，并检查电池策略。

厂商私有自启动页面会随 ROM 更新变动。设置页提供多入口跳转与应用详情回退，显示“已识别·需确认”而不是假装读取了厂商开关。未知机型也不意味着没有后台限制。

## 5. 统计口径与导出

- 计实际墙钟播放时间，不按倍速倍增；暂停、缓冲、零速、明显拖动进度和超长采样间隔不计。
- 曲尾末拍按剩余真实时间封顶，曲尾过期 PLAYING 不无限累计。
- 同曲循环尽量单独计次；拖动与循环边界仅能依据播放器暴露的信息保守判断。
- 同名同歌手的歌曲合并；目前只针对本机 LX Music 系列包。
- **一轮播放跨午夜仍按开始日期归属**，不是按午夜拆分的严格日历统计。
- 每拍在同一事务更新日统计、曲目累计和明细；短时间同曲恢复不重复计次，也不补记停机时段。

首页「导出 CSV」写入 `Download/lxstats/`：

- `daily.csv`：按日秒数
- `tracks.csv`：按曲秒数、次数
- `events.csv`：每次播放明细
- `diagnostics.csv`：最近 100 条后台事件（服务启动/划掉任务/连接变化/恢复请求/中断与恢复），用于排查漏记，不是听歌时长明细。

Android 10+ 使用 MediaStore，无需存储权限；Android 9 及以下需要公共目录权限。公共目录失败会回退到应用外部私有 Documents/export 或内部备用目录，提示会显示位置。CSV 是导出备份，本版本没有导入功能。

数据库 v5 升级只新增有效计时字段与诊断表，保留旧统计和播放明细。旧版本有效计时字段默认 0，不捏造历史时间。早期 `com.example.lxstats` 与当前包不同，不能覆盖安装，也不会自动迁移其数据库。

## 6. 验证与仍待确认项

新增回归测试涵盖计时边界、组件列表精确匹配、恢复节流、事务一致性、恢复不重复计次、有效计时状态、诊断保留和旧数据库升级。**这些 Kotlin/Robolectric 测试由 GitHub Actions 执行。**

本次改动未执行本地 Gradle 构建或安装；轻量文件预检不代表编译/运行成功。推送后请以 Actions 结果为准，并至少在目标手机验证：

1. 播放 1 分钟 → 返回桌面继续 10 分钟。
2. **单独划掉 LXstats（不是一键清理），确认 LX Music 持续有声，10 分钟后核对累计；再做划掉后锁屏播放 30 分钟。**
3. 暂停 2 分钟不增加，恢复和后台切歌正确累计；再检查同曲循环、倍速与拖动。
4. 关闭通知使用权，确认不再计时且不会自动重新开启。
5. 重新开启权限，点重连，确认出现新心跳及后续有效计时。
6. 重启手机、覆盖升级 APK、导出四份 CSV，确认已有数据保留。

针对 iQOO 15 / OriginOS 7：在系统 / i管家中确认 LXstats 自启动及允许后台运行 / 后台耗电策略（名称以实际设备为准）。先不依赖最近任务锁定做划掉验收；锁定仅做清理行为对照。若仍漏记，重新打开后立即导出 `diagnostics.csv` 并提供测试起止时间。`TASK_REMOVED` 后的 `SAMPLING_GAP`、`RECORDING_GAP`、`PROCESS_EXIT` 与恢复请求可帮助区分调度中断、服务重建、系统退出摘要和重连失败，但不能据此承诺所有 ROM 不杀后台。

### 可选：划掉前后只读快照

不需要电脑也可以先用首页事件与 `diagnostics.csv` 排查。如仍不能定位，可在主动连接 ADB 后使用 `tools/collect_background.sh`（不构建、不改权限、不启动/停止应用）：

```bash
adb push tools/collect_background.sh /data/local/tmp/collect_background.sh
# LX Music 播放、LXstats 正在记录时：
adb shell sh /data/local/tmp/collect_background.sh before > before.txt
# 手动单独划掉 LXstats，保持音乐播放；等待 1～2 分钟，期间不要重开 LXstats：
adb shell sh /data/local/tmp/collect_background.sh after > after.txt
```

它只输出设备型号/系统版本、相关进程、LXstats 服务/退出摘要/包状态/闹钟引用/AppOps 和少量 LXstats 标签日志，不上传、不读取其他应用通知正文。部分 ROM 会拒绝命令，此时保留错误即可；`stopped=true`、退出摘要或 PID 消失只是线索，需结合前后时间判断。日志可能包含歌名或异常信息，分享前自行检查。ADB、Shizuku、USB 充电会影响系统后台行为，最终还要断开它们复测。

Android 12+ 后台启动限制、Android 14 `specialUse` 前台服务和厂商省电行为需真机验证。Shizuku API 固定 13.1.5，使用旧进程接口的反射；未来升级应迁移到受支持的 UserService。

工作区没有独立的“市场”业务模块。如准备上架应用市场，必须另外审查无障碍守护用途、前台服务申报、目标 SDK 与正式签名。

## 许可

[MIT](LICENSE)，维护者 [MilkyPark142008](https://github.com/MilkyPark142008)。工程不包含 LX Music 的代码、音源或音频资源。