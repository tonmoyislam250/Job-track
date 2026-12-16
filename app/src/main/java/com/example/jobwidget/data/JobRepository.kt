package com.example.jobwidget.data

import android.content.Context
import com.example.jobwidget.widget.JobDeadlineWidgetProvider
import java.time.LocalDate

class JobRepository(
    private val apiClient: TeletalkApiClient = TeletalkApiClient(),
    private val privateApiClient: BdjobsPrivateApiClient = BdjobsPrivateApiClient()
) {
    fun getCachedOrgs(context: Context, sector: JobSector = JobSector.GOVT): List<GovtOrg> {
        return AppPreferences.loadCachedOrgs(context, sector)
    }

    fun getLastSyncMs(context: Context, sector: JobSector = JobSector.GOVT): Long {
        return AppPreferences.getLastSyncMs(context, sector)
    }

    suspend fun syncPrivateCompanies(
        context: Context,
        industryId: Int = AppPreferences.getPrivateIndustryId(context)
    ): Result<List<GovtOrg>> {
        return try {
            val existingById = AppPreferences.loadCachedOrgs(
                context,
                JobSector.PRIVATE,
                privateIndustryId = industryId
            ).associateBy { it.id }
            val freshCompanies = privateApiClient.fetchPrivateCompanies(industryId)
            val merged = freshCompanies.map { fresh ->
                val old = existingById[fresh.id] ?: return@map fresh
                val oldPostsById = old.posts.associateBy { it.id }
                val mergedPosts = fresh.posts.map { fp ->
                    val op = oldPostsById[fp.id]
                    val hasRichDetails = op != null && op.detailsLoaded &&
                        (!op.responsibilitiesText.isNullOrBlank() || !op.requirementsText.isNullOrBlank())
                    if (hasRichDetails) {
                        fp.copy(
                            detailsLoaded = true,
                            ageText = op!!.ageText ?: fp.ageText,
                            locationText = op.locationText ?: fp.locationText,
                            experienceText = op.experienceText ?: fp.experienceText,
                            responsibilitiesText = op.responsibilitiesText,
                            requirementsText = op.requirementsText
                        )
                    } else {
                        fp
                    }
                }
                val first = mergedPosts.firstOrNull()
                fresh.copy(
                    posts = mergedPosts,
                    ageText = first?.ageText ?: old.ageText,
                    locationText = first?.locationText ?: old.locationText,
                    experienceText = first?.experienceText ?: old.experienceText
                )
            }

            val enriched = privateApiClient.enrichCompaniesWithFirstJobDetails(merged)
            AppPreferences.saveCachedOrgs(
                context,
                enriched,
                sector = JobSector.PRIVATE,
                privateIndustryId = industryId
            )
            JobDeadlineWidgetProvider.notifyDataChanged(context)
            Result.success(enriched)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun syncAllOrgs(context: Context): Result<List<GovtOrg>> {
        return try {
            val token = AppPreferences.getToken(context)
            val existingById = AppPreferences.loadCachedOrgs(context).associateBy { it.id }

            val rawOrgs = apiClient.fetchAllOrgs(token)
            val mergedInput = rawOrgs.map { fresh ->
                val old = existingById[fresh.id] ?: return@map fresh
                val oldPostsById = old.posts.associateBy { it.id }
                val mergedPosts = fresh.posts.map { fp ->
                    val op = oldPostsById[fp.id]
                    if (op != null && op.detailsLoaded) {
                        fp.copy(
                            vacancy = op.vacancy,
                            vacancyNotSpecific = op.vacancyNotSpecific,
                            deadlineDateIso = op.deadlineDateIso,
                            advertisementFile = op.advertisementFile,
                            applicationSite = op.applicationSite,
                            minAge = op.minAge,
                            maxAge = op.maxAge,
                            detailsLoaded = true
                        )
                    } else {
                        fp
                    }
                }
                fresh.copy(
                    posts = mergedPosts,
                    deadlineDateIso = old.deadlineDateIso,
                    advertisementFile = old.advertisementFile,
                    applicationSite = old.applicationSite
                )
            }

            // Always fetch fresh first-job details for orgs missing details (or refresh all first-job details)
            val enriched = apiClient.enrichOrgsWithFirstJobDetails(mergedInput, token)
            AppPreferences.saveCachedOrgs(context, enriched)
            JobDeadlineWidgetProvider.notifyDataChanged(context)
            Result.success(enriched)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun loadAllPostVacanciesForOrg(
        context: Context,
        org: GovtOrg
    ): GovtOrg {
        val updatedOrg = if (org.sector == JobSector.PRIVATE) {
            privateApiClient.enrichAllPostsForCompany(org)
        } else {
            val token = AppPreferences.getToken(context)
            apiClient.enrichAllPostsForOrg(org, token)
        }

        val current = AppPreferences.loadCachedOrgs(context, org.sector)
        if (current.isNotEmpty()) {
            val updatedList = current.map { if (it.id == updatedOrg.id) updatedOrg else it }
            AppPreferences.saveCachedOrgs(
                context,
                updatedList,
                AppPreferences.getLastSyncMs(context, org.sector),
                org.sector
            )
        }
        return updatedOrg
    }

    companion object {
        fun sortByDaysLeftAscending(
            orgs: List<GovtOrg>,
            now: LocalDate = LocalDate.now(DeadlineUtils.DHAKA_ZONE)
        ): List<GovtOrg> {
            return orgs.sortedWith(
                compareBy<GovtOrg>(
                    { org ->
                        val days = DeadlineUtils.daysRemaining(org.deadlineDateIso, now)
                        when {
                            days == null -> 2
                            days < 0L -> 1
                            else -> 0
                        }
                    },
                    { org ->
                        val days = DeadlineUtils.daysRemaining(org.deadlineDateIso, now)
                        when {
                            days == null -> Long.MAX_VALUE
                            days < 0L -> -days
                            else -> days
                        }
                    },
                    { it.displayShortName }
                )
            )
        }

        fun getCurrentMonthOrgs(
            orgs: List<GovtOrg>,
            now: LocalDate = LocalDate.now(DeadlineUtils.DHAKA_ZONE)
        ): List<GovtOrg> {
            return sortByDaysLeftAscending(
                orgs.filter { DeadlineUtils.isInCurrentMonth(it.deadlineDateIso, now) },
                now
            )
        }
    }
}
