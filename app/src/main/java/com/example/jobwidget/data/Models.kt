package com.example.jobwidget.data

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

enum class JobSector { GOVT, PRIVATE }

enum class PrivateSource { BDJOBS, BDRECRUIT, NEXTJOBZ }

enum class NextjobzCategory(val id: Int, val label: String) {
    PRIVATE(0, "Private"),
    GOVT(1, "Govt."),
    SPOTTED(2, "Spotted"),
    AKIJ_FAMILY(3, "Akij Family");

    companion object {
        fun fromId(id: Int): NextjobzCategory = entries.firstOrNull { it.id == id } ?: PRIVATE
    }
}

enum class GovtSource { TELETALK, BPSC, BSCS, NTRCA, ARMY, NAVY }

data class BdrecruitCategory(
    val id: Int,
    val name: String,
    val slug: String,
    val count: Int
)

data class JobPost(
    val id: Int,
    val jobTitle: String,
    val jobTitleBn: String? = null,
    val organizationId: Int,
    val vacancy: String? = null,
    val vacancyNotSpecific: Boolean = false,
    val deadlineDateIso: String? = null,
    val advertisementFile: String? = null,
    val applicationSite: String? = null,
    val minAge: Int? = null,
    val maxAge: Int? = null,
    val detailsLoaded: Boolean = false,
    val metaSubtitle: String? = null,
    val ageText: String? = null,
    val locationText: String? = null,
    val experienceText: String? = null,
    val responsibilitiesText: String? = null,
    val requirementsText: String? = null
) {
    fun displayVacancy(): String {
        if (vacancyNotSpecific) return "Not specific"
        val v = vacancy?.trim().orEmpty()
        return if (v.isEmpty() || v.equals("null", ignoreCase = true)) "—" else v
    }
}

data class GovtOrg(
    val id: Int,
    val name: String,
    val nameBn: String? = null,
    val shortName: String,
    val logoPath: String? = null,
    val website: String? = null,
    val jobCreatedAt: String? = null,
    val posts: List<JobPost> = emptyList(),
    val deadlineDateIso: String? = null,
    val advertisementFile: String? = null,
    val applicationSite: String? = null,
    val sector: JobSector = JobSector.GOVT,
    val govtSource: GovtSource = GovtSource.TELETALK,
    val ageText: String? = null,
    val locationText: String? = null,
    val experienceText: String? = null
) {
    val firstJobId: Int?
        get() = posts.firstOrNull()?.id

    val circularPdfUrl: String?
        get() = DeadlineUtils.formatMediaUrl(advertisementFile)

    val logoUrl: String?
        get() = DeadlineUtils.formatMediaUrl(logoPath)

    val displayShortName: String
        get() = shortName.ifBlank {
            name.split(" ")
                .filter { it.isNotBlank() && it[0].isLetter() }
                .take(4)
                .joinToString("") { it[0].uppercaseChar().toString() }
                .ifBlank { "ORG" }
        }
}

data class JobPostDetails(
    val id: Int,
    val jobTitle: String,
    val jobTitleBn: String?,
    val vacancy: String?,
    val vacancyNotSpecific: Boolean,
    val deadlineDateIso: String?,
    val advertisementFile: String?,
    val applicationSite: String?,
    val minAge: Int?,
    val maxAge: Int?
)

object DeadlineUtils {
    val DHAKA_ZONE: ZoneId = ZoneId.of("Asia/Dhaka")
    private const val MEDIA_BASE_URL = "https://alljobs.teletalk.com.bd/media/"

