package com.example.jobwidget.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.jobwidget.data.FirebaseFavoritesSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DeadlineNotificationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            DeadlineNotificationScheduler.ACTION_DEADLINE_REMINDER -> {
                DeadlineNotificationScheduler.showNotification(context, intent)
            }

            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val pendingResult = goAsync()
                val appCtx = context.applicationContext
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        if (FirebaseFavoritesSync.currentUser(appCtx) != null) {
                            FirebaseFavoritesSync.syncFromCloud(appCtx)
                        }
                        DeadlineNotificationScheduler.scheduleAll(appCtx)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
