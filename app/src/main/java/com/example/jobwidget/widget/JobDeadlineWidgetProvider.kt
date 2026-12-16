package com.example.jobwidget.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.example.jobwidget.MainActivity
import com.example.jobwidget.R
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.JobRepository
import com.example.jobwidget.worker.JobSyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class JobDeadlineWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_REFRESH_WIDGET = "com.example.jobwidget.ACTION_REFRESH_WIDGET"
        const val EXTRA_ORG_ID = "extra_org_id"

        fun notifyDataChanged(context: Context) {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val componentName = ComponentName(context, JobDeadlineWidgetProvider::class.java)
            val ids = appWidgetManager.getAppWidgetIds(componentName)
            if (ids.isEmpty()) return

            for (appWidgetId in ids) {
                updateAppWidget(context, appWidgetManager, appWidgetId)
            }
            appWidgetManager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list_view)
        }

        fun updateAppWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val cachedOrgs = AppPreferences.loadCachedOrgs(context)
            val monthOrgs = JobRepository.getCurrentMonthOrgs(cachedOrgs)
            val monthLabel = DeadlineUtils.formatCurrentMonthLabel()
            val lastSyncMs = AppPreferences.getLastSyncMs(context)

            val subtitle = if (lastSyncMs > 0L) {
                val timeStr = SimpleDateFormat("MMM d, HH:mm", Locale.ENGLISH).format(Date(lastSyncMs))
                "Synced $timeStr"
            } else {
                "Tap refresh to sync"
            }

            val views = RemoteViews(context.packageName, R.layout.widget_job_deadlines)
            views.setTextViewText(R.id.tvWidgetTitle, "Deadlines • $monthLabel")
            views.setTextViewText(R.id.tvWidgetSubtitle, subtitle)
            views.setTextColor(
                R.id.tvWidgetSubtitle,
                ContextCompat.getColor(context, R.color.cf_text_muted)
            )
            views.setTextViewText(R.id.tvWidgetCount, "${monthOrgs.size} due")

            // RemoteViewsService adapter for scrollable list
            val serviceIntent = Intent(context, JobWidgetService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
            }
            views.setRemoteAdapter(R.id.widget_list_view, serviceIntent)
            views.setEmptyView(R.id.widget_list_view, R.id.widget_empty_view)

            // Header click -> open app
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPendingIntent = PendingIntent.getActivity(
                context,
                0,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetHeader, openAppPendingIntent)

            // Refresh icon click -> refresh broadcast
            val refreshIntent = Intent(context, JobDeadlineWidgetProvider::class.java).apply {
                action = ACTION_REFRESH_WIDGET
            }
            val refreshPendingIntent = PendingIntent.getBroadcast(
                context,
                1,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.btnWidgetRefresh, refreshPendingIntent)

            // Row click template -> open org detail inside MainActivity
            val itemIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val templateFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val itemPendingIntent = PendingIntent.getActivity(
                context,
                2,
                itemIntent,
                templateFlags
            )
            views.setPendingIntentTemplate(R.id.widget_list_view, itemPendingIntent)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        JobSyncWorker.schedulePeriodic(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId)
        }
        appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetIds, R.id.widget_list_view)

        // If cache is empty, kick off an immediate background sync
        if (AppPreferences.loadCachedOrgs(context).isEmpty()) {
            try {
                JobSyncWorker.enqueueImmediate(context)
            } catch (_: Exception) {
                // Ignore if WorkManager cannot schedule during widget preview
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH_WIDGET) {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val componentName = ComponentName(context, JobDeadlineWidgetProvider::class.java)
            val ids = appWidgetManager.getAppWidgetIds(componentName)
            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_job_deadlines)
                views.setTextViewText(R.id.tvWidgetSubtitle, "Syncing live…")
                views.setTextColor(
                    R.id.tvWidgetSubtitle,
                    ContextCompat.getColor(context, R.color.cf_blue_primary)
                )
                appWidgetManager.partiallyUpdateAppWidget(id, views)
            }

            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    JobRepository().syncAllOrgs(context.applicationContext)
                } finally {
                    notifyDataChanged(context.applicationContext)
                    pendingResult.finish()
                }
            }
        }
    }
}
