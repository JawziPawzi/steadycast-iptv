package com.iveyc905.understudy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/** Alarms are lost when the device restarts, so this sets them again. It also opens the app if that's turned on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Recordings.load(context)
        Recordings.arm(context)
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED && isOn(context)) {
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        }
    }

    companion object {
        // Kept outside the encrypted settings so it can be read at once during startup.
        private fun prefs(context: Context) = context.getSharedPreferences("boot", Context.MODE_PRIVATE)
        fun isOn(context: Context) = prefs(context).getBoolean("open", false)
        fun set(context: Context, on: Boolean) = prefs(context).edit().putBoolean("open", on).apply()

        /** Since Android 10, opening an app from the background needs "display over other apps". */
        fun allowed(context: Context) = Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(context)
    }
}
