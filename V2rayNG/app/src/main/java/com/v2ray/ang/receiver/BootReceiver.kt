package com.v2ray.ang.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SubscriptionUpdater
import com.v2ray.ang.util.LogUtil

class BootReceiver : BroadcastReceiver() {
    /**
     * This method is called when the BroadcastReceiver is receiving an Intent broadcast.
     * It handles BOOT_COMPLETED, LOCKED_BOOT_COMPLETED, and MY_PACKAGE_REPLACED.
     * If the conditions are met, it starts the V2Ray service.
     *
     * @param context The Context in which the receiver is running.
     * @param intent The Intent being received.
     */
    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        if (context == null) return

        LogUtil.i(AppConfig.TAG, "BootReceiver received: $action")

        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // Continue
            }

            Intent.ACTION_LOCKED_BOOT_COMPLETED -> {
                val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
                if (userManager != null && !userManager.isUserUnlocked) {
                    LogUtil.w(AppConfig.TAG, "BootReceiver: User is locked, skipping auto start")
                    return
                }
            }

            else -> {
                LogUtil.w(AppConfig.TAG, "BootReceiver: Unhandled action: $action")
                return
            }
        }

        if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // SaeidNG in-app update finished: bring the app back up. Android may
            // block background activity starts, so also post a tap-to-open notice.
            notifyUpdated(context)
        }

        if (!MmkvManager.decodeStartOnBoot()) {
            LogUtil.i(AppConfig.TAG, "BootReceiver: Auto-start on boot is disabled")
            return
        }

        if (MmkvManager.getSelectServer().isNullOrEmpty()) {
            LogUtil.w(AppConfig.TAG, "BootReceiver: No server selected")
            return
        }

        LogUtil.i(AppConfig.TAG, "BootReceiver: Starting V2Ray service")
        LauncherManager.startService(context)
        SubscriptionUpdater.sync(context)
    }

    private fun notifyUpdated(context: Context) {
        try {
            val isTv = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
            val launch = Intent().setClassName(
                context,
                if (isTv) "com.v2ray.ang.ui.tv.main.TvMainActivity"
                else "com.v2ray.ang.ui.mobile.main.MainActivity"
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            try {
                context.startActivity(launch)
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "Relaunch after update blocked: ${e.message}")
            }
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel("app_update", "App update", NotificationManager.IMPORTANCE_DEFAULT)
            )
            val pending = PendingIntent.getActivity(
                context, 0, launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, "app_update")
                .setSmallIcon(R.drawable.ic_stat_name)
                .setContentTitle(context.getString(R.string.update_installed_title))
                .setContentText(context.getString(R.string.update_installed_text))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            manager.notify(7913, notification)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "Update notification failed: ${e.message}")
        }
    }
}
