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
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class BdjobsJobDetailData(
    val age: String?,
    val location: String?,
    val experience: String?,
    val responsibilities: String?,
    val requirements: String?
)

class BdjobsPrivateApiClient(
    private val client: OkHttpClient = defaultHttpClient()
) {
    companion object {
        private const val SEARCH_URL =
            "https://api.bdjobs.com/jobs/api/v1/JobSearch/GetJobSearch"
        private const val DETAILS_URL =
            "https://api.bdjobs.com/jobs/api/v1/JobSubsystem/jobDetails"
        private const val PAGE_SIZE = 50
        private const val MAX_PAGES = 4 // 200 latest active private sector jobs per industry
        private const val ALL_JOBS_PAGE_SIZE = 500
        private const val ALL_JOBS_MAX_PAGES = 50 // up to 25,000 active jobs across all categories

        internal fun buildSearchUrl(
            industryId: Int = BdjobsIndustries.DEFAULT_INDUSTRY_ID,
            page: Int = 1,
            pageSize: Int = PAGE_SIZE
        ): String {
            return if (industryId == BdjobsIndustries.ALL_JOBS_INDUSTRY_ID) {
                "$SEARCH_URL?rpp=$pageSize&pg=$page"
            } else {
                "$SEARCH_URL?industry=$industryId&rpp=$pageSize&pg=$page"
            }
        }

        fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        internal fun parsePrivateJobsPage(jsonString: String): Pair<Int, List<GovtOrg>> {
            val root = JSONObject(jsonString)
            val premiumData = root.optJSONArray("premiumData")
            val data = root.optJSONArray("data")
            if (premiumData == null && data == null) return 0 to emptyList()
            val totalPages = root.optJSONObject("common")?.optInt("totalpages", 1) ?: 1

            val groupedByCompany = LinkedHashMap<String, MutableList<JobPost>>()
            val companyLogos = HashMap<String, String?>()

            fun collectJobs(array: JSONArray?) {
                if (array == null) return
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val jobId = item.optString("Jobid", "").trim().toIntOrNull() ?: continue
                    val jobTitle = item.optString("jobTitle", "Untitled Role").trim()
                    val companyName = item.optString("companyName", "Private Company").trim()
                        .ifEmpty { "Private Company" }

                    val deadlineIso = item.optStringOrNull("deadlineDB")
                    val vacanciesInt = item.optInt("Vacancies", 0)
                    val vacancyStr = if (vacanciesInt > 0) vacanciesInt.toString() else null
                    val vacancyNotSpecific = vacanciesInt <= 0

                    val location = cleanField(item.optStringOrNull("location"))
                    val experience = cleanField(item.optStringOrNull("experience"))
                    val salaryObj = item.optJSONObject("Salary")
                    val salaryText = if (salaryObj != null) {
                        formatSalary(salaryObj)
                    } else {
                        cleanField(item.optStringOrNull("Salary"))
                    }
                    val subtitle = listOfNotNull(location, experience, salaryText)
                        .joinToString(" • ")
                        .ifBlank { null }

                    val detailsUrl = "https://bdjobs.com/h/details/$jobId"
                    val logoUrl = item.optStringOrNull("logoUrl")
                    if (!companyLogos.containsKey(companyName) && logoUrl != null) {
                        companyLogos[companyName] = logoUrl
                    }

                    val orgId = -abs(companyName.lowercase().hashCode()).let { if (it == 0) -1 else it }
                    val post = JobPost(
                        id = jobId,
                        jobTitle = jobTitle,
                        jobTitleBn = null,
                        organizationId = orgId,
                        vacancy = vacancyStr,
                        vacancyNotSpecific = vacancyNotSpecific,
                        deadlineDateIso = deadlineIso,
                        advertisementFile = null,
                        applicationSite = detailsUrl,
                        detailsLoaded = false,
                        metaSubtitle = subtitle,
                        locationText = location,
                        experienceText = experience
                    )

                    groupedByCompany.getOrPut(companyName) { mutableListOf() }.add(post)
                }
            }

            collectJobs(premiumData)
            collectJobs(data)

            val orgs = groupedByCompany.entries.map { (companyName, posts) ->
                val orgId = posts.first().organizationId
                val earliestDeadline = posts
                    .mapNotNull { it.deadlineDateIso }
                    .minByOrNull { DeadlineUtils.parseDeadlineLocalDate(it)?.toEpochDay() ?: Long.MAX_VALUE }
                val first = posts.firstOrNull()

                GovtOrg(
                    id = orgId,
                    name = companyName,
                    nameBn = null,
                    shortName = "PVT",
                    logoPath = companyLogos[companyName],
                    website = first?.applicationSite,
                    posts = posts,
                    deadlineDateIso = earliestDeadline,
                    advertisementFile = null,
                    applicationSite = first?.applicationSite,
                    sector = JobSector.PRIVATE,
                    locationText = first?.locationText,
                    experienceText = first?.experienceText
                )
            }

            return totalPages to orgs
        }

        internal fun parseJobDetailJson(jsonString: String): BdjobsJobDetailData? {
            if (jsonString.isBlank()) return null
            return try {
                val root = JSONObject(jsonString)
                val dataArr = root.optJSONArray("data") ?: return null
                if (dataArr.length() == 0) return null
                val d = dataArr.getJSONObject(0)

                val age = cleanField(d.optStringOrNull("Age"))
                val location = cleanField(d.optStringOrNull("JobLocation"))
                val rawExp = htmlToBullets(d.optStringOrNull("experience"))
                val experienceSummary = rawExp?.lineSequence()
                    ?.map { it.removePrefix("• ").trim() }
                    ?.firstOrNull { it.isNotEmpty() }

                val responsibilities = htmlToBullets(d.optStringOrNull("JobDescription"))

                val edu = htmlToBullets(d.optStringOrNull("EducationRequirements"))
                val additional = htmlToBullets(d.optStringOrNull("AdditionJobRequirements"))
                val skills = cleanField(d.optStringOrNull("SkillsRequired"))

                val reqSections = buildList {
                    if (!edu.isNullOrBlank()) add("Education\n$edu")
                    if (!rawExp.isNullOrBlank()) add("Experience\n$rawExp")
                    if (!additional.isNullOrBlank()) add("Additional Requirements\n$additional")
                    if (!skills.isNullOrBlank()) add("Skills\n• $skills")
                }
                val requirements = reqSections.joinToString("\n\n").ifBlank { null }

                BdjobsJobDetailData(
                    age = age,
                    location = location,
                    experience = experienceSummary,
                    responsibilities = responsibilities,
                    requirements = requirements
                )
            } catch (_: Exception) {
                null
            }
        }

        internal fun htmlToBullets(rawHtml: String?): String? {
            val clean = rawHtml?.trim().orEmpty()
            if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return null

            var text = clean
                .replace(Regex("(?i)<li[^>]*>"), "\n• ")
                .replace(Regex("(?i)</li>"), "")
                .replace(Regex("(?i)<br\\s*/?>"), "\n")
                .replace(Regex("(?i)</p>|</div>"), "\n")
                .replace(Regex("<[^>]+>"), "")

            text = decodeHtmlEntities(text)

            val lines = text.lineSequence()
                .map { it.replace(Regex("[ \\t\\xA0]+"), " ").trim() }
                .filter { it.isNotEmpty() && it != "•" }
                .map { line ->
                    if (line.startsWith("•")) {
                        "• " + line.removePrefix("•").trim()
                    } else {
                        line
                    }
                }
                .toList()

            return lines.joinToString("\n").ifBlank { null }
        }

        private fun decodeHtmlEntities(input: String): String {
            return input
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&nbsp;", " ")
                .replace("&#x27;", "'")
        }

        private fun cleanField(raw: String?): String? {
            val v = raw?.trim().orEmpty()
            if (v.isEmpty() ||
                v.equals("null", ignoreCase = true) ||
                v.equals("na", ignoreCase = true) ||
                v.equals("n/a", ignoreCase = true) ||
                v == "--"
            ) {
                return null
            }
            return v
        }

        private fun formatSalary(salaryObj: JSONObject?): String? {
            if (salaryObj == null) return null
            if (salaryObj.optBoolean("HideSalary", false)) return null
            if (salaryObj.optBoolean("IsNegotiable", false)) return "Negotiable"
            val range = salaryObj.optStringOrNull("SalaryRange")
            if (range != null) return range
            val min = salaryObj.optInt("MinSalary", 0)
            val max = salaryObj.optInt("MaxSalary", 0)
            return when {
                min > 0 && max > 0 -> "৳$min–$max"
                min > 0 -> "৳$min+"
                max > 0 -> "Up to ৳$max"
                else -> null
            }
        }
    }

    private fun fetchJobsPage(
        industryId: Int,
        page: Int,
        pageSize: Int
    ): Pair<Int, List<GovtOrg>> {
        val url = buildSearchUrl(industryId = industryId, page = page, pageSize = pageSize)
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", "JobTrackingApp/1.0")
            .build()

        val body = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} from Bdjobs API")
            }
            response.body?.string().orEmpty()
        }

        return parsePrivateJobsPage(body)
    }

    suspend fun fetchPrivateCompanies(
        industryId: Int = BdjobsIndustries.DEFAULT_INDUSTRY_ID
    ): List<GovtOrg> = withContext(Dispatchers.IO) {
        val isAllJobs = industryId == BdjobsIndustries.ALL_JOBS_INDUSTRY_ID
        val pageSize = if (isAllJobs) ALL_JOBS_PAGE_SIZE else PAGE_SIZE
        val maxPages = if (isAllJobs) ALL_JOBS_MAX_PAGES else MAX_PAGES

        val allPostsByCompany = LinkedHashMap<String, MutableList<JobPost>>()
        val companyMeta = HashMap<String, GovtOrg>()

        fun collectPageOrgs(pageOrgs: List<GovtOrg>) {
            for (org in pageOrgs) {
                allPostsByCompany.getOrPut(org.name) { mutableListOf() }.addAll(org.posts)
                if (!companyMeta.containsKey(org.name)) {
                    companyMeta[org.name] = org
                }
            }
        }

        val (totalPages, firstPageOrgs) = fetchJobsPage(industryId, page = 1, pageSize = pageSize)
        if (firstPageOrgs.isEmpty()) return@withContext emptyList()
        collectPageOrgs(firstPageOrgs)

        val lastPage = minOf(totalPages, maxPages)
        if (lastPage >= 2) {
            val semaphore = Semaphore(4)
            val remainingPages = coroutineScope {
                (2..lastPage).map { page ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            fetchJobsPage(industryId, page = page, pageSize = pageSize).second
                        }
                    }
                }.awaitAll()
            }
            for (pageOrgs in remainingPages) {
                collectPageOrgs(pageOrgs)
            }
        }

        allPostsByCompany.entries.mapNotNull { (companyName, posts) ->
            val base = companyMeta[companyName] ?: return@mapNotNull null
            val uniquePosts = posts.distinctBy { it.id }
            val earliestDeadline = uniquePosts
                .mapNotNull { it.deadlineDateIso }
                .minByOrNull { DeadlineUtils.parseDeadlineLocalDate(it)?.toEpochDay() ?: Long.MAX_VALUE }
            val first = uniquePosts.firstOrNull()
            base.copy(
                posts = uniquePosts,
                deadlineDateIso = earliestDeadline ?: base.deadlineDateIso,
                applicationSite = first?.applicationSite ?: base.applicationSite,
                locationText = first?.locationText ?: base.locationText,
                experienceText = first?.experienceText ?: base.experienceText
            )
        }
    }

    suspend fun fetchPrivateJobDetails(jobId: Int): BdjobsJobDetailData? = withContext(Dispatchers.IO) {
        val urls = listOf(
            "$DETAILS_URL?jobId=$jobId",
            "$DETAILS_URL?jobId=$jobId&ln=1"
        )
        for (url in urls) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept", "application/json")
                    .header("User-Agent", "JobTrackingApp/1.0")
                    .build()
                val parsed = client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) null
                    else parseJobDetailJson(response.body?.string().orEmpty())
                }
                if (parsed != null) return@withContext parsed
            } catch (_: Exception) {
            }
        }
        null
    }

    suspend fun enrichCompaniesWithFirstJobDetails(
        orgs: List<GovtOrg>,
        maxToEnrich: Int = 80,
        concurrency: Int = 10
    ): List<GovtOrg> = coroutineScope {
        val sorted = JobRepository.sortByDaysLeftAscending(orgs)
        val semaphore = Semaphore(concurrency)
        sorted.mapIndexed { index, org ->
            if (index >= maxToEnrich) {
                async { org }
            } else {
                async(Dispatchers.IO) {
                    val firstPost = org.posts.firstOrNull() ?: return@async org
                    val alreadyHasRich = firstPost.detailsLoaded &&
                        (!firstPost.responsibilitiesText.isNullOrBlank() || !firstPost.requirementsText.isNullOrBlank())
                    if (alreadyHasRich) return@async org
                    val details = semaphore.withPermit {
                        fetchPrivateJobDetails(firstPost.id)
                    } ?: return@async org

                    val updatedFirst = applyDetailsToPost(firstPost, details)
                    val updatedPosts = org.posts.map { if (it.id == firstPost.id) updatedFirst else it }
                    org.copy(
                        posts = updatedPosts,
                        ageText = updatedFirst.ageText ?: org.ageText,
                        locationText = updatedFirst.locationText ?: org.locationText,
                        experienceText = updatedFirst.experienceText ?: org.experienceText
                    )
                }
            }
        }.awaitAll()
    }

    suspend fun enrichAllPostsForCompany(
        org: GovtOrg,
        concurrency: Int = 6
    ): GovtOrg = coroutineScope {
        val semaphore = Semaphore(concurrency)
        val updatedPosts = org.posts.map { post ->
            val alreadyHasRich = post.detailsLoaded &&
                (!post.responsibilitiesText.isNullOrBlank() || !post.requirementsText.isNullOrBlank())
            if (alreadyHasRich) {
                async { post }
            } else {
                async(Dispatchers.IO) {
                    val details = semaphore.withPermit {
                        fetchPrivateJobDetails(post.id)
                    } ?: return@async post
                    applyDetailsToPost(post, details)
                }
            }
        }.awaitAll()

        val first = updatedPosts.firstOrNull()
        org.copy(
            posts = updatedPosts,
            ageText = first?.ageText ?: org.ageText,
            locationText = first?.locationText ?: org.locationText,
            experienceText = first?.experienceText ?: org.experienceText
        )
    }

    private fun applyDetailsToPost(post: JobPost, details: BdjobsJobDetailData): JobPost {
        val loc = details.location ?: post.locationText
        val exp = details.experience ?: post.experienceText
        val age = details.age ?: post.ageText
        return post.copy(
            detailsLoaded = true,
            ageText = age,
            locationText = loc,
            experienceText = exp,
            responsibilitiesText = details.responsibilities,
            requirementsText = details.requirements
        )
    }
}
