package com.example.jobwidget.data

import android.content.Context
import com.example.jobwidget.widget.JobDeadlineWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate

class JobRepository(
    private val apiClient: TeletalkApiClient = TeletalkApiClient(),
    private val bpscApiClient: BpscApiClient = BpscApiClient(),
    private val ntrcaApiClient: NtrcaApiClient = NtrcaApiClient(),
    private val defenseApiClient: DefenseForcesApiClient = DefenseForcesApiClient(),
    private val privateApiClient: BdjobsPrivateApiClient = BdjobsPrivateApiClient(),
    private val bdrecruitApiClient: BdrecruitApiClient = BdrecruitApiClient(),
    private val nextjobzApiClient: NextjobzApiClient = NextjobzApiClient()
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
    ): Result<List<GovtOrg>> = withContext(Dispatchers.IO) {
        return@withContext try {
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

    suspend fun syncBdrecruitCategories(context: Context): Result<List<BdrecruitCategory>> =
        withContext(Dispatchers.IO) {
            return@withContext try {
                val categories = bdrecruitApiClient.fetchCategories()
                AppPreferences.saveBdrecruitCategories(context, categories)
                Result.success(categories)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun syncBdrecruitJobs(
        context: Context,
        categoryId: Int = AppPreferences.getBdrecruitCategoryId(context)
    ): Result<List<GovtOrg>> = withContext(Dispatchers.IO) {
        return@withContext try {
            val orgs = bdrecruitApiClient.fetchJobs(categoryId = categoryId)
            AppPreferences.saveBdrecruitOrgs(context, categoryId, orgs)
            JobDeadlineWidgetProvider.notifyDataChanged(context)
            Result.success(orgs)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun syncNextjobzJobs(
        context: Context,
        categoryId: Int = AppPreferences.getNextjobzCategoryId(context)
    ): Result<List<GovtOrg>> = withContext(Dispatchers.IO) {
        return@withContext try {
            val category = NextjobzCategory.fromId(categoryId)
            val orgs = nextjobzApiClient.fetchJobs(category)
            AppPreferences.saveNextjobzOrgs(context, category.id, orgs)
            JobDeadlineWidgetProvider.notifyDataChanged(context)
            Result.success(orgs)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun syncBpscCirculars(context: Context): Result<List<GovtOrg>> {
        return syncGovtSource(context, GovtSource.BPSC)
    }

    suspend fun syncGovtSource(context: Context, source: GovtSource): Result<List<GovtOrg>> {
        if (source == GovtSource.TELETALK) return syncAllOrgs(context)
        if (source == GovtSource.BSCS) {
            return Result.success(AppPreferences.loadGovtSourceOrgs(context, GovtSource.BSCS))
        }
        return try {
            val circulars = when (source) {
                GovtSource.BPSC -> bpscApiClient.fetchBpscCirculars()
                GovtSource.NTRCA -> ntrcaApiClient.fetchNtrcaCirculars()
                GovtSource.ARMY -> defenseApiClient.fetchArmyCirculars()
                GovtSource.NAVY -> defenseApiClient.fetchNavyCirculars()
                GovtSource.TELETALK, GovtSource.BSCS -> emptyList()
            }
            AppPreferences.saveGovtSourceOrgs(context, source, circulars)
            JobDeadlineWidgetProvider.notifyDataChanged(context)
            Result.success(circulars)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun syncAllOrgs(context: Context): Result<List<GovtOrg>> {
        return try {
            val token = AppPreferences.getToken(context)
            val existingById = AppPreferences.loadGovtSourceOrgs(context, GovtSource.TELETALK)
                .associateBy { it.id }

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
            AppPreferences.saveGovtSourceOrgs(context, GovtSource.TELETALK, enriched)
            JobDeadlineWidgetProvider.notifyDataChanged(context)
            Result.success(AppPreferences.loadCachedOrgs(context, JobSector.GOVT))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun loadAllPostVacanciesForOrg(
        context: Context,
        org: GovtOrg
    ): GovtOrg {
        if (org.sector == JobSector.GOVT && org.govtSource != GovtSource.TELETALK) {
            return org
        }
        val updatedOrg = if (org.sector == JobSector.PRIVATE) {
            privateApiClient.enrichAllPostsForCompany(org)
        } else {
            val token = AppPreferences.getToken(context)
            apiClient.enrichAllPostsForOrg(org, token)
        }

        if (org.sector == JobSector.GOVT) {
            val current = AppPreferences.loadGovtSourceOrgs(context, GovtSource.TELETALK)
            if (current.isNotEmpty()) {
                val updatedList = current.map { if (it.id == updatedOrg.id) updatedOrg else it }
                AppPreferences.saveGovtSourceOrgs(
                    context,
                    GovtSource.TELETALK,
                    updatedList,
                    AppPreferences.getGovtSourceSyncMs(context, GovtSource.TELETALK)
                )
            }
        } else {
            val current = AppPreferences.loadCachedOrgs(context, JobSector.PRIVATE)
            if (current.isNotEmpty()) {
                val updatedList = current.map { if (it.id == updatedOrg.id) updatedOrg else it }
                AppPreferences.saveCachedOrgs(
                    context,
                    updatedList,
                    AppPreferences.getLastSyncMs(context, JobSector.PRIVATE),
                    JobSector.PRIVATE
                )
            }
        }
        return updatedOrg
    }

    companion object {
        fun parseVacancyCount(post: JobPost): Int? {
            if (post.vacancyNotSpecific) return null
            val raw = post.vacancy?.trim().orEmpty().replace(",", "")
            if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) return null
            return raw.toIntOrNull()
        }

        fun sortPostsByVacancyDescending(posts: List<JobPost>): List<JobPost> {
            return posts.sortedByDescending { parseVacancyCount(it) ?: -1 }
        }

        fun sortByDaysLeftAscending(
            orgs: List<GovtOrg>,
            now: LocalDate = LocalDate.now(DeadlineUtils.DHAKA_ZONE)
        ): List<GovtOrg> {
            return orgs.sortedWith(
                compareBy<GovtOrg>(
                    { org ->
                        val days = DeadlineUtils.daysRemaining(org.deadlineDateIso, now)
                        when {
                            days != null && days >= 0L -> 0
                            days == null && !org.jobCreatedAt.isNullOrBlank() -> 1
                            days != null && days < 0L -> 2
                            else -> 3
                        }
                    },
                    { org ->
                        val days = DeadlineUtils.daysRemaining(org.deadlineDateIso, now)
                        when {
                            days != null && days >= 0L -> days
                            days == null && !org.jobCreatedAt.isNullOrBlank() -> {
                                -(DeadlineUtils.parseDeadlineLocalDate(org.jobCreatedAt, DeadlineUtils.DHAKA_ZONE)?.toEpochDay() ?: 0L)
                            }
                            days != null && days < 0L -> -days
                            else -> Long.MAX_VALUE
                        }
                    },
                    { it.displayShortName }
                )
            )
        }

        fun getCurrentMonthOrgs(
            orgs: List<GovtOrg>,
            now: LocalDate = LocalDate.now(DeadlineUtils.DHAKA_ZONE),
            nowInstant: Instant = if (now == LocalDate.now(DeadlineUtils.DHAKA_ZONE)) {
                Instant.now()
            } else {
                now.atStartOfDay(DeadlineUtils.DHAKA_ZONE).toInstant()
            }
        ): List<GovtOrg> {
            return sortByDaysLeftAscending(
                orgs.filter {
                    DeadlineUtils.isInCurrentMonth(it.deadlineDateIso, now) &&
                        !DeadlineUtils.isDeadlinePassed(it, nowInstant)
                },
                now
            )
        }
    }
}
