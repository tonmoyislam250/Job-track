package com.example.jobwidget.widget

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

class JobWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        return JobWidgetFactory(applicationContext)
    }
}

private class JobWidgetFactory(
    private val context: Context
) : RemoteViewsService.RemoteViewsFactory {

    private var items: List<GovtOrg> = emptyList()

    override fun onCreate() {
        loadData()
    }

    override fun onDataSetChanged() {
        loadData()
    }

    private fun loadData() {
        val all = AppPreferences.loadCachedOrgs(context)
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
