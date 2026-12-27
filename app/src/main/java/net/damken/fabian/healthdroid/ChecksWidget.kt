package net.damken.fabian.healthdroid

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import java.text.DateFormat
import java.util.Date

class ChecksWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        renderAll(context)
        schedule(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) schedule(context)
    }

    companion object {
        private const val ACTION_REFRESH = "net.damken.fabian.healthdroid.REFRESH"

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.allPendingJobs.none { it.id == 1 }) {
                scheduler.schedule(JobInfo.Builder(1, ComponentName(context, RefreshJob::class.java)).build())
            }
        }

        @Suppress("DEPRECATION")
        fun renderAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ChecksWidget::class.java))
            val (updated, results) = HealthData.results(context)
            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.checks_widget)
                val adapter = Intent(context, ChecksWidgetService::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .setData(Uri.parse("healthdroid://widget/$id"))
                views.setRemoteAdapter(R.id.widget_list, adapter)
                views.setEmptyView(R.id.widget_list, R.id.widget_empty)
                val summary = if (results.isEmpty()) "Add a server to get started"
                    else if (updated == 0L) "Waiting for refresh"
                    else "Updated ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(updated))}"
                views.setTextViewText(R.id.widget_summary, summary)
                views.setOnClickPendingIntent(R.id.widget_title, PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                views.setOnClickPendingIntent(R.id.widget_refresh, PendingIntent.getBroadcast(
                    context, 0, Intent(context, ChecksWidget::class.java).setAction(ACTION_REFRESH),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                manager.updateAppWidget(id, views)
            }
            manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
        }
    }
}

class RefreshJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        HealthData.refresh(this) { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}

class ChecksWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(applicationContext)

    private class Factory(private val context: Context) : RemoteViewsFactory {
        private var rows = emptyList<WidgetRow>()
        override fun onCreate() = Unit
        override fun onDataSetChanged() {
            rows = widgetRows(HealthData.results(context).second)
        }
        override fun onDestroy() = Unit
        override fun getCount() = rows.size
        override fun getViewAt(position: Int): RemoteViews {
            val row = rows[position]
            return RemoteViews(context.packageName, R.layout.widget_check_row).apply {
                setTextViewText(R.id.row_name, row.name)
                setTextViewText(R.id.row_detail, row.detail)
                val check = row.check
                val age = check?.sinceMillis?.let { relativeAge(it, System.currentTimeMillis()) }
                    ?.takeIf { check.isUnhealthy }
                setViewVisibility(R.id.row_since, if (age != null) View.VISIBLE else View.GONE)
                if (age != null) {
                    val text = when (age.unit) {
                        AgeUnit.NOW -> context.getString(R.string.widget_just_now)
                        AgeUnit.MINUTES -> context.resources.getQuantityString(R.plurals.widget_minutes_ago, age.amount, age.amount)
                        AgeUnit.HOURS -> context.resources.getQuantityString(R.plurals.widget_hours_ago, age.amount, age.amount)
                        AgeUnit.DAYS -> context.resources.getQuantityString(R.plurals.widget_days_ago, age.amount, age.amount)
                    }
                    setTextViewText(R.id.row_since, text)
                }
                val badge = when {
                    row.error -> R.drawable.badge_red
                    check?.status.equals("up", true) -> R.drawable.badge_green
                    check?.status.equals("down", true) -> R.drawable.badge_red
                    check?.isUnhealthy == true -> R.drawable.badge_amber
                    else -> R.drawable.badge_neutral
                }
                setViewVisibility(R.id.row_status, if (row.error || check != null) View.VISIBLE else View.GONE)
                setInt(R.id.row_status, "setBackgroundResource", badge)
                setTextColor(R.id.row_status, context.getColor(when (badge) {
                    R.drawable.badge_green -> R.color.badge_green_text
                    R.drawable.badge_red -> R.color.badge_red_text
                    R.drawable.badge_amber -> R.color.badge_amber_text
                    else -> R.color.badge_neutral_text
                }))
                setTextViewText(R.id.row_status, if (row.error) "Error" else check?.displayStatus.orEmpty())
            }
        }
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 1
        override fun getItemId(position: Int) = position.toLong()
        override fun hasStableIds() = false
    }
}
