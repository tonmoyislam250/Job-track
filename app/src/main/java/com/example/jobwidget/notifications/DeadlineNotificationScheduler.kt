package com.example.jobwidget.notifications

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.jobwidget.MainActivity
import com.example.jobwidget.R
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.FirebaseFavoritesSync
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.GovtSource
import com.example.jobwidget.data.JobSector
import com.example.jobwidget.widget.JobDeadlineWidgetProvider
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

enum class ReminderTier(
    val id: String,
    val offsetMinutes: Long,
    val label: String
) {
    H24("24h", 24L * 60L, "24 hours left"),
    H12("12h", 12L * 60L, "12 hours left"),
    H6("6h", 6L * 60L, "6 hours left"),
    H2("2h", 2L * 60L, "2 hours left"),
    H1("1h", 1L * 60L, "1 hour left"),
    M30("30m", 30L, "30 mins left");

    companion object {
        fun fromId(id: String?): ReminderTier? = entries.firstOrNull { it.id == id }
    }
}

data class ReminderSpec(
    val alarmKey: String,
    val requestCode: Int,
    val orgId: Int,
    val sector: JobSector,
    val orgName: String,
    val shortName: String,
    val postSummary: String,
    val deadlineIso: String,
    val deadlineInstant: Instant,
    val tier: ReminderTier,
    val triggerAt: Instant,
    val includeTimeInDisplay: Boolean
)

object DeadlineNotificationScheduler {

    const val ACTION_DEADLINE_REMINDER = "com.example.jobwidget.ACTION_DEADLINE_REMINDER"
    const val CHANNEL_ID = "job_deadline_reminders"
    private const val CHANNEL_NAME = "Job Deadline Reminders"

    private const val PREFS_NAME = "deadline_notifications_prefs"
    private const val KEY_SCHEDULED_ALARMS = "scheduled_alarms"
    private const val KEY_SENT_ALARMS = "sent_alarms"
    private const val MAX_CONCURRENT_ALARMS = 250

    private const val EXTRA_ALARM_KEY = "extra_alarm_key"
    private const val EXTRA_ORG_ID = "extra_org_id"
    private const val EXTRA_SECTOR = "extra_sector"
    private const val EXTRA_ORG_NAME = "extra_org_name"
    private const val EXTRA_SHORT_NAME = "extra_short_name"
    private const val EXTRA_POST_SUMMARY = "extra_post_summary"
    private const val EXTRA_DEADLINE_ISO = "extra_deadline_iso"
    private const val EXTRA_DEADLINE_EPOCH_SEC = "extra_deadline_epoch_sec"
    private const val EXTRA_TIER_ID = "extra_tier_id"
    private const val EXTRA_INCLUDE_TIME = "extra_include_time"

    private val scheduleLock = Any()

    fun parseDeadlineInstant(
        isoString: String?,
        zone: ZoneId = DeadlineUtils.DHAKA_ZONE
    ): Instant? {
        DeadlineUtils.parseDeadlineZonedDateTime(isoString, zone)?.let {
            return it.toInstant()
        }
        val date = DeadlineUtils.parseDeadlineLocalDate(isoString, zone) ?: return null
        return date.plusDays(1).atStartOfDay(zone).toInstant()
    }

