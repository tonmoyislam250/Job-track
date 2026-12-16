package com.example.jobwidget.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.core.content.ContextCompat
import com.example.jobwidget.R
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.JobRepository
import com.example.jobwidget.data.JobSector

class JobWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val appWidgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
        return JobWidgetFactory(applicationContext, appWidgetId)
    }
}

private class JobWidgetFactory(
    private val context: Context,
    private val appWidgetId: Int
) : RemoteViewsService.RemoteViewsFactory {

    private var items: List<GovtOrg> = emptyList()
    private var currentSector: JobSector = JobSector.GOVT

    override fun onCreate() {
        loadData()
    }

    override fun onDataSetChanged() {
        loadData()
    }

    private fun loadData() {
        currentSector = if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            AppPreferences.getWidgetSector(context, appWidgetId)
        } else {
            JobSector.GOVT
        }
        val all = AppPreferences.loadCachedOrgs(context, currentSector)
        items = JobRepository.getCurrentMonthOrgs(all)
    }

    override fun onDestroy() {
        items = emptyList()
    }

    override fun getCount(): Int = items.size

    override fun getViewAt(position: Int): RemoteViews {
        if (position < 0 || position >= items.size) {
            return RemoteViews(context.packageName, R.layout.widget_job_row)
        }
        val org = items[position]
        val views = RemoteViews(context.packageName, R.layout.widget_job_row)

        views.setTextViewText(R.id.tvWidgetOrgShort, org.displayShortName)
        val postCount = org.posts.size
        views.setTextViewText(
            R.id.tvWidgetPostCount,
            if (postCount == 1) "• 1 post" else "• $postCount posts"
        )
        views.setTextViewText(R.id.tvWidgetOrgName, org.name)
        views.setTextViewText(
            R.id.tvWidgetDeadlineDate,
            DeadlineUtils.formatShortDate(org.deadlineDateIso)
        )

        val daysLeft = DeadlineUtils.daysRemaining(org.deadlineDateIso)
        val badgeText = DeadlineUtils.formatDaysLeftBadge(org.deadlineDateIso)
        views.setTextViewText(R.id.tvWidgetDaysLeft, badgeText)

        val badgeColor = when {
            daysLeft != null && daysLeft < 0 -> ContextCompat.getColor(context, R.color.cf_text_muted)
            daysLeft != null && daysLeft <= 3 -> ContextCompat.getColor(context, R.color.cf_red)
            else -> ContextCompat.getColor(context, R.color.cf_orange_dark)
        }
        views.setTextColor(R.id.tvWidgetDaysLeft, badgeColor)

        val fillInIntent = Intent().apply {
            putExtra(JobDeadlineWidgetProvider.EXTRA_ORG_ID, org.id)
            putExtra(JobDeadlineWidgetProvider.EXTRA_SECTOR, currentSector.name)
        }
        views.setOnClickFillInIntent(R.id.widgetRowRoot, fillInIntent)

        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long {
        return if (position in items.indices) items[position].id.toLong() else position.toLong()
    }

    override fun hasStableIds(): Boolean = true
}
