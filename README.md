# LXstats · LX Music 听歌时长统计

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" alt="LXstats 图标" />

**应用名：LXstats　包名：`com.lxstats`　维护者：[MilkyPark142008](https://github.com/MilkyPark142008)**

原 `lyswhut/lx-music-mobile` **不改动、不重编译**。本 App 单独安装，记录听歌时长、歌名/歌手、播放次数。

图标为紫色底 + 白色「音符 + 计时环 + 统计柱」，提供 mdpi~xxxhdpi 全密度 PNG 与 Android 8+ 自适应图标（`mipmap-anydpi-v26`），另有圆形图标。设计稿已抠掉 AI 水印，前景层透明，可直接用于主题图标。

本仓库已配好 GitHub Actions：push 上去自动构建 APK，打 `v*` 标签自动发 Release 附上安装包。

---

## 零、从旧版本升级（重要）

早期版本包名是 `com.example.lxstats`、显示名「听歌统计」。**本版改成 `com.lxstats`、显示名 `LXstats`，等于一个全新应用，无法覆盖安装**，Android 会把它当成两个 App：

1. 在**旧版**里点「导出 CSV」把数据备份到 `Download/lxstats/`
2. 卸载旧版：`adb uninstall com.example.lxstats`（或在系统设置里卸载，避免桌面出现两个图标）
3. 安装本版 APK
4. **重新授权一次**：进 App →「设置与权限」→「Shizuku 一键授权」（或手动开通知使用权、通知权限、电池白名单）
   - 权限、电池白名单、通知使用权都是**按包名**记的，换包名后旧授权不会带过来
   - 旧的 `com.example.lxstats/.StatsListenerService` 会残留在系统监听器列表里，不影响新包，可忽略
5. 自启动管理里现在按 **LXstats** 就能找到本应用

> 之前导出的 CSV 仍然有效，可当历史记录留存；新 App 的数据库从零开始计。

---

## 一、上传到 GitHub

先在 GitHub 网页新建一个**空仓库**（不要勾选 "Add a README file" / LICENSE，避免冲突），然后：

```bash
cd lx-music-stats
git init
git add .
git commit -m "init: LXstats"
git branch -M main
git remote add origin https://github.com/MilkyPark142008/lxstats-mobile.git
git push -u origin main
```

> 若 Actions 报 `Permission denied: ./gradlew`，补一条：
> `git update-index --chmod=+x gradlew && git commit -m "fix wrapper permission" && git push`

### 仓库已经建好（已有 Initial commit / README）

不要 `git init` 后直接推，会被告知 non-fast-forward。改成先 clone，再把工程内容（含隐藏文件）覆盖进去：

```bash
git clone https://github.com/MilkyPark142008/lxstats-mobile.git
cd lxstats-mobile
unzip /路径/到/lx-music-stats.zip
cp -a lx-music-stats/. .          # 末尾的 /. 会连 .github / .gitignore 一起复制
rm -rf lx-music-stats             # 删掉解压出来的子目录
git add -A
git commit -m "feat: 完整工程 + Actions 自动构建"
git push origin main
```

## 二、GitHub 自动出包

`.github/workflows/build.yml` 已配置：

| 触发 | 结果 |
|---|---|
| push 到 main / PR | 自动构建，产物在 Actions → 该次运行 → **Artifacts** → `lx-music-stats-debug` |
| 打 `v1.0` 之类标签 | 额外自动建 **Release**，直接附上 `app-debug.apk` |
| Actions 页点 Run workflow | 手动构建一次 |

发版命令：

```bash
git tag v1.0 && git push origin v1.0
```

下载到电脑后改名为 `lx-music-stats.apk` 即可安装。仓库内 `app/debug.keystore` 保证每次 CI 构建签名一致，覆盖安装不会提示签名冲突。

### Actions 构建报错排查

新版 workflow 已内置**预检 + 完整日志输出**，先按下面顺序看：

| 日志里的关键字 | 原因 | 处理 |
|---|---|---|
| `Permission denied: ./gradlew` | 仓库里 `gradlew` 丢了可执行位（Windows 提交 / zip 解压后重新 add 最常见） | workflow 已自动 `chmod +x gradlew`；本地也可 `git update-index --chmod=+x gradlew && git commit -m "fix wrapper" && git push` |
| `Could not download gradle-8.2-bin.zip` / `Read timed out` | wrapper 下载超时 | 已把 `gradle-wrapper.properties` 的 `networkTimeout` 从 10 秒放宽到 60 秒 |
| `Could not find or load main class org.gradle.wrapper.GradleWrapperMain` | `gradle/wrapper/gradle-wrapper.jar` 没推上去 | 预检会直接报「缺少文件」；重新完整覆盖工程 |
| `Keystore file ... debug.keystore not found` | 漏传 `app/debug.keystore`（**它故意不在 .gitignore 里**） | 完整覆盖工程后重新 push |
| `缺少文件：...` | 只推了部分文件，或漏了隐藏目录 | 必须用 `cp -a lx-music-stats/. .`，把 `.github/`、`.gitignore`、`gradle/` 一起带过去 |
| `SDK location not found` | SDK 没装好 | workflow 已显式装 `platform-tools` + `platforms;android-34` + `build-tools;34.0.0` |
| `Wrong version in preinstalled sdkmanager` + `7 of 8 SDK package licenses not accepted` + `Review licenses that have not been accepted (y/N)?` | `android-actions/setup-android@v3` 嫌 runner 预装的 cmdline-tools 20.0 版本不对，自己下载旧版 16.0，然后**内部的 `--licenses` 没人喂 `y`**，卡在交互提示 | 已**彻底删掉 setup-android@v3**：GitHub runner 本来就带完整 SDK，现在直接写许可证文件 + 用预装 sdkmanager 静默装缺失包，零交互 |
| `Keystore was tampered with, or password was incorrect` / `Invalid keystore format` | `debug.keystore` 是 PKCS12，AGP 默认按 JKS 读 | `app/build.gradle.kts` 已显式 `storeType = "PKCS12"` |

失败时 Actions 会额外产出 `build-failure-log` 制品，里面是完整 Gradle 输出，可直接下载。

> **重点**：zip 解压后请连隐藏文件一起覆盖，别只拖可见文件到仓库里。执行 `git ls-files | grep -E 'gradlew|debug.keystore|build.yml'` 确认这三个都在仓库里。

## 三、安装 + 授权（三选一）

```bash
adb install -r app-debug.apk
```
也可以直接把 APK 传到手机点开安装。装包本身不需要无线调试。

> **无线调试在手机「设置 → 开发者选项」里，不在 App 里。** App 首页是「刷新」「导出 CSV」「设置与权限」；权限与 Shizuku 授权都集中在「设置与权限」页。

### 方式 A：Shizuku 一键授权（推荐，全程手机端、不用电脑）

Shizuku 用无线调试以 shell 身份运行，本 App 借它把权限一次性写进系统设置。

1. 手机装 **Shizuku**（官方版，建议 v13.6.0+）
2. 设置 → 关于手机 → 版本号连点 7 次 → 开发者选项 → 打开「**USB 调试**」和「**无线调试**」
3. 打开 Shizuku → 「**通过无线调试启动**」→ 配对
   - 进系统「无线调试 → 使用配对码配对设备」
   - 把 6 位配对码填进 **Shizuku 的通知**里
   - 配对只需一次，之后回 Shizuku 点「启动」，显示「正在运行」
4. 打开「LXstats」→ 点「**设置与权限**」→ 点「**Shizuku 一键授权**」→ Shizuku 弹窗点「允许」
5. 按钮下方会逐条打印执行结果，最后出现 `✅ 授权完成` 即可

**关键点**：权限写进 `Settings.Secure` 后是**持久的**，所以 Shizuku 只用这一次。授权完可以关掉无线调试、甚至卸载 Shizuku，手机重启也不用重新授权。Shizuku 服务本身每次重启会停，但那跟统计 App 无关。

> 限制：需 Android 11+；ColorOS / 部分 MIUI 可能卡在配对，可改用方式 B 或 C。

### 方式 B：电脑 adb 跑一次脚本

手机：开发者选项 → 无线调试 → 使用配对码配对；记下**配对页 IP:端口**和**无线调试主页另一组 IP:端口**（两个端口不同）。

```bash
adb pair <配对页IP:端口>          # 输入 6 位配对码
adb connect <主页IP:端口>
adb devices
bash grant.sh                      # Windows：grant.bat
```

### 方式 C：完全不开无线调试，系统设置里点一次

设置 → 通知 / 特殊应用权限 → **通知使用权（设备与通知）** → 勾选「LXstats」。
Android 13+ 再允许通知权限即可。最简单、零依赖，adb 与 Shizuku 都只是把这一步自动化。

### 授权后

放一首 LX Music → 打开 App，自检区出现歌名与 `PLAYING`，概览里的「今日」会每秒上涨即生效。
若发现不记录：进「设置与权限」逐项看状态徽标，把标红的项点开设置；尤其确认电池为「无限制」。

**几个已知现象**

- 「当前监听器」里显示的是 `com.lxstats/com.lxstats.StatsListenerService`（完整类名），而我们写入的是 `com.lxstats/.StatsListenerService`（短形式）。系统会自动规范化，**属正常**，早期版本曾因此误报「未写入成功」，现已按包名 + 类名解析判定。
- 权限刚写入时系统不会自动重绑通知监听服务，可能出现所有计数为 0。新版会在授权成功后调用 `requestRebind` 主动重绑；若仍是 0，**强制停止本 App 再打开**一次，或去「通知使用权」把开关关掉再打开。
- 华为 / 荣耀 / HarmonyOS：通知使用权若自动写入不生效，去 设置 → 特殊访问权限 → 通知使用权 → 勾选「LXstats」。自启动不用手动找，进「设置与权限」点自动适配的入口即可。

## 四、开始记录

在 LX Music 放一首歌 → 打开「LXstats」，自检区出现歌名与 `PLAYING` 即生效。

首页是 Material 3 风格卡片：**今日 / 累计 / 播放次数**概览、当前播放曲目与「本首已记」实时秒数、按日列表、按曲 TOP、会话自检。

> **界面每秒自动刷新**，播放时停留在页面里也会看到秒数往上涨，不用退出重进。服务每拍（1 秒）落盘一次，所以「今日 / 累计」是真实同步的，不再需要等 10 秒或切歌才结算。
>
> 只能从权限生效那一刻开始记，之前的历史补不回来。

### 设置与权限（首页「设置与权限」按钮）

一页集中列出本 App 需要的全部权限，每项显示**当前状态**并带「前往系统设置 →」一键跳转：

| 项目 | 跳转目标 |
|---|---|
| 通知使用权（最关键） | 通知使用权详情页 / 通用列表 |
| 通知权限（Android 13+） | 应用通知设置 |
| 忽略电池优化 | 电池优化白名单 |
| 自启动 / 后台运行 | **按机型自动匹配厂商私有页面** |
| 应用详情 | 权限、通知、存储、强制停止 |

状态在每次回到设置页时重新检测。Shizuku 一键授权也移到这一页，授权日志与执行结果直接显示。打开失败会自动回退到应用详情页。

### 自启动：按机型自动适配（不用自己找）

「自启动 / 后台运行」没有标准系统接口，各 ROM 都是私有 Activity。`AutoStartRouter.kt` 会**先看手机里装了哪个系统管家、再看 `Build.BRAND/MANUFACTURER/MODEL`**，自动识别并生成一组按成功率排序的候选入口；点一次按钮会**自动逐个尝试**，某个入口被系统拦下就换下一个，全都不行才自动落到应用详情。

卡片上会直接显示：

- **已适配 · 华为 / 小米 / OPPO…** 徽标
- 该 ROM 里这个开关叫什么（应用启动管理 / 自启动管理 / 后台管理…）
- 进去之后具体点哪几步（含"允许自启动 / 关联启动 / 后台活动"这类勾选项）
- 识别依据与可用入口数

覆盖：华为 EMUI/HarmonyOS、荣耀 MagicOS（含 `com.hihonor.*` 新包）、小米/Redmi/POCO MIUI·HyperOS、OPPO/realme/一加 ColorOS、一加 OxygenOS、vivo/iQOO OriginOS·FuntouchOS、魅族 Flyme、三星 One UI、华硕、乐视、中兴/努比亚、联想、锤子、Nokia、HTC。原生 Android / Pixel 会显示「无需单独设置」并跳到电池设置。

> 两个按钮：「前往×× →」从第一个候选开始；「打不开？换下一个入口」接着上次的位置继续试。
>
> 为了让 Android 11+ 能查到这些系统管家包，`AndroidManifest.xml` 里已用 `<queries>` 精确声明全部厂商包名，没有申请 `QUERY_ALL_PACKAGES`。
>
> 已知拦截：荣耀 MagicOS 8 / HarmonyOS NEXT 的部分管家页面要求签名级 `START_MODULE_UI` 权限，第三方 App 跳不进去。此时会自动换下一个候选（如管家主页），卡片里也写了手动路径，不会让你瞎找。

### 为什么之前在「开机自启动」里根本找不到这个应用

两个原因，本版都已修掉：

1. **列表里没有条目**：国产 ROM 的「自启动管理」通常只列出**注册了 `BOOT_COMPLETED` 开机广播**的应用。旧版是纯通知监听服务，没有开机接收器，所以列表里压根不显示它，自然无从勾选。本版新增 `RECEIVE_BOOT_COMPLETED` 权限 + `BootReceiver`，开机时若通知使用权已开就主动 `requestRebind` 重新绑定监听服务（不会弹界面、不会偷偷常驻，允许与否仍由用户决定）。
2. **名字对不上**：旧版显示名是「听歌统计」、包名 `com.example.lxstats`，按 LXstats 找当然找不到。本版显示名 **LXstats**、包名 `com.lxstats`，列表里按 L 找即可。

> 部分厂商（尤其华为）的「应用启动管理」本来会列出全部应用，只是名字不对；小米 / OPPO / vivo 则多是第 1 种情况。两头都堵上了。
>
> **装完请先手动打开一次 LXstats**：Android 从 3.1 起新装应用处于 stopped 状态，没被启动过不会收到开机广播。打开一次后再去自启动列表里找，条目才稳定出现。

> 视觉说明：Material 3 采用**零第三方依赖的原生实现**（圆角卡片、filled / tonal / outlined 按钮、状态徽标、浅色/深色双主题随系统切换），因此手工构建链与 Gradle / Actions 构建产物一致。若要换成官方 Material Components 控件，需自行引入 `com.google.android.material` 并改写布局。

导出：点「**导出 CSV**」→ 文件写到手机 **`Download/lxstats/`**（文件管理里「下载 → lxstats」直接可见，不需要权限）。

取到电脑：
```bash
adb pull /sdcard/Download/lxstats/ ./lxstats-out/
```
也可以直接在手机上用 WPS / 表格 App 打开，或分享出去。

得到 `daily.csv`（按日）、`tracks.csv`（按曲）、`events.csv`（每次切歌明细），时长单位为秒。重复导出会**覆盖**同名文件，不会生成 `daily(1).csv` 副本。

> 极少数 ROM 若公共目录写入失败，会自动退回 `Android/data/com.lxstats/files/Documents/export/`，Toast 会提示备用路径。

可选字段自检：放一首歌后执行 `bash selfcheck.sh`。

## 五、本地手动构建（备选）

```bash
./gradlew assembleDebug     # Windows：gradlew.bat assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

需要 JDK 17 + Android SDK 34。也可用 Android Studio 直接打开本目录。
包名固定 `com.lxstats`，改名需同步修改 `grant.sh` / `grant.bat` 与 README 中的路径。

## 六、已内置的统计口径（无需配置）

真实播放秒数；暂停、缓冲、拖动进度、切歌跳转不计；倍速按真实时间；锁屏后台照算；跨午夜按开始那天归；没播完按实听算；同一首重复播放分别计次。

## 七、已知限制

- 系统冻结后台服务时会漏记：进「设置与权限」打开电池白名单，并按机型打开自启动 / 允许后台活动
- 厂商私有自启动页可能被 ROM 升级改类名或加签名权限拦截；此时「换下一个入口」会继续尝试，最终自动回退应用详情，卡片里同时写有手动路径
- 媒体会话若不带歌曲总时长，只影响自检显示，不影响时长统计
- 只按「歌名 + 歌手」区分曲目，同名歌会合并；只记录本机 LX Music 的播放
- 统计数据仅存本机私有数据库；导出的 CSV 写到 `Download/lxstats/`。不存音频、封面、歌词，不联网上传
- `app/debug.keystore` 是公开调试密钥，仅用于保证 CI 签名一致，**不要用于正式发布**
- Shizuku API 锁定在 **13.1.5**：该版本把 `newProcess` 设为 private，`ShizukuAuth.kt` 通过反射调用。升级 Shizuku 依赖前需重新核对方法签名，否则「一键授权」会失效（方式 B / C 不受影响）
- Gradle 构建会从 Maven Central 拉取 `dev.rikka.shizuku:api` 与 `provider`，Actions 无需额外配置

## 八、许可与说明

见 `LICENSE`（MIT，署名 MilkyPark142008）。
本工程不包含 LX Music 项目的任何代码、资源或音源脚本，仅通过 Android 标准媒体会话接口读取播放状态；LX Music 本身的协议请见其原仓库。
