package com.lxstats

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * 按手机品牌 / ROM 自动识别「自启动 · 关联启动 · 后台运行」设置页。
 *
 * 这些页面都是厂商私有 Activity，名字随 ROM 版本变化，且部分新系统（MagicOS 8、
 * 新版厂商系统）会要求签名级权限导致第三方跳不进去。
 * 因此策略是：按已装系统包 + Build 品牌识别 → 生成多个候选 → 逐个尝试启动 → 全部失败回退应用详情。
 */
object AutoStartRouter {

    data class RomInfo(
        val brand: String,          // 展示给用户的品牌名
        val page: String,           // 该 ROM 里这个开关叫什么
        val steps: String,          // 进去之后怎么点
        val candidates: List<Intent>,
        val detection: String,      // 识别依据，方便排查
        val noNeed: Boolean = false // 原生 Android 没有这一项
    )

    private fun pkg(pm: PackageManager, name: String): Boolean = try {
        pm.getApplicationInfo(name, 0)
        true
    } catch (e: Throwable) {
        false
    }

    private fun c(pkgName: String, cls: String): Intent =
        Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setComponent(ComponentName(pkgName, cls))

    private fun launcher(pm: PackageManager, pkgName: String): Intent? = try {
        pm.getLaunchIntentForPackage(pkgName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    } catch (e: Throwable) {
        null
    }

    private fun brandText(): String =
        "${Build.BRAND}/${Build.MANUFACTURER}/${Build.MODEL}".lowercase(java.util.Locale.ROOT)

    private fun has(brand: String, vararg keys: String): Boolean =
        keys.any { brand.contains(it) }

    fun detect(context: Context): RomInfo {
        val pm = context.packageManager
        val b = brandText()
        val MIUI = pkg(pm, "com.miui.securitycenter")
        val HONOR_NEW = pkg(pm, "com.hihonor.systemmanager") || pkg(pm, "com.hihonor.devicemanager")
        val HUAWEI = pkg(pm, "com.huawei.systemmanager")
        val COLOROS = pkg(pm, "com.coloros.safecenter") || pkg(pm, "com.oppo.safe") ||
                pkg(pm, "com.coloros.oppoguardelf")
        val ONEPLUS = pkg(pm, "com.oneplus.security")
        val VIVO = pkg(pm, "com.vivo.permissionmanager") || pkg(pm, "com.iqoo.secure")
        val MEIZU = pkg(pm, "com.meizu.safe")
        val SAMSUNG = pkg(pm, "com.samsung.android.sm") || pkg(pm, "com.samsung.android.lool")
        val ASUS = pkg(pm, "com.asus.mobilemanager")
        val LETV = pkg(pm, "com.letv.android.letvsafe")
        val ZTE = pkg(pm, "com.zte.heartyservice")
        val LENOVO = pkg(pm, "com.lenovo.security")
        val SMARTISAN = pkg(pm, "com.smartisanos.security")
        val NOKIA = pkg(pm, "com.evenwell.powersaving.g3")
        val HTC = pkg(pm, "com.htc.pitroad")

        val detection = "BRAND=${Build.BRAND} MANUFACTURER=${Build.MANUFACTURER} MODEL=${Build.MODEL}"

        // ---- 按实际装了哪个系统管家优先，比只看品牌字符串更准 ----
        if (MIUI || has(b, "xiaomi", "redmi", "poco", "miui")) {
            return RomInfo(
                "小米 / Redmi / POCO（MIUI·HyperOS）", "自启动管理",
                "安全中心（手机管家）→ 授权管理 / 应用管理 → 自启动管理 → 找到「LXstats」打开开关。\n" +
                    "HyperOS 若找不到，再在「省电与电池 → 后台配置」把本 App 设为「无限制」。",
                listOfNotNull(
                    c("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                    c("com.miui.securitycenter", "com.miui.securitycenter.MainActivity"),
                    c("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsContainerManagementActivity"),
                    launcher(pm, "com.miui.securitycenter"),
                    launcher(pm, "com.miui.powerkeeper")
                ), detection
            )
        }

        if (HONOR_NEW || has(b, "honor", "hihonor")) {
            return RomInfo(
                "荣耀（MagicOS）", "应用启动管理",
                "手机管家 → 应用启动管理 → 找到「LXstats」→ 关掉「自动管理」，改为手动管理并勾选：\n" +
                    "允许自启动 / 允许关联启动 / 允许后台活动。\n" +
                    "MagicOS 8+ 可能拦截第三方跳转，打不开就点「换下一个入口」，或按上面路径手动进手机管家。",
                listOfNotNull(
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
                    c("com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"),
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.bootstart.BootStartActivity"),
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.mainscreen.MainScreenActivity"),
                    c("com.hihonor.devicemanager", "com.hihonor.devicemanager.mainscreen.MainScreenActivity"),
                    launcher(pm, "com.hihonor.systemmanager"),
                    launcher(pm, "com.hihonor.devicemanager"),
                    launcher(pm, "com.huawei.systemmanager")
                ), detection
            )
        }

        if (HUAWEI || has(b, "huawei", "harmony", "emui")) {
            return RomInfo(
                "华为（EMUI / HarmonyOS）", "应用启动管理",
                "手机管家 → 应用启动管理 → 找到「LXstats」→ 关闭「自动管理」，手动勾选：\n" +
                    "允许自启动 / 允许关联启动 / 允许后台活动。\n" +
                    "兼容 Android 应用的 HarmonyOS 版本 可能拦截第三方跳转，打不开就点「换下一个入口」。",
                listOfNotNull(
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.bootstart.BootStartActivity"),
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.mainscreen.MainScreenActivity"),
                    c("com.huawei.systemmanager", "com.huawei.permissionmanager.ui.MainActivity"),
                    launcher(pm, "com.huawei.systemmanager")
                ), detection
            )
        }

        if (ONEPLUS) {
            return RomInfo(
                "一加（OxygenOS / ColorOS）", "自启动 / 关联启动",
                "设置 → 应用管理 → 自启动管理 → 允许「LXstats」自启动与关联启动。\n" +
                    "合并到 ColorOS 后的机型，入口在「权限与隐私 → 自启动管理」。",
                listOfNotNull(
                    c("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
                    launcher(pm, "com.oneplus.security")
                ) + colorOsCandidates(pm), detection
            )
        }

        if (COLOROS || has(b, "oppo", "realme", "coloros", "oneplus")) {
            return RomInfo(
                "OPPO / realme / 一加（ColorOS）", "自启动管理",
                "设置 → 权限与隐私 → 自启动管理 → 允许「LXstats」自启动；\n" +
                    "再到「电池 → 更多设置 / 后台管理」把本 App 设为允许后台运行。",
                colorOsCandidates(pm), detection
            )
        }

        if (VIVO || has(b, "vivo", "iqoo", "originos", "funtouch")) {
            return RomInfo(
                "vivo / iQOO（OriginOS · FuntouchOS）", "自启动管理",
                "设置 / i管家中查找「自启动」并允许 LXstats；如提供关联启动，也请允许。\n" +
                    "另在电池 / 应用耗电管理中查找「后台耗电管理」「允许后台高耗电」或等效的允许后台运行选项。\n" +
                    "OriginOS 7（如 iQOO 15）的名称与入口以实际界面为准；自启动不等于划掉后不清理。\n" +
                    "先单独划掉 LXstats、保持 LX Music 播放测试。最近任务锁定只能作为对照，不能代替划掉验收。",
                listOfNotNull(
                    c("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                    c("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                    c("com.iqoo.secure", "com.iqoo.secure.safeguard.PurviewTabActivity"),
                    c("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity"),
                    c("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                    launcher(pm, "com.vivo.permissionmanager"),
                    launcher(pm, "com.iqoo.secure")
                ), detection
            )
        }

        if (MEIZU || has(b, "meizu", "flyme")) {
            return RomInfo(
                "魅族（Flyme）", "后台管理 / 自启动",
                "手机管家 → 权限管理 → 后台管理 → 允许「LXstats」自启动与后台运行。",
                listOfNotNull(
                    c("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"),
                    c("com.meizu.safe", "com.meizu.safe.permission.PermissionMainActivity"),
                    launcher(pm, "com.meizu.safe")
                ), detection
            )
        }

        if (SAMSUNG || has(b, "samsung")) {
            return RomInfo(
                "三星（One UI）", "电池与设备维护",
                "设置 → 电池和设备维护 → 电池 → 后台使用限制 → 把「LXstats」加入「永不休眠的应用程序」；\n" +
                    "并确认「使应用程序进入休眠」里没有本 App。",
                listOfNotNull(
                    c("com.samsung.android.sm", "com.samsung.android.sm.app.dashboard.SmartManagerDashBoardActivity"),
                    c("com.samsung.android.sm", "com.samsung.android.sm.battery.ui.setting.SleepingAppsActivity"),
                    c("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
                    launcher(pm, "com.samsung.android.sm"),
                    launcher(pm, "com.samsung.android.lool")
                ), detection
            )
        }

        val misc = mutableListOf<Intent>()
        var miscBrand = ""
        var miscSteps = ""
        when {
            ASUS || has(b, "asus") -> {
                miscBrand = "华硕（ZenUI / ROG）"; miscSteps = "移动管理 → 省电 / 自启动管理 → 允许本 App。"
                listOfNotNull(
                    c("com.asus.mobilemanager", "com.asus.mobilemanager.powersaver.PowerSaverSettings"),
                    c("com.asus.mobilemanager", "com.asus.mobilemanager.MainActivity"),
                    launcher(pm, "com.asus.mobilemanager")
                ).let { misc.addAll(it) }
            }
            LETV || has(b, "letv", "leeco") -> {
                miscBrand = "乐视（EUI）"; miscSteps = "管家 → 自启动管理 → 允许本 App。"
                c("com.letv.android.letvsafe", "com.letv.android.letvsafe.AutobootManageActivity").let { misc.add(it) }
                launcher(pm, "com.letv.android.letvsafe")?.let { misc.add(it) }
            }
            ZTE || has(b, "zte", "nubia") -> {
                miscBrand = "中兴 / 努比亚"; miscSteps = "掌心管家 → 权限管理 / 自启动管理 → 允许本 App。"
                launcher(pm, "com.zte.heartyservice")?.let { misc.add(it) }
            }
            LENOVO || has(b, "lenovo", "motorola") -> {
                miscBrand = "联想 / 摩托罗拉"; miscSteps = "安全中心 → 自启动管理 → 允许本 App。"
                launcher(pm, "com.lenovo.security")?.let { misc.add(it) }
            }
            SMARTISAN || has(b, "smartisan") -> {
                miscBrand = "锤子（Smartisan OS）"; miscSteps = "安全中心 → 自启动管理 → 允许本 App。"
                c("com.smartisanos.security", "com.smartisanos.security.MainActivity").let { misc.add(it) }
                launcher(pm, "com.smartisanos.security")?.let { misc.add(it) }
            }
            NOKIA || has(b, "nokia") -> {
                miscBrand = "Nokia（Android One 系）"; miscSteps = "设置 → 电池 → 后台管理 → 允许本 App。"
                c("com.evenwell.powersaving.g3", "com.evenwell.powersaving.g3.exception.PowerSaverExceptionActivity").let { misc.add(it) }
                launcher(pm, "com.evenwell.powersaving.g3")?.let { misc.add(it) }
            }
            HTC || has(b, "htc") -> {
                miscBrand = "HTC"; miscSteps = "Boost+ → 后台管理 → 允许本 App。"
                c("com.htc.pitroad", "com.htc.pitroad.landingpage.activity.LandingPageActivity").let { misc.add(it) }
                launcher(pm, "com.htc.pitroad")?.let { misc.add(it) }
            }
        }
        if (misc.isNotEmpty()) {
            return RomInfo(miscBrand, "自启动 / 后台管理", miscSteps, misc, detection)
        }

        return RomInfo(
            "原生 Android / 未识别机型", "电池与应用设置",
            "未找到可确认的厂商自启动入口，不代表已允许后台运行。\n" +
                "请在应用详情和电池设置确认后台策略；未知 ROM 可能仍有自启动开关。",
            emptyList(), detection, noNeed = true
        )
    }

    private fun colorOsCandidates(pm: PackageManager): List<Intent> = listOfNotNull(
        c("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        c("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
        c("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
        c("com.coloros.safecenter", "com.coloros.privacypermissionsentry.PermissionTopActivity"),
        c("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"),
        launcher(pm, "com.coloros.safecenter"),
        launcher(pm, "com.oppo.safe"),
        launcher(pm, "com.coloros.oppoguardelf")
    )

    /** 只保留「目标包确实存在」的候选，并去重，减少无效跳转。 */
    fun usableIntents(context: Context): List<Intent> {
        val pm = context.packageManager
        val seen = HashSet<String>()
        val out = ArrayList<Intent>()
        for (i in detect(context).candidates) {
            val comp = i.component ?: continue
            if (!pkg(pm, comp.packageName)) continue
            val key = comp.flattenToString()
            if (seen.add(key)) {
                val copy = Intent(i)
                copy.putExtra("packageName", context.packageName)
                copy.putExtra("package", context.packageName)
                copy.putExtra("app_package", context.packageName)
                out.add(copy)
            }
        }
        return out
    }
}
