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
import com.example.jobwidget.data.JobSector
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
        const val ACTION_WIDGET_TAB_GOVT = "com.example.jobwidget.ACTION_WIDGET_TAB_GOVT"
        const val ACTION_WIDGET_TAB_PRIVATE = "com.example.jobwidget.ACTION_WIDGET_TAB_PRIVATE"
        const val EXTRA_ORG_ID = "extra_org_id"
        const val EXTRA_SECTOR = "extra_sector"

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
            val sector = AppPreferences.getWidgetSector(context, appWidgetId)
            val cachedOrgs = AppPreferences.loadCachedOrgs(context, sector)
            val monthOrgs = JobRepository.getCurrentMonthOrgs(cachedOrgs)
            val monthLabel = DeadlineUtils.formatCurrentMonthLabel()
            val lastSyncMs = AppPreferences.getLastSyncMs(context, sector)

            val sectorTitle = if (sector == JobSector.PRIVATE) "Private" else "Govt"
            val subtitle = if (lastSyncMs > 0L) {
                val timeStr = SimpleDateFormat("MMM d, HH:mm", Locale.ENGLISH).format(Date(lastSyncMs))
                "Synced $timeStr"
            } else {
                "Tap refresh to sync"
            }

            val views = RemoteViews(context.packageName, R.layout.widget_job_deadlines)
            views.setTextViewText(R.id.tvWidgetTitle, "$sectorTitle • $monthLabel")
            views.setTextViewText(R.id.tvWidgetSubtitle, subtitle)
            views.setTextViewText(
                R.id.tvWidgetSubtitle,
                subtitle
            )
            views.setTextColor(
                R.id.tvWidgetSubtitle,
                ContextCompat.getColor(context, R.color.cf_text_muted)
            )
            views.setTextViewText(R.id.tvWidgetCount, "${monthOrgs.size} due")

            // Highlight active bottom tab
            val isGovt = sector == JobSector.GOVT
            styleBottomTab(context, views, R.id.btnWidgetTabGovt, isGovt)
            styleBottomTab(context, views, R.id.btnWidgetTabPrivate, !isGovt)

            // RemoteViewsService adapter for scrollable list
            val serviceIntent = Intent(context, JobWidgetService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
            }
            views.setRemoteAdapter(R.id.widget_list_view, serviceIntent)
            views.setEmptyView(R.id.widget_list_view, R.id.widget_empty_view)

            // Header click -> open app on this widget's sector
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_SECTOR, sector.name)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPendingIntent = PendingIntent.getActivity(
                context,
                appWidgetId * 10,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetHeader, openAppPendingIntent)

            // Refresh icon click
            val refreshIntent = Intent(context, JobDeadlineWidgetProvider::class.java).apply {
                action = ACTION_REFRESH_WIDGET
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            val refreshPendingIntent = PendingIntent.getBroadcast(
                context,
                appWidgetId * 10 + 1,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.btnWidgetRefresh, refreshPendingIntent)

            // Bottom tab clicks
            val govtTabIntent = Intent(context, JobDeadlineWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_TAB_GOVT
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            views.setOnClickPendingIntent(
                R.id.btnWidgetTabGovt,
                PendingIntent.getBroadcast(
                    context,
                    appWidgetId * 10 + 3,
                    govtTabIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )

            val privateTabIntent = Intent(context, JobDeadlineWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_TAB_PRIVATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            views.setOnClickPendingIntent(
                R.id.btnWidgetTabPrivate,
                PendingIntent.getBroadcast(
                    context,
                    appWidgetId * 10 + 4,
                    privateTabIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )

            // Row click template -> open org/company detail inside MainActivity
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
                appWidgetId * 10 + 2,
                itemIntent,
                templateFlags
            )
            views.setPendingIntentTemplate(R.id.widget_list_view, itemPendingIntent)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        private fun styleBottomTab(
            context: Context,
            views: RemoteViews,
            viewId: Int,
            selected: Boolean
        ) {
            if (selected) {
                views.setInt(viewId, "setBackgroundResource", R.drawable.bg_cf_button_blue)
                views.setTextColor(viewId, ContextCompat.getColor(context, R.color.white))
            } else {
                views.setInt(viewId, "setBackgroundResource", 0)
                views.setTextColor(viewId, ContextCompat.getColor(context, R.color.cf_text_secondary))
            }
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

        if (AppPreferences.loadCachedOrgs(context, JobSector.GOVT).isEmpty() ||
            AppPreferences.loadCachedOrgs(context, JobSector.PRIVATE).isEmpty()
        ) {
            try {
                JobSyncWorker.enqueueImmediate(context)
            } catch (_: Exception) {
                // Ignore if WorkManager cannot schedule during widget preview
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_WIDGET_TAB_GOVT, ACTION_WIDGET_TAB_PRIVATE -> {
                val targetSector = if (intent.action == ACTION_WIDGET_TAB_PRIVATE) {
                    JobSector.PRIVATE
                } else {
                    JobSector.GOVT
                }
                val appWidgetId = intent.getIntExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID
                )
                val appWidgetManager = AppWidgetManager.getInstance(context)
                val targetIds = if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    intArrayOf(appWidgetId)
                } else {
                    appWidgetManager.getAppWidgetIds(
                        ComponentName(context, JobDeadlineWidgetProvider::class.java)
                    )
                }

                for (id in targetIds) {
                    AppPreferences.setWidgetSector(context, id, targetSector)
                    updateAppWidget(context, appWidgetManager, id)
                }
                appWidgetManager.notifyAppWidgetViewDataChanged(targetIds, R.id.widget_list_view)

                if (AppPreferences.loadCachedOrgs(context, targetSector).isEmpty()) {
                    val pendingResult = goAsync()
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            val repo = JobRepository()
                            if (targetSector == JobSector.PRIVATE) {
                                repo.syncPrivateCompanies(context.applicationContext)
                            } else {
                                repo.syncAllOrgs(context.applicationContext)
                            }
                        } finally {
                            notifyDataChanged(context.applicationContext)
                            pendingResult.finish()
                        }
                    }
                }
            }

            ACTION_REFRESH_WIDGET -> {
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
                        val repo = JobRepository()
                        repo.syncAllOrgs(context.applicationContext)
                        repo.syncPrivateCompanies(context.applicationContext)
                    } finally {
                        notifyDataChanged(context.applicationContext)
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
