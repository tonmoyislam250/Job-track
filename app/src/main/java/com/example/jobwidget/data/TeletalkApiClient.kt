package com.example.jobwidget.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class TeletalkApiClient(
    private val client: OkHttpClient = defaultHttpClient()
) {
    companion object {
        private const val BASE_URL = "https://alljobs.teletalk.com.bd/api/v1/govt-jobs"
        private const val MAX_PAGES = 30

        fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        internal fun parseOrgListPage(jsonString: String): Pair<Int, List<GovtOrg>> {
            val root = JSONObject(jsonString)
            val totalCount = root.optInt("count", 0)
            val array = root.optJSONArray("govtOrgJobs") ?: return totalCount to emptyList()

            val orgs = ArrayList<GovtOrg>(array.length())
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val orgId = item.getInt("id")
                val jobsArr = item.optJSONArray("govt_jobs")
                val posts = if (jobsArr != null) {
                    ArrayList<JobPost>(jobsArr.length()).apply {
                        for (j in 0 until jobsArr.length()) {
                            val jobObj = jobsArr.getJSONObject(j)
                            add(
                                JobPost(
                                    id = jobObj.getInt("id"),
                                    jobTitle = jobObj.optString("job_title", "Untitled Post"),
                                    jobTitleBn = jobObj.optStringOrNull("job_title_bn"),
                                    organizationId = jobObj.optInt("organization_id", orgId)
                                )
                            )
                        }
                    }
                } else {
                    emptyList()
                }

                orgs.add(
                    GovtOrg(
                        id = orgId,
                        name = item.optString("name", "Unknown Organization"),
                        nameBn = item.optStringOrNull("name_bn"),
                        shortName = item.optString("short_name", ""),
                        logoPath = item.optStringOrNull("logo"),
                        website = item.optStringOrNull("website"),
                        jobCreatedAt = item.optStringOrNull("job_created_at"),
                        posts = posts
                    )
                )
            }
            return totalCount to orgs
        }

        internal fun parseJobDetails(jsonString: String): JobPostDetails? {
            val root = JSONObject(jsonString)
            val d = root.optJSONObject("details") ?: return null
            return JobPostDetails(
                id = d.getInt("id"),
                jobTitle = d.optString("job_title", ""),
                jobTitleBn = d.optStringOrNull("job_title_bn"),
                vacancy = d.optStringOrNull("vacancy"),
                vacancyNotSpecific = d.optBoolean("vacancy_not_specific", false),
                deadlineDateIso = d.optStringOrNull("deadline_date"),
                advertisementFile = d.optStringOrNull("advertisement_file"),
                applicationSite = d.optStringOrNull("application_site"),
                minAge = if (d.has("min_age") && !d.isNull("min_age")) d.optInt("min_age") else null,
                maxAge = if (d.has("max_age") && !d.isNull("max_age")) d.optInt("max_age") else null
            )
        }
    }

    @Throws(IOException::class)
    private fun executeGet(url: String, bearerToken: String): String {
        val cleanToken = bearerToken.trim().removePrefix("Bearer ").trim()
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", "GovtJobWidget/1.0")

        if (cleanToken.isNotEmpty()) {
            requestBuilder.header("Authorization", "Bearer $cleanToken")
        }

        client.newCall(requestBuilder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (response.isSuccessful) {
                return body
            }
            if ((response.code == 401 || response.code == 403) && cleanToken.isNotEmpty()) {
                // Retry once without expired/rejected token for public endpoints
                val fallbackReq = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept", "application/json")
                    .header("User-Agent", "GovtJobWidget/1.0")
                    .build()
                client.newCall(fallbackReq).execute().use { fallbackResp ->
                    val fallbackBody = fallbackResp.body?.string().orEmpty()
                    if (fallbackResp.isSuccessful) {
                        return fallbackBody
                    }
                    throw IOException("HTTP ${fallbackResp.code} for $url")
                }
            }
            throw IOException("HTTP ${response.code} for $url")
        }
    }

    suspend fun fetchAllOrgs(bearerToken: String): List<GovtOrg> = withContext(Dispatchers.IO) {
        val collected = LinkedHashMap<Int, GovtOrg>()
        var page = 1
        var totalCount = Int.MAX_VALUE

        while (page <= MAX_PAGES) {
            val url = "$BASE_URL/org-list?page=$page&limit=500"
            val body = executeGet(url, bearerToken)
            val (count, pageOrgs) = parseOrgListPage(body)
            if (count > 0) {
                totalCount = count
            }
            if (pageOrgs.isEmpty()) break

            for (org in pageOrgs) {
                collected[org.id] = org
            }
            if (collected.size >= totalCount) break
            page++
        }

        collected.values.toList()
    }

    suspend fun fetchJobDetails(jobId: Int, bearerToken: String): JobPostDetails? =
        withContext(Dispatchers.IO) {
            try {
                val url = "$BASE_URL/public-details?id=$jobId"
                val body = executeGet(url, bearerToken)
                parseJobDetails(body)
            } catch (_: Exception) {
                null
            }
        }

    suspend fun enrichOrgsWithFirstJobDetails(
        orgs: List<GovtOrg>,
        bearerToken: String,
        concurrency: Int = 8
    ): List<GovtOrg> = coroutineScope {
        val semaphore = Semaphore(concurrency)
        orgs.map { org ->
            async(Dispatchers.IO) {
                val firstId = org.firstJobId ?: return@async org
                val details = semaphore.withPermit {
                    fetchJobDetails(firstId, bearerToken)
                } ?: return@async org

                val updatedPosts = org.posts.map { post ->
                    if (post.id == firstId) {
                        post.copy(
                            vacancy = details.vacancy,
                            vacancyNotSpecific = details.vacancyNotSpecific,
                            deadlineDateIso = details.deadlineDateIso,
                            advertisementFile = details.advertisementFile,
                            applicationSite = details.applicationSite,
                            minAge = details.minAge,
                            maxAge = details.maxAge,
                            detailsLoaded = true
                        )
                    } else {
                        post
                    }
                }

                org.copy(
                    posts = updatedPosts,
                    deadlineDateIso = details.deadlineDateIso,
                    advertisementFile = details.advertisementFile,
                    applicationSite = details.applicationSite
                )
            }
        }.awaitAll()
    }

    suspend fun enrichAllPostsForOrg(
        org: GovtOrg,
        bearerToken: String,
        concurrency: Int = 6
    ): GovtOrg = coroutineScope {
        val semaphore = Semaphore(concurrency)
        val updatedPosts = org.posts.map { post ->
            if (post.detailsLoaded) {
                async { post }
            } else {
                async(Dispatchers.IO) {
                    val details = semaphore.withPermit {
                        fetchJobDetails(post.id, bearerToken)
                    } ?: return@async post
                    post.copy(
                        vacancy = details.vacancy,
                        vacancyNotSpecific = details.vacancyNotSpecific,
                        deadlineDateIso = details.deadlineDateIso,
                        advertisementFile = details.advertisementFile,
                        applicationSite = details.applicationSite,
                        minAge = details.minAge,
                        maxAge = details.maxAge,
                        detailsLoaded = true
                    )
                }
            }
        }.awaitAll()

        val firstWithDetails = updatedPosts.firstOrNull { it.deadlineDateIso != null || it.advertisementFile != null }
        org.copy(
            posts = updatedPosts,
            deadlineDateIso = org.deadlineDateIso ?: firstWithDetails?.deadlineDateIso,
            advertisementFile = org.advertisementFile ?: firstWithDetails?.advertisementFile,
            applicationSite = org.applicationSite ?: firstWithDetails?.applicationSite
        )
    }
}