    fun computeReminderSpecs(
        orgs: List<GovtOrg>,
        favoritePostIdsByOrgKey: Map<String, Set<Int>>? = null,
        nowInstant: Instant = Instant.now(),
        zone: ZoneId = DeadlineUtils.DHAKA_ZONE
    ): List<ReminderSpec> {
        val specs = ArrayList<ReminderSpec>()
        val seenGroupKeys = HashSet<String>()

        for (org in orgs) {
            val orgKey = "${org.sector.name}_${org.id}"
            val relevantPosts = if (favoritePostIdsByOrgKey != null) {
                val favIds = favoritePostIdsByOrgKey[orgKey].orEmpty()
                if (favIds.isEmpty()) continue
                val matched = org.posts.filter { favIds.contains(it.id) }
                if (matched.isEmpty()) continue
                matched
            } else {
                org.posts
            }

            data class DeadlineGroup(
                val deadlineIso: String,
                val deadlineInstant: Instant,
                val titles: LinkedHashSet<String>
            )

            val groupsByEpoch = LinkedHashMap<Long, DeadlineGroup>()

            if (relevantPosts.isNotEmpty()) {
                for (post in relevantPosts) {
                    val iso = post.deadlineDateIso ?: org.deadlineDateIso ?: continue
                    val instant = parseDeadlineInstant(iso, zone) ?: continue
                    if (!instant.isAfter(nowInstant)) continue
                    val epochSec = instant.epochSecond
                    val group = groupsByEpoch.getOrPut(epochSec) {
                        DeadlineGroup(iso, instant, linkedSetOf())
                    }
                    if (post.jobTitle.isNotBlank()) {
                        group.titles.add(post.jobTitle.trim())
                    }
                }
            } else {
                val iso = org.deadlineDateIso ?: continue
                val instant = parseDeadlineInstant(iso, zone) ?: continue
                if (instant.isAfter(nowInstant)) {
                    groupsByEpoch[instant.epochSecond] = DeadlineGroup(iso, instant, linkedSetOf())
                }
            }

            val showTime = org.sector == JobSector.GOVT && org.govtSource == GovtSource.TELETALK

            for ((epochSec, group) in groupsByEpoch) {
                val dedupGroupKey = "${org.sector.name}_${org.id}_$epochSec"
                if (!seenGroupKeys.add(dedupGroupKey)) continue

                val postSummary = when (group.titles.size) {
                    0 -> org.name
                    1 -> group.titles.first()
                    else -> "${group.titles.first()} (+${group.titles.size - 1} more)"
                }

                for (tier in ReminderTier.entries) {
                    val triggerAt = group.deadlineInstant.minus(tier.offsetMinutes, ChronoUnit.MINUTES)
                    if (!triggerAt.isAfter(nowInstant)) continue

                    val alarmKey = "${org.sector.name}_${org.id}_${epochSec}_${tier.id}"
                    val requestCode = stableRequestCode(alarmKey)
                    specs.add(
                        ReminderSpec(
                            alarmKey = alarmKey,
                            requestCode = requestCode,
                            orgId = org.id,
                            sector = org.sector,
                            orgName = org.name,
                            shortName = org.displayShortName,
                            postSummary = postSummary,
                            deadlineIso = group.deadlineIso,
                            deadlineInstant = group.deadlineInstant,
                            tier = tier,
                            triggerAt = triggerAt,
                            includeTimeInDisplay = showTime
                        )
                    )
                }
            }
        }

        return specs.sortedBy { it.triggerAt }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts 24h, 12h, 6h, 2h, 1h, and 30m before job deadlines"
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)
    }

    fun getScheduledCount(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_SCHEDULED_ALARMS, emptySet())?.size ?: 0
    }

    fun scheduleAll(context: Context): Int {
        val appCtx = context.applicationContext
        synchronized(scheduleLock) {
            val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                ?: return 0
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val previouslyScheduled = prefs.getStringSet(KEY_SCHEDULED_ALARMS, emptySet())
                ?.toSet()
                .orEmpty()

            if (!AppPreferences.isDeadlineNotificationsEnabled(appCtx)) {
                cancelEncodedAlarms(appCtx, alarmManager, previouslyScheduled)
                prefs.edit().remove(KEY_SCHEDULED_ALARMS).apply()
                return 0
            }

            ensureNotificationChannel(appCtx)

            val scope = AppPreferences.getDeadlineNotificationScope(appCtx)
            val now = Instant.now()
            val specs = if (scope == AppPreferences.NOTIF_SCOPE_ALL) {
                val orgs = AppPreferences.loadCachedOrgs(appCtx, JobSector.GOVT) +
                    AppPreferences.loadCachedOrgs(appCtx, JobSector.PRIVATE)
                computeReminderSpecs(orgs = orgs, favoritePostIdsByOrgKey = null, nowInstant = now)
            } else {
                val favOrgs = FirebaseFavoritesSync.loadFavoriteOrgs(JobSector.GOVT) +
                    FirebaseFavoritesSync.loadFavoriteOrgs(JobSector.PRIVATE)
                val favMap = favOrgs.associate { org ->
                    "${org.sector.name}_${org.id}" to
                        FirebaseFavoritesSync.getFavoritePostIdsForOrg(org.sector, org.id)
                }
                computeReminderSpecs(orgs = favOrgs, favoritePostIdsByOrgKey = favMap, nowInstant = now)
            }

            val sentKeys = pruneExpiredSentKeys(
                prefs.getStringSet(KEY_SENT_ALARMS, emptySet()).orEmpty(),
                now
            )
            val desiredSpecs = specs
                .filterNot { sentKeys.contains(it.alarmKey) }
                .take(MAX_CONCURRENT_ALARMS)
            val desiredRequestCodes = desiredSpecs.map { it.requestCode }.toSet()

            val toCancel = previouslyScheduled.filter { entry ->
                val rc = entry.substringBefore('|').toIntOrNull()
                rc == null || !desiredRequestCodes.contains(rc)
            }
            cancelEncodedAlarms(appCtx, alarmManager, toCancel)

            val newEncoded = LinkedHashSet<String>(desiredSpecs.size)
            for (spec in desiredSpecs) {
                val pendingIntent = buildAlarmPendingIntent(appCtx, spec, PendingIntent.FLAG_UPDATE_CURRENT)
                if (!scheduleExactOrInexact(alarmManager, spec.triggerAt.toEpochMilli(), pendingIntent)) {
                    break
                }
                newEncoded.add("${spec.requestCode}|${spec.alarmKey}")
            }

            prefs.edit()
                .putStringSet(KEY_SCHEDULED_ALARMS, newEncoded)
                .putStringSet(KEY_SENT_ALARMS, sentKeys)
                .apply()

            return newEncoded.size
        }
    }

    fun showNotification(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        if (!AppPreferences.isDeadlineNotificationsEnabled(appCtx)) return
        if (!hasNotificationPermission(appCtx)) return

        val alarmKey = intent.getStringExtra(EXTRA_ALARM_KEY) ?: return
        val orgId = intent.getIntExtra(EXTRA_ORG_ID, 0)
        val sectorName = intent.getStringExtra(EXTRA_SECTOR) ?: JobSector.GOVT.name
        val orgName = intent.getStringExtra(EXTRA_ORG_NAME) ?: "Job Deadline"
        val shortName = intent.getStringExtra(EXTRA_SHORT_NAME) ?: orgName
        val postSummary = intent.getStringExtra(EXTRA_POST_SUMMARY) ?: orgName
        val deadlineIso = intent.getStringExtra(EXTRA_DEADLINE_ISO)
        val deadlineEpochSec = intent.getLongExtra(EXTRA_DEADLINE_EPOCH_SEC, 0L)
        val tier = ReminderTier.fromId(intent.getStringExtra(EXTRA_TIER_ID)) ?: return
        val includeTime = intent.getBooleanExtra(EXTRA_INCLUDE_TIME, false)

        val now = Instant.now()
        if (deadlineEpochSec > 0L && now.epochSecond > deadlineEpochSec) {
            return
        }

        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(scheduleLock) {
            val sent = prefs.getStringSet(KEY_SENT_ALARMS, emptySet())?.toMutableSet() ?: mutableSetOf()
            if (!sent.add(alarmKey)) {
                return
            }
            val pruned = pruneExpiredSentKeys(sent, now)
            prefs.edit().putStringSet(KEY_SENT_ALARMS, pruned).apply()
        }

        ensureNotificationChannel(appCtx)

        val openAppIntent = Intent(appCtx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(JobDeadlineWidgetProvider.EXTRA_ORG_ID, orgId)
            putExtra(JobDeadlineWidgetProvider.EXTRA_SECTOR, sectorName)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            appCtx,
            stableRequestCode("open_$alarmKey"),
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val formattedDeadline = DeadlineUtils.formatFullDate(deadlineIso, includeTime = includeTime)
        val title = "${tier.label} — $shortName"
        val detailLine = if (postSummary.equals(orgName, ignoreCase = true)) {
            orgName
        } else {
            "$orgName • $postSummary"
        }
        val body = "$detailLine\nDeadline: $formattedDeadline"

        val notification = NotificationCompat.Builder(appCtx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cf_cloud)
            .setContentTitle(title)
            .setContentText(detailLine)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .build()

        try {
            NotificationManagerCompat.from(appCtx).notify(stableRequestCode(alarmKey), notification)
        } catch (_: SecurityException) {
        }
    }

    private fun scheduleExactOrInexact(
        alarmManager: AlarmManager,
        triggerAtMillis: Long,
        pendingIntent: PendingIntent
    ): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                }
            } else {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            }
            true
        } catch (_: SecurityException) {
            try {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
                true
            } catch (_: Exception) {
                false
            }
        } catch (_: Exception) {
            // e.g. IllegalStateException when OEM/Android reaches concurrent alarm limit
            false
        }
    }

    private fun cancelEncodedAlarms(
        context: Context,
        alarmManager: AlarmManager,
        encodedAlarms: Collection<String>
    ) {
        for (entry in encodedAlarms) {
            val rc = entry.substringBefore('|').toIntOrNull() ?: continue
            val intent = Intent(context, DeadlineNotificationReceiver::class.java).apply {
                action = ACTION_DEADLINE_REMINDER
            }
            val pi = PendingIntent.getBroadcast(
                context,
                rc,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                alarmManager.cancel(pi)
                pi.cancel()
            }
        }
    }

    private fun buildAlarmPendingIntent(
        context: Context,
        spec: ReminderSpec,
        flags: Int
    ): PendingIntent {
        val intent = Intent(context, DeadlineNotificationReceiver::class.java).apply {
            action = ACTION_DEADLINE_REMINDER
            putExtra(EXTRA_ALARM_KEY, spec.alarmKey)
            putExtra(EXTRA_ORG_ID, spec.orgId)
            putExtra(EXTRA_SECTOR, spec.sector.name)
            putExtra(EXTRA_ORG_NAME, spec.orgName)
            putExtra(EXTRA_SHORT_NAME, spec.shortName)
            putExtra(EXTRA_POST_SUMMARY, spec.postSummary)
            putExtra(EXTRA_DEADLINE_ISO, spec.deadlineIso)
            putExtra(EXTRA_DEADLINE_EPOCH_SEC, spec.deadlineInstant.epochSecond)
            putExtra(EXTRA_TIER_ID, spec.tier.id)
            putExtra(EXTRA_INCLUDE_TIME, spec.includeTimeInDisplay)
        }
        return PendingIntent.getBroadcast(
            context,
            spec.requestCode,
            intent,
            flags or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun pruneExpiredSentKeys(keys: Set<String>, now: Instant): Set<String> {
        val cutoffEpoch = now.minus(1, ChronoUnit.DAYS).epochSecond
        return keys.filter { key ->
            // key format: SECTOR_ORGID_EPOCHSEC_TIER
            val parts = key.split('_')
            val epoch = parts.getOrNull(parts.size - 2)?.toLongOrNull()
            epoch == null || epoch >= cutoffEpoch
        }.toSet()
    }

    internal fun stableRequestCode(key: String): Int {
        val h = key.hashCode()
        return if (h == Int.MIN_VALUE) 1 else abs(h)
    }
}
