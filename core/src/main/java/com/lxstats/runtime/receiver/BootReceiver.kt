package com.lxstats.runtime.receiver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lxstats.runtime.priv.requestPrivilegeRecovery
import com.lxstats.runtime.service.StatusService
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            requestPrivilegeRecovery()
            StatusService.autoStart()
        }
    }
}
