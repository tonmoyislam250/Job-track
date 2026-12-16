package com.example.jobwidget.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class BdjobsPrivateApiClient(
    private val client: OkHttpClient = defaultHttpClient()
) {
    companion object {
        private const val SEARCH_URL =
            "https://gateway.bdjobs.com/recruitment-account-test/api/JobSearch/GetJobSearch"
        private const val PAGE_SIZE = 50
        private const val MAX_PAGES = 4 // 200 latest active private sector jobs

        fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        internal fun parsePrivateJobsPage(jsonString: String): Pair<Int, List<GovtOrg>> {
            val root = JSONObject(jsonString)
            val data = root.optJSONArray("data") ?: return 0 to emptyList()
            val totalPages = root.optJSONObject("common")?.optInt("totalpages", 1) ?: 1

            val groupedByCompany = LinkedHashMap<String, MutableList<JobPost>>()
            val companyLogos = HashMap<String, String?>()

            for (i in 0 until data.length()) {
                val item = data.getJSONObject(i)
                val jobId = item.optString("Jobid", "").trim().toIntOrNull() ?: continue
                val jobTitle = item.optString("jobTitle", "Untitled Role").trim()
                val companyName = item.optString("companyName", "Private Company").trim()
                    .ifEmpty { "Private Company" }

                val deadlineIso = item.optStringOrNull("deadlineDB")
                val vacanciesInt = item.optInt("Vacancies", 0)
                val vacancyStr = if (vacanciesInt > 0) vacanciesInt.toString() else null
                val vacancyNotSpecific = vacanciesInt <= 0

                val location = item.optStringOrNull("location")
                val experience = item.optStringOrNull("experience")
                val salaryText = formatSalary(item.optJSONObject("Salary"))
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
                    detailsLoaded = true,
                    metaSubtitle = subtitle
                )

                groupedByCompany.getOrPut(companyName) { mutableListOf() }.add(post)
            }

            val orgs = groupedByCompany.entries.map { (companyName, posts) ->
                val orgId = posts.first().organizationId
                val earliestDeadline = posts
                    .mapNotNull { it.deadlineDateIso }
                    .minByOrNull { DeadlineUtils.parseDeadlineLocalDate(it)?.toEpochDay() ?: Long.MAX_VALUE }
                val firstUrl = posts.firstOrNull()?.applicationSite

                GovtOrg(
                    id = orgId,
                    name = companyName,
                    nameBn = null,
                    shortName = "PVT",
                    logoPath = companyLogos[companyName],
                    website = firstUrl,
                    posts = posts,
                    deadlineDateIso = earliestDeadline,
                    advertisementFile = null,
                    applicationSite = firstUrl,
                    sector = JobSector.PRIVATE
                )
            }

            return totalPages to orgs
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

    suspend fun fetchPrivateCompanies(): List<GovtOrg> = withContext(Dispatchers.IO) {
        val allPostsByCompany = LinkedHashMap<String, MutableList<JobPost>>()
        val companyMeta = HashMap<String, GovtOrg>()

        for (page in 1..MAX_PAGES) {
            val url = "$SEARCH_URL?isPro=1&rpp=$PAGE_SIZE&pg=$page"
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

            val (totalPages, pageOrgs) = parsePrivateJobsPage(body)
            if (pageOrgs.isEmpty()) break

            for (org in pageOrgs) {
                allPostsByCompany.getOrPut(org.name) { mutableListOf() }.addAll(org.posts)
                if (!companyMeta.containsKey(org.name)) {
                    companyMeta[org.name] = org
                }
            }
            if (page >= totalPages) break
        }

        allPostsByCompany.entries.mapNotNull { (companyName, posts) ->
            val base = companyMeta[companyName] ?: return@mapNotNull null
            val uniquePosts = posts.distinctBy { it.id }
            val earliestDeadline = uniquePosts
                .mapNotNull { it.deadlineDateIso }
                .minByOrNull { DeadlineUtils.parseDeadlineLocalDate(it)?.toEpochDay() ?: Long.MAX_VALUE }
            base.copy(
                posts = uniquePosts,
                deadlineDateIso = earliestDeadline ?: base.deadlineDateIso,
                applicationSite = uniquePosts.firstOrNull()?.applicationSite ?: base.applicationSite
            )
        }
    }
}
