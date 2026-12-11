package com.lxstats.runtime.priv

import com.lxstats.runtime.priv.shizuku.ShizukuStartProvider
import priv.kit.ui.PrivilegeUiConfig

val privilegeUiConfig: PrivilegeUiConfig by lazy {
    PrivilegeUiConfig(
        manualShellScriptPath = "priv.sh",
        externalStartProviders =
            listOf(
                ShizukuStartProvider,
            ),
    )
}