    private val shortDateFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
    private val shortDateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.ENGLISH)
    private val fullDateFormatter = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH)
    private val fullDateTimeFormatter = DateTimeFormatter.ofPattern("dd MMM yyyy, h:mm a", Locale.ENGLISH)
    private val monthHeaderFormatter = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)

    fun formatMediaUrl(relativePath: String?): String? {
        val clean = relativePath?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return null
        if (clean.startsWith("http://", ignoreCase = true) ||
            clean.startsWith("https://", ignoreCase = true)
        ) {
            return clean
        }
        return MEDIA_BASE_URL + clean.trimStart('/')
    }

    fun parseDeadlineZonedDateTime(
        isoString: String?,
        zone: ZoneId = DHAKA_ZONE
    ): ZonedDateTime? {
        val clean = isoString?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return null
        return try {
            Instant.parse(clean).atZone(zone)
        } catch (_: Exception) {
            null
        }
    }

    fun parseDeadlineLocalDate(
        isoString: String?,
        zone: ZoneId = DHAKA_ZONE
    ): LocalDate? {
        val clean = isoString?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return null
        return parseDeadlineZonedDateTime(clean, zone)?.toLocalDate() ?: try {
            LocalDate.parse(clean.take(10))
        } catch (_: Exception) {
            null
        }
    }

    fun isInCurrentMonth(
        isoString: String?,
        now: LocalDate = LocalDate.now(DHAKA_ZONE),
        zone: ZoneId = DHAKA_ZONE
    ): Boolean {
        val date = parseDeadlineLocalDate(isoString, zone) ?: return false
        return YearMonth.from(date) == YearMonth.from(now)
    }

    fun daysRemaining(
        isoString: String?,
        now: LocalDate = LocalDate.now(DHAKA_ZONE),
        zone: ZoneId = DHAKA_ZONE
    ): Long? {
        val date = parseDeadlineLocalDate(isoString, zone) ?: return null
        return ChronoUnit.DAYS.between(now, date)
    }

    fun formatShortDate(
        isoString: String?,
        zone: ZoneId = DHAKA_ZONE,
        includeTime: Boolean = false
    ): String {
        if (includeTime) {
            parseDeadlineZonedDateTime(isoString, zone)?.let {
                return it.format(shortDateTimeFormatter)
            }
        }
        val date = parseDeadlineLocalDate(isoString, zone) ?: return "No date"
        return date.format(shortDateFormatter)
    }

    fun formatFullDate(
        isoString: String?,
        zone: ZoneId = DHAKA_ZONE,
        includeTime: Boolean = false
    ): String {
        if (includeTime) {
            parseDeadlineZonedDateTime(isoString, zone)?.let {
                return it.format(fullDateTimeFormatter)
            }
        }
        val date = parseDeadlineLocalDate(isoString, zone) ?: return "Deadline unavailable"
        return date.format(fullDateFormatter)
    }

    fun formatCurrentMonthLabel(now: LocalDate = LocalDate.now(DHAKA_ZONE)): String {
        return now.format(monthHeaderFormatter).uppercase(Locale.ENGLISH)
    }

    fun isDeadlinePassed(
        org: GovtOrg,
        nowInstant: Instant = Instant.now(),
        zone: ZoneId = DHAKA_ZONE
    ): Boolean {
        val useExactTime = org.sector == JobSector.GOVT && org.govtSource == GovtSource.TELETALK
        return isDeadlinePassed(org.deadlineDateIso, nowInstant, zone, useExactTime)
    }

    fun isDeadlinePassed(
        isoString: String?,
        nowInstant: Instant = Instant.now(),
        zone: ZoneId = DHAKA_ZONE,
        useExactTime: Boolean = false
    ): Boolean {
        val clean = isoString?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return false
        if (useExactTime) {
            parseDeadlineZonedDateTime(clean, zone)?.let { deadlineDt ->
                return nowInstant.isAfter(deadlineDt.toInstant())
            }
        }
        val deadlineDate = parseDeadlineLocalDate(clean, zone) ?: return false
        val currentDate = nowInstant.atZone(zone).toLocalDate()
        return currentDate.isAfter(deadlineDate)
    }

    fun formatDaysLeftBadge(
        isoString: String?,
        now: LocalDate = LocalDate.now(DHAKA_ZONE),
        zone: ZoneId = DHAKA_ZONE
    ): String {
        val days = daysRemaining(isoString, now, zone) ?: return "—"
        return when {
            days < 0 -> "Closed"
            days == 0L -> "Today"
            days == 1L -> "1d left"
            else -> "${days}d left"
        }
    }
}
