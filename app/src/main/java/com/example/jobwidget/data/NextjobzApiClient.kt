package com.example.jobwidget.data

import android.text.Html
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

class NextjobzApiClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    fun fetchJobs(category: NextjobzCategory): List<GovtOrg> {
        return when (category) {
            NextjobzCategory.PRIVATE -> fetchPrivateOrAkij(isAkijFamily = false)
            NextjobzCategory.AKIJ_FAMILY -> fetchPrivateOrAkij(isAkijFamily = true)
            NextjobzCategory.GOVT -> fetchGovtJobs()
            NextjobzCategory.SPOTTED -> fetchSpottedJobs()
        }
    }

    private fun fetchPrivateOrAkij(isAkijFamily: Boolean): List<GovtOrg> {
        val allItems = JSONArray()
        for (page in 1..MAX_PRIVATE_PAGES) {
            val payload = JSONObject().apply {
                put("pageNo", page)
                put("pageSize", PRIVATE_PAGE_SIZE)
                put("intUserId", 0)
                if (isAkijFamily) {
                    put("isAkijFamily", true)
                }
            }
            val encryptedBody = encrypt(payload.toString())
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder()
                .url("$API_BASE/HireLanding/CandidateJobLandingPagination")
                .post(encryptedBody)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()

            val decrypted = executeAndDecrypt(request)
            val root = JSONObject(decrypted)
            val data = root.optJSONArray("data") ?: break
            for (i in 0 until data.length()) {
                allItems.put(data.get(i))
            }
            val totalCount = root.optInt("totalCount", 0)
            if (data.length() < PRIVATE_PAGE_SIZE || (totalCount > 0 && page * PRIVATE_PAGE_SIZE >= totalCount)) {
                break
            }
        }
        return parsePrivateJobsArray(allItems, isAkijFamily)
    }

    private fun fetchGovtJobs(): List<GovtOrg> {
        val allItems = JSONArray()
        for (page in 1..MAX_GOVT_PAGES) {
            val encQuery = encrypt("pageNo=$page&pageSize=$GOVT_PAGE_SIZE")
            val request = Request.Builder()
                .url("$API_BASE/Job/Govt/Search?$encQuery")
                .get()
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()

            val decrypted = executeAndDecrypt(request)
            val root = JSONObject(decrypted)
            val items = root.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                allItems.put(items.get(i))
            }
            val totalCount = root.optInt("totalGovtCount", 0)
            if (items.length() < GOVT_PAGE_SIZE || (totalCount > 0 && page * GOVT_PAGE_SIZE >= totalCount)) {
                break
            }
        }
        return parseGovtJobsArray(allItems)
    }

    private fun fetchSpottedJobs(): List<GovtOrg> {
        val allItems = JSONArray()
        for (page in 1..MAX_SPOTTED_PAGES) {
            val encQuery = encrypt("page=$page&pageSize=$SPOTTED_PAGE_SIZE")
            val request = Request.Builder()
                .url("$API_BASE/SpottedJob?$encQuery")
                .get()
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()

            val decrypted = executeAndDecrypt(request)
            val root = JSONObject(decrypted)
            val result = root.optJSONObject("result") ?: break
            val items = result.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                allItems.put(items.get(i))
            }
            val totalPages = result.optInt("totalPages", 1).coerceAtLeast(1)
            if (page >= totalPages || items.length() == 0) {
                break
            }
        }
        return parseSpottedJobsArray(allItems)
    }

    private fun executeAndDecrypt(request: Request): String {
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Nextjobz HTTP ${response.code}")
            }
            val trimmed = raw.trim()
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                return trimmed
            }
            return decrypt(trimmed)
        }
    }

    companion object {
        private const val BASE_URL = "https://nextjobz.com.bd"
        private const val API_BASE = "$BASE_URL/api"
        private const val ENCRYPTION_KEY = "@#%FWFJW#R(%adfs"
        private const val USER_AGENT = "Mozilla/5.0 (Android 14; Mobile) JobWidget/1.0"
        private const val DEFAULT_SITE_LOGO = "$BASE_URL/nextjobzLogo.png"

        private const val PRIVATE_PAGE_SIZE = 100
        private const val MAX_PRIVATE_PAGES = 5
        private const val GOVT_PAGE_SIZE = 100
        private const val MAX_GOVT_PAGES = 5
        private const val SPOTTED_PAGE_SIZE = 36
        private const val MAX_SPOTTED_PAGES = 5

        internal fun encrypt(plainText: String): String {
            val keyBytes = ENCRYPTION_KEY.toByteArray(StandardCharsets.UTF_8)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                IvParameterSpec(keyBytes)
            )
            val encrypted = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
            return Base64.getEncoder().encodeToString(encrypted)
        }

        internal fun decrypt(cipherBase64: String): String {
            val cleaned = cipherBase64.trim().trim('"')
            val keyBytes = ENCRYPTION_KEY.toByteArray(StandardCharsets.UTF_8)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                IvParameterSpec(keyBytes)
            )
            val decoded = Base64.getDecoder().decode(cleaned)
            return String(cipher.doFinal(decoded), StandardCharsets.UTF_8)
        }

        internal fun parsePrivateJobsJson(jsonString: String, isAkijFamily: Boolean = false): List<GovtOrg> {
            if (jsonString.isBlank()) return emptyList()
            val arr = JSONObject(jsonString).optJSONArray("data") ?: return emptyList()
            return parsePrivateJobsArray(arr, isAkijFamily)
        }

        internal fun parsePrivateJobsArray(arr: JSONArray, isAkijFamily: Boolean = false): List<GovtOrg> {
            val grouped = LinkedHashMap<String, MutableList<JobPost>>()
            val companyLogos = HashMap<String, String>()
            val companyLocations = HashMap<String, String>()
            val companyExperiences = HashMap<String, String>()

            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val postId = obj.optInt("jobMasterId", 0)
                val title = obj.optStringOrNull("jobTitle") ?: continue
                val companyName = obj.optStringOrNull("companyName")
                    ?: obj.optStringOrNull("anonymousDisplayName")
                    ?: if (isAkijFamily) "Akij Family" else "Nextjobz"

                val photoId = obj.optStringOrNull("intCompanyPhotoId")
                    ?: obj.optStringOrNull("companyPhotoId")
                val logoUrl = if (!photoId.isNullOrBlank()) {
                    "$API_BASE/Document/DownloadFile?id=$photoId"
                } else {
                    DEFAULT_SITE_LOGO
                }

                val deadlineIso = obj.optStringOrNull("toDate")
                    ?.take(10)
                    ?.takeIf { it.length == 10 && it[4] == '-' && it[7] == '-' }

                val slugOrCode = obj.optStringOrNull("url") ?: obj.optStringOrNull("jobCode")
                val applyUrl = if (!slugOrCode.isNullOrBlank()) {
                    "$BASE_URL/jobs/$slugOrCode"
                } else {
                    "$BASE_URL/jobs"
                }

                val location = obj.optStringOrNull("jobLocation") ?: obj.optStringOrNull("location")
                val workType = obj.optStringOrNull("workType")
                val employmentType = obj.optStringOrNull("employmentType")
                val salary = obj.optStringOrNull("salaryRange")?.takeUnless {
                    obj.optBoolean("isSalaryHidden", false)
                }
                val experience = obj.optStringOrNull("yearsOfExperience")
                    ?.takeUnless { it.equals("N/A", ignoreCase = true) }
                val skills = obj.optStringOrNull("jobSkills")
                val degrees = parseJsonStringArray(obj.optStringOrNull("educationalDegreeName"))
                val description = htmlToPlainText(obj.optStringOrNull("jobDescription"))

                val subtitleParts = buildList {
                    if (!employmentType.isNullOrBlank()) add(employmentType)
                    if (!workType.isNullOrBlank()) add(workType)
                    if (!salary.isNullOrBlank()) add(salary)
                    if (!location.isNullOrBlank()) add(location)
                    if (!experience.isNullOrBlank()) add("Exp: $experience")
                }

                val reqSections = buildList {
                    if (degrees.isNotEmpty()) add("Education\n• ${degrees.joinToString("\n• ")}")
                    if (!experience.isNullOrBlank()) add("Experience\n• $experience")
                    if (!skills.isNullOrBlank()) add("Skills Needed\n$skills")
                    val details = buildList {
                        if (!employmentType.isNullOrBlank()) add("Employment Type: $employmentType")
                        if (!workType.isNullOrBlank()) add("Workplace: $workType")
                        if (!salary.isNullOrBlank()) add("Salary: $salary")
                        if (!location.isNullOrBlank()) add("Location: $location")
                    }
                    if (details.isNotEmpty()) add("Job Details\n• ${details.joinToString("\n• ")}")
                }

                if (!companyLogos.containsKey(companyName)) companyLogos[companyName] = logoUrl
                if (!location.isNullOrBlank() && !companyLocations.containsKey(companyName)) {
                    companyLocations[companyName] = location
                }
                if (!experience.isNullOrBlank() && !companyExperiences.containsKey(companyName)) {
                    companyExperiences[companyName] = experience
                }

                val prefix = if (isAkijFamily) "nextjobz_akij" else "nextjobz_private"
                val orgId = -abs("${prefix}_${companyName.lowercase()}".hashCode()).let {
                    if (it == 0) -1 else it
                }

                val post = JobPost(
                    id = if (postId != 0) postId else abs("$prefix-$i-$title".hashCode()),
                    jobTitle = title,
                    jobTitleBn = null,
                    organizationId = orgId,
                    vacancy = null,
                    vacancyNotSpecific = true,
                    deadlineDateIso = deadlineIso,
                    advertisementFile = null,
                    applicationSite = applyUrl,
                    detailsLoaded = true,
                    metaSubtitle = subtitleParts.joinToString(" • ").ifBlank {
                        if (isAkijFamily) "Nextjobz • Akij Family" else "Nextjobz"
                    },
                    ageText = null,
                    locationText = location,
                    experienceText = experience,
                    responsibilitiesText = description,
                    requirementsText = reqSections.joinToString("\n\n").ifBlank { null }
                )
                grouped.getOrPut(companyName) { mutableListOf() }.add(post)
            }

            return buildOrgsFromGroups(
                grouped = grouped,
                shortName = if (isAkijFamily) "AKIJ" else "NXTJ",
                companyLogos = companyLogos,
                companyLocations = companyLocations,
                companyExperiences = companyExperiences
            )
        }

        internal fun parseGovtJobsJson(jsonString: String): List<GovtOrg> {
            if (jsonString.isBlank()) return emptyList()
            val arr = JSONObject(jsonString).optJSONArray("items") ?: return emptyList()
            return parseGovtJobsArray(arr)
        }

        internal fun parseGovtJobsArray(arr: JSONArray): List<GovtOrg> {
            val grouped = LinkedHashMap<String, MutableList<JobPost>>()
            val companyLogos = HashMap<String, String>()
            val companyWebsites = HashMap<String, String>()

            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val postId = obj.optInt("id", 0)
                val title = obj.optStringOrNull("jobTitle") ?: continue
                val orgName = obj.optStringOrNull("organizationName")
                    ?: obj.optStringOrNull("organizationNameBn")
                    ?: "Nextjobz Govt"
                val orgNameBn = obj.optStringOrNull("organizationNameBn")

                val deadlineEpoch = obj.optLong("deadline", 0L)
                val deadlineIso = if (deadlineEpoch > 0L) {
                    Instant.ofEpochSecond(deadlineEpoch)
                        .atZone(DeadlineUtils.DHAKA_ZONE)
                        .toLocalDate()
                        .toString()
                } else {
                    null
                }

                val vacancyCount = obj.optInt("vacancyCount", 0)
                val grade = obj.optStringOrNull("grade")
                val salLow = obj.optInt("salaryLowest", 0)
                val salHigh = obj.optInt("salaryHighest", 0)
                val salaryText = when {
                    salLow > 0 && salHigh > 0 -> "BDT $salLow - $salHigh"
                    salLow > 0 -> "BDT $salLow"
                    else -> null
                }
                val ageLow = obj.optInt("ageLowest", 0)
                val ageHigh = obj.optInt("ageHighest", 0)
                val ageText = when {
                    ageLow > 0 && ageHigh > 0 -> "$ageLow - $ageHigh yrs"
                    ageHigh > 0 -> "Max $ageHigh yrs"
                    else -> null
                }

                val applyUrl = obj.optStringOrNull("applicationPortal")
                    ?: obj.optStringOrNull("website")
                    ?: "$BASE_URL/gov-jobs"
                val website = obj.optStringOrNull("website") ?: applyUrl

                val eduReqs = parseJsonStringArray(obj.optStringOrNull("educationalRequirements"))
                val conditions = parseJsonStringArray(obj.optStringOrNull("conditions"))
                val procedure = parseJsonStringArray(obj.optStringOrNull("applicationProcedure"))
                val docs = parseJsonStringArray(obj.optStringOrNull("necessaryDocuments"))
                val memoNumber = obj.optStringOrNull("memoNumber")

                val subtitleParts = buildList {
                    if (!grade.isNullOrBlank()) add("Grade: $grade")
                    if (!salaryText.isNullOrBlank()) add(salaryText)
                    if (vacancyCount > 0) add("Vacancy: $vacancyCount")
                }

                val reqSections = buildList {
                    if (eduReqs.isNotEmpty()) add("Educational Requirements\n• ${eduReqs.joinToString("\n• ")}")
                    if (conditions.isNotEmpty()) add("Conditions\n• ${conditions.joinToString("\n• ")}")
                    if (docs.isNotEmpty()) add("Necessary Documents\n• ${docs.joinToString("\n• ")}")
                }

                val respSections = buildList {
                    if (!memoNumber.isNullOrBlank()) add("Memo No: $memoNumber")
                    if (!orgNameBn.isNullOrBlank()) add("Organization: $orgNameBn")
                    if (procedure.isNotEmpty()) add("Application Procedure\n• ${procedure.joinToString("\n• ")}")
                }

                if (!companyLogos.containsKey(orgName)) companyLogos[orgName] = DEFAULT_SITE_LOGO
                if (!companyWebsites.containsKey(orgName)) companyWebsites[orgName] = website

                val orgId = -abs("nextjobz_govt_${orgName.lowercase()}".hashCode()).let {
                    if (it == 0) -1 else it
                }

                val post = JobPost(
                    id = if (postId != 0) postId else abs("nextjobz_govt-$i-$title".hashCode()),
                    jobTitle = title,
                    jobTitleBn = orgNameBn,
                    organizationId = orgId,
                    vacancy = if (vacancyCount > 0) vacancyCount.toString() else null,
                    vacancyNotSpecific = vacancyCount <= 0,
                    deadlineDateIso = deadlineIso,
                    advertisementFile = null,
                    applicationSite = applyUrl,
                    minAge = if (ageLow > 0) ageLow else null,
                    maxAge = if (ageHigh > 0) ageHigh else null,
                    detailsLoaded = true,
                    metaSubtitle = subtitleParts.joinToString(" • ").ifBlank { "Nextjobz • Govt." },
                    ageText = ageText,
                    locationText = null,
                    experienceText = null,
                    responsibilitiesText = respSections.joinToString("\n\n").ifBlank { null },
                    requirementsText = reqSections.joinToString("\n\n").ifBlank { null }
                )
                grouped.getOrPut(orgName) { mutableListOf() }.add(post)
            }

            return buildOrgsFromGroups(
                grouped = grouped,
                shortName = "GOVT",
                companyLogos = companyLogos,
                companyLocations = emptyMap(),
                companyExperiences = emptyMap(),
                companyWebsites = companyWebsites
            )
        }

        internal fun parseSpottedJobsJson(jsonString: String): List<GovtOrg> {
            if (jsonString.isBlank()) return emptyList()
            val arr = JSONObject(jsonString).optJSONObject("result")?.optJSONArray("items")
                ?: return emptyList()
            return parseSpottedJobsArray(arr)
        }

        internal fun parseSpottedJobsArray(arr: JSONArray): List<GovtOrg> {
            val grouped = LinkedHashMap<String, MutableList<JobPost>>()
            val companyLogos = HashMap<String, String>()

            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val postId = obj.optInt("id", 0)
                val title = obj.optStringOrNull("title") ?: continue
                val companyName = obj.optStringOrNull("companyName") ?: "Nextjobz Spotted"
                val logoUrl = obj.optStringOrNull("logoUrl") ?: DEFAULT_SITE_LOGO
                val deadlineIso = obj.optStringOrNull("deadline")
                    ?.take(10)
                    ?.takeIf { it.length == 10 && it[4] == '-' && it[7] == '-' }
                val applyUrl = obj.optStringOrNull("url") ?: "$BASE_URL/spotted-jobs"

                if (!companyLogos.containsKey(companyName)) companyLogos[companyName] = logoUrl

                val orgId = -abs("nextjobz_spotted_${companyName.lowercase()}".hashCode()).let {
                    if (it == 0) -1 else it
                }

                val post = JobPost(
                    id = if (postId != 0) postId else abs("nextjobz_spotted-$i-$title".hashCode()),
                    jobTitle = title,
                    jobTitleBn = null,
                    organizationId = orgId,
                    vacancy = null,
                    vacancyNotSpecific = true,
                    deadlineDateIso = deadlineIso,
                    advertisementFile = null,
                    applicationSite = applyUrl,
                    detailsLoaded = true,
                    metaSubtitle = "Spotted Job • Nextjobz",
                    ageText = null,
                    locationText = null,
                    experienceText = null,
                    responsibilitiesText = "Spotted job listing sourced by Nextjobz. Open the application link for full details.",
                    requirementsText = null
                )
                grouped.getOrPut(companyName) { mutableListOf() }.add(post)
            }

            return buildOrgsFromGroups(
                grouped = grouped,
                shortName = "SPOT",
                companyLogos = companyLogos,
                companyLocations = emptyMap(),
                companyExperiences = emptyMap()
            )
        }

        private fun buildOrgsFromGroups(
            grouped: Map<String, List<JobPost>>,
            shortName: String,
            companyLogos: Map<String, String>,
            companyLocations: Map<String, String>,
            companyExperiences: Map<String, String>,
            companyWebsites: Map<String, String> = emptyMap()
        ): List<GovtOrg> {
            return grouped.entries.map { (companyName, posts) ->
                val orgId = posts.first().organizationId
                val earliestDeadline = posts
                    .mapNotNull { it.deadlineDateIso }
                    .minByOrNull { DeadlineUtils.parseDeadlineLocalDate(it)?.toEpochDay() ?: Long.MAX_VALUE }
                val first = posts.firstOrNull()

                GovtOrg(
                    id = orgId,
                    name = companyName,
                    nameBn = first?.jobTitleBn,
                    shortName = shortName,
                    logoPath = companyLogos[companyName],
                    website = companyWebsites[companyName] ?: first?.applicationSite,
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

        private fun parseJsonStringArray(raw: String?): List<String> {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return emptyList()
            if (clean.startsWith("[")) {
                return try {
                    val arr = JSONArray(clean)
                    val out = ArrayList<String>(arr.length())
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i, "").trim()
                        if (item.isNotEmpty() && !item.equals("null", ignoreCase = true)) {
                            out.add(item)
                        }
                    }
                    out
                } catch (_: Exception) {
                    listOf(clean)
                }
            }
            return listOf(clean)
        }

        private fun htmlToPlainText(html: String?): String? {
            val clean = html?.trim().orEmpty()
            if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return null
            val text = try {
                Html.fromHtml(clean, Html.FROM_HTML_MODE_COMPACT).toString()
            } catch (_: Throwable) {
                clean.replace(Regex("<[^>]+>"), " ")
            }
            return text
                .replace('\u00A0', ' ')
                .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()
                .ifBlank { null }
        }

        private fun JSONObject.optStringOrNull(key: String): String? {
            if (isNull(key)) return null
            val value = optString(key, "").trim()
            return if (value.isEmpty() || value.equals("null", ignoreCase = true)) null else value
        }
    }
}
