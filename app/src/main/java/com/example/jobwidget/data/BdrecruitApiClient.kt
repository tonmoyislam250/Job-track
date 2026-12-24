package com.example.jobwidget.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class BdrecruitApiClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    fun fetchCategories(): List<BdrecruitCategory> {
        val merged = fetchPaginatedJsonArray(
            urlForPage = { page ->
                "$BASE_URL/wp-json/wp/v2/job_listing_category?per_page=100&hide_empty=true&page=$page"
            },
            maxPages = MAX_CATEGORY_PAGES
        )
        return parseCategoriesArray(merged)
    }

    fun fetchJobs(categoryId: Int = 0, perPage: Int = 100): List<GovtOrg> {
        val catParam = if (categoryId > 0) "&job_listing_category=$categoryId" else ""
        val merged = fetchPaginatedJsonArray(
            urlForPage = { page ->
                "$BASE_URL/wp-json/wp/v2/job_listing?per_page=$perPage&page=$page$catParam"
            },
            maxPages = MAX_JOB_PAGES
        )
        return parseJobsArray(merged)
    }

    private fun fetchPaginatedJsonArray(
        urlForPage: (Int) -> String,
        maxPages: Int
    ): JSONArray {
        val (firstBody, totalPages) = executeGetWithTotalPages(urlForPage(1))
        if (firstBody.isBlank()) return JSONArray()
        val combined = JSONArray(firstBody)
        val pagesToFetch = totalPages.coerceIn(1, maxPages)
        for (page in 2..pagesToFetch) {
            try {
                val (pageBody, _) = executeGetWithTotalPages(urlForPage(page))
                if (pageBody.isBlank()) continue
                val pageArr = JSONArray(pageBody)
                for (i in 0 until pageArr.length()) {
                    combined.put(pageArr.get(i))
                }
            } catch (_: Exception) {
                break
            }
        }
        return combined
    }

    private fun executeGetWithTotalPages(url: String): Pair<String, Int> {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Android 14; Mobile) JobWidget/1.0")
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("bdRecruit HTTP ${response.code}")
            }
            val totalPages = response.header("X-WP-TotalPages")?.toIntOrNull() ?: 1
            return body to totalPages
        }
    }

    companion object {
        private const val BASE_URL = "https://bdrecruit.net"
        private const val MAX_JOB_PAGES = 10
        private const val MAX_CATEGORY_PAGES = 5
        private const val DEFAULT_SITE_LOGO =
            "https://bdrecruit.net/wp-content/uploads/2025/09/Untitled-design.png"

        val DEFAULT_CATEGORIES: List<BdrecruitCategory> = listOf(
            BdrecruitCategory(0, "All Categories", "all", 0)
        )

        internal fun parseCategoriesJson(jsonString: String): List<BdrecruitCategory> {
            if (jsonString.isBlank()) return DEFAULT_CATEGORIES
            return parseCategoriesArray(JSONArray(jsonString))
        }

        internal fun parseCategoriesArray(arr: JSONArray): List<BdrecruitCategory> {
            val parsed = ArrayList<BdrecruitCategory>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optInt("id", 0)
                val name = decodeHtmlEntities(obj.optString("name", "")).trim()
                val slug = obj.optString("slug", "").trim()
                val count = obj.optInt("count", 0)
                if (id > 0 && name.isNotEmpty() && count > 0) {
                    parsed.add(BdrecruitCategory(id = id, name = name, slug = slug, count = count))
                }
            }
            val sorted = parsed.sortedWith(
                compareByDescending<BdrecruitCategory> { it.count }.thenBy { it.name.lowercase() }
            )
            return listOf(BdrecruitCategory(0, "All Categories", "all", 0)) + sorted
        }

        internal fun parseJobsJson(jsonString: String): List<GovtOrg> {
            if (jsonString.isBlank()) return emptyList()
            return parseJobsArray(JSONArray(jsonString))
        }

        internal fun parseJobsArray(arr: JSONArray): List<GovtOrg> {
            val groupedByCompany = LinkedHashMap<String, MutableList<JobPost>>()
            val companyLogos = HashMap<String, String>()
            val companyLocations = HashMap<String, String>()
            val companyExperiences = HashMap<String, String>()

            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val postId = obj.optInt("id", 0)
                if (postId <= 0) continue

                val rawTitle = decodeHtmlEntities(
                    obj.optJSONObject("title")?.optString("rendered", "").orEmpty()
                ).trim()
                if (rawTitle.isEmpty()) continue

                val link = obj.optStringOrNull("link")
                val contentHtml = obj.optJSONObject("content")?.optString("rendered", "").orEmpty()
                val metas = obj.optJSONObject("metas")

                val companyName = extractCompanyName(metas, rawTitle)
                val cleanTitle = cleanJobTitle(rawTitle, companyName)
                val logoUrl = metas?.optStringOrNull("_job_logo") ?: DEFAULT_SITE_LOGO
                val deadlineIso = metas?.optStringOrNull("_job_expiry_date")
                    ?.take(10)
                    ?.takeIf { it.length == 10 && it[4] == '-' && it[7] == '-' }

                val applyUrl = metas?.optStringOrNull("_job_apply_url") ?: link
                val experience = metas?.optStringOrNull("_job_experience")
                val location = extractLocation(metas)
                val jobTypes = extractMapValues(metas?.optJSONObject("_job_type"))
                val categories = extractMapValues(metas?.optJSONObject("_job_category"))
                val qualifications = extractStringArray(metas?.optJSONArray("_job_qualification"))
                val industries = extractStringArray(metas?.optJSONArray("_job_industry"))
                val salary = extractSalary(metas, contentHtml)
                val gender = metas?.optStringOrNull("_job_gender")

                val parsedSections = parseContentSections(contentHtml)
                val ageText = parsedSections.age ?: extractInlineField(contentHtml, "Age")

                val subtitleParts = buildList {
                    if (jobTypes.isNotEmpty()) add(jobTypes.joinToString(", "))
                    if (!salary.isNullOrBlank()) add(salary)
                    if (!location.isNullOrBlank()) add(location)
                    if (!experience.isNullOrBlank()) add("Exp: $experience")
                }

                val reqSections = buildList {
                    if (qualifications.isNotEmpty()) {
                        add("Education\n• ${qualifications.joinToString("\n• ")}")
                    }
                    if (!experience.isNullOrBlank()) {
                        add("Experience\n• $experience")
                    }
                    if (!parsedSections.whoCanApply.isNullOrBlank()) {
                        add("Who Can Apply\n${parsedSections.whoCanApply}")
                    }
                    if (!parsedSections.skills.isNullOrBlank()) {
                        add("Knowledge & Skills\n${parsedSections.skills}")
                    }
                    if (!parsedSections.otherRequirements.isNullOrBlank()) {
                        add("Requirements\n${parsedSections.otherRequirements}")
                    }
                    val metaBullets = buildList {
                        if (jobTypes.isNotEmpty()) add("Job Type: ${jobTypes.joinToString(", ")}")
                        if (categories.isNotEmpty()) add("Category: ${categories.joinToString(", ")}")
                        if (industries.isNotEmpty()) add("Industry: ${industries.joinToString(", ")}")
                        if (!salary.isNullOrBlank()) add("Salary / Stipend: $salary")
                        if (!gender.isNullOrBlank()) add("Gender: $gender")
                        if (!location.isNullOrBlank()) add("Location: $location")
                        if (!parsedSections.howToApply.isNullOrBlank()) add("How to Apply: ${parsedSections.howToApply}")
                    }
                    if (metaBullets.isNotEmpty()) {
                        add("Job Details\n• ${metaBullets.joinToString("\n• ")}")
                    }
                }

                val respSections = buildList {
                    if (!parsedSections.aboutRole.isNullOrBlank()) {
                        add(parsedSections.aboutRole)
                    }
                    if (!parsedSections.responsibilities.isNullOrBlank()) {
                        add("Responsibilities\n${parsedSections.responsibilities}")
                    }
                    if (!parsedSections.benefits.isNullOrBlank()) {
                        add("What Company Offers\n${parsedSections.benefits}")
                    }
                }

                if (!companyLogos.containsKey(companyName)) {
                    companyLogos[companyName] = logoUrl
                }
                if (!location.isNullOrBlank() && !companyLocations.containsKey(companyName)) {
                    companyLocations[companyName] = location
                }
                if (!experience.isNullOrBlank() && !companyExperiences.containsKey(companyName)) {
                    companyExperiences[companyName] = experience
                }

                val orgId = -abs("bdrecruit_${companyName.lowercase()}".hashCode()).let {
                    if (it == 0) -1 else it
                }

                val post = JobPost(
                    id = postId,
                    jobTitle = cleanTitle,
                    jobTitleBn = null,
                    organizationId = orgId,
                    vacancy = null,
                    vacancyNotSpecific = true,
                    deadlineDateIso = deadlineIso,
                    advertisementFile = null,
                    applicationSite = applyUrl,
                    detailsLoaded = true,
                    metaSubtitle = subtitleParts.joinToString(" • ").ifBlank { "bdRecruit" },
                    ageText = ageText,
                    locationText = location,
                    experienceText = experience,
                    responsibilitiesText = respSections.joinToString("\n\n").ifBlank { null },
                    requirementsText = reqSections.joinToString("\n\n").ifBlank { null }
                )

                groupedByCompany.getOrPut(companyName) { mutableListOf() }.add(post)
            }

            return groupedByCompany.entries.map { (companyName, posts) ->
                val orgId = posts.first().organizationId
                val earliestDeadline = posts
                    .mapNotNull { it.deadlineDateIso }
                    .minByOrNull { DeadlineUtils.parseDeadlineLocalDate(it)?.toEpochDay() ?: Long.MAX_VALUE }
                val first = posts.firstOrNull()

                GovtOrg(
                    id = orgId,
                    name = companyName,
                    nameBn = null,
                    shortName = "BDREC",
                    logoPath = companyLogos[companyName],
                    website = first?.applicationSite,
                    posts = posts,
                    deadlineDateIso = earliestDeadline,
                    advertisementFile = null,
                    applicationSite = first?.applicationSite,
                    sector = JobSector.PRIVATE,
                    ageText = first?.ageText,
                    locationText = companyLocations[companyName] ?: first?.locationText,
                    experienceText = companyExperiences[companyName] ?: first?.experienceText
                )
            }
        }

        private fun extractCompanyName(metas: JSONObject?, rawTitle: String): String {
            val fromMeta = metas?.optStringOrNull("custom-text-26265766")
                ?.let { decodeHtmlEntities(it).trim() }
                ?.takeIf { it.isNotEmpty() }
            if (fromMeta != null) return fromMeta

            val pipeIdx = rawTitle.lastIndexOf('|')
            if (pipeIdx in 1 until rawTitle.length - 1) {
                val afterPipe = rawTitle.substring(pipeIdx + 1).trim()
                if (afterPipe.isNotEmpty()) return afterPipe
            }
            return "bdRecruit"
        }

        private fun cleanJobTitle(rawTitle: String, companyName: String): String {
            val pipeIdx = rawTitle.lastIndexOf('|')
            if (pipeIdx > 0) {
                val prefix = rawTitle.substring(0, pipeIdx).trim()
                val suffix = rawTitle.substring(pipeIdx + 1).trim()
                if (prefix.isNotEmpty() &&
                    (companyName.contains(suffix, ignoreCase = true) || suffix.contains(companyName, ignoreCase = true))
                ) {
                    return prefix
                }
            }
            return rawTitle
        }

        private fun extractLocation(metas: JSONObject?): String? {
            if (metas == null) return null
            val addr = metas.optStringOrNull("_job_address")?.let { decodeHtmlEntities(it).trim() }
            val locValues = extractMapValues(metas.optJSONObject("_job_location"))
            return addr?.takeIf { it.isNotEmpty() } ?: locValues.firstOrNull()
        }

        private fun extractSalary(metas: JSONObject?, contentHtml: String): String? {
            val rawSalary = metas?.optStringOrNull("_job_salary")?.trim().orEmpty()
            val salaryType = metas?.optStringOrNull("_job_salary_type")?.trim().orEmpty()
            if (rawSalary.isNotEmpty()) {
                return if (salaryType.isNotEmpty()) "$rawSalary ($salaryType)" else rawSalary
            }
            return extractInlineField(contentHtml, "Salary")
                ?: extractInlineField(contentHtml, "Stipend")
        }

        private fun extractMapValues(obj: JSONObject?): List<String> {
            if (obj == null) return emptyList()
            val out = ArrayList<String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = decodeHtmlEntities(obj.optString(k, "")).trim()
                if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                    out.add(v)
                }
            }
            return out
        }

        private fun extractStringArray(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val v = decodeHtmlEntities(arr.optString(i, "")).trim()
                if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                    out.add(v)
                }
            }
            return out
        }

        private fun extractInlineField(html: String, label: String): String? {
            val regex = Regex(
                """<strong>\s*${Regex.escape(label)}\s*:?\s*</strong>\s*([^<\n]+)""",
                RegexOption.IGNORE_CASE
            )
            val match = regex.find(html) ?: return null
            return decodeHtmlEntities(match.groupValues[1]).trim().takeIf { it.isNotEmpty() }
        }

        private data class ParsedContentSections(
            val aboutRole: String? = null,
            val responsibilities: String? = null,
            val whoCanApply: String? = null,
            val skills: String? = null,
            val otherRequirements: String? = null,
            val benefits: String? = null,
            val howToApply: String? = null,
            val age: String? = null
        )

        private fun parseContentSections(html: String): ParsedContentSections {
            if (html.isBlank()) return ParsedContentSections()
            val headingRegex = Regex("""<h[23][^>]*>(.*?)</h[23]>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            val matches = headingRegex.findAll(html).toList()
            if (matches.isEmpty()) {
                return ParsedContentSections(aboutRole = htmlToReadableText(html))
            }

            var aboutRole: String? = null
            var responsibilities: String? = null
            var whoCanApply: String? = null
            var skills: String? = null
            var otherReq: String? = null
            var benefits: String? = null
            var howToApply: String? = null

            for (i in matches.indices) {
                val heading = decodeHtmlEntities(matches[i].groupValues[1].replace(Regex("<[^>]+>"), "")).trim()
                val start = matches[i].range.last + 1
                val end = if (i + 1 < matches.size) matches[i + 1].range.first else html.length
                val sectionBody = htmlToReadableText(html.substring(start, end)) ?: continue

                val lower = heading.lowercase()
                when {
                    lower.contains("about the role") || lower.contains("overview") || lower.contains("summary") ->
                        aboutRole = sectionBody
                    lower.contains("responsibilit") || lower.contains("duties") || lower.contains("what you'll do") ->
                        responsibilities = sectionBody
                    lower.contains("who can apply") || lower.contains("eligib") || lower.contains("qualification") ->
                        whoCanApply = sectionBody
                    lower.contains("skill") || lower.contains("competenc") ->
                        skills = sectionBody
                    lower.contains("requirement") ->
                        otherReq = sectionBody
                    lower.contains("offer") || lower.contains("benefit") || lower.contains("compensation") || lower.contains("perk") ->
                        benefits = sectionBody
                    lower.contains("how to apply") ->
                        howToApply = sectionBody
                }
            }

            return ParsedContentSections(
                aboutRole = aboutRole,
                responsibilities = responsibilities,
                whoCanApply = whoCanApply,
                skills = skills,
                otherRequirements = otherReq,
                benefits = benefits,
                howToApply = howToApply
            )
        }

        private fun htmlToReadableText(rawHtml: String?): String? {
            if (rawHtml.isNullOrBlank()) return null
            var text = rawHtml
                .replace(Regex("<li[^>]*>", RegexOption.IGNORE_CASE), "\n• ")
                .replace(Regex("</li>", RegexOption.IGNORE_CASE), "")
                .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("</p>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<[^>]+>"), " ")
            text = decodeHtmlEntities(text)
            val lines = text.lines()
                .map { it.replace(Regex("\\s+"), " ").trim() }
                .filter { it.isNotEmpty() }
            return lines.joinToString("\n").ifBlank { null }
        }

        internal fun decodeHtmlEntities(input: String): String {
            return input
                .replace("&amp;", "&")
                .replace("&#038;", "&")
                .replace("&#38;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#039;", "'")
                .replace("&#8217;", "’")
                .replace("&#8216;", "‘")
                .replace("&#8211;", "–")
                .replace("&#8212;", "—")
                .replace("&nbsp;", " ")
        }
    }
}
