package com.example.jobwidget.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class BpscApiClient(
    private val client: OkHttpClient = defaultHttpClient()
) {
    companion object {
        private const val BASE_URL = "https://bpsc.gov.bd"
        private val FEED_URLS = listOf(
            "$BASE_URL/pages/psc-exams?page=1",
            "$BASE_URL/pages/psc-exams?page=2",
            "$BASE_URL/pages/psc-exams?page=3",
            "$BASE_URL/pages/notices?page=1"
        )

        private val ROW_REGEX = Regex("""<tr\s+class="table-tr"[^>]*>([\s\S]*?)</tr>""", RegexOption.IGNORE_CASE)
        private val TITLE_COL_REGEX = Regex(
            """<td[^>]*data-column="title"[^>]*>([\s\S]*?)</td>""",
            RegexOption.IGNORE_CASE
        )
        private val EXAM_TYPE_COL_REGEX = Regex(
            """<td[^>]*data-column="exam_type"[^>]*>([\s\S]*?)</td>""",
            RegexOption.IGNORE_CASE
        )
        private val FILE_COL_HREF_REGEX = Regex(
            """<td[^>]*data-column="(?:pdf|files)"[^>]*>[\s\S]*?href="([^"]+)"[\s\S]*?</td>""",
            RegexOption.IGNORE_CASE
        )
        private val ANY_PDF_HREF_REGEX = Regex(
            """href="([^"]+\.pdf(?:\?[^"]*)?)"""",
            RegexOption.IGNORE_CASE
        )
        private val ENGLISH_COMMENT_DATE_REGEX = Regex(
            """<!--\s*<td[^>]*>\s*(\d{1,2}/\d{1,2}/\d{4})\s*</td>\s*-->"""
        )
        private val DETAIL_HREF_REGEX = Regex(
            """<td[^>]*class="[^"]*centered[^"]*"[^>]*>[\s\S]*?href="([^"]+)"[\s\S]*?</td>""",
            RegexOption.IGNORE_CASE
        )
        private val TAG_REGEX = Regex("""<[^>]+>""")
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val SLASH_DATE_FORMAT = DateTimeFormatter.ofPattern("M/d/yyyy", Locale.ENGLISH)

        fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        internal fun parseBpscHtml(html: String): List<GovtOrg> {
            val result = ArrayList<GovtOrg>()
            for (rowMatch in ROW_REGEX.findAll(html)) {
                val rowHtml = rowMatch.groupValues[1]
                if (!rowHtml.contains("<td", ignoreCase = true)) continue

                val rawTitle = TITLE_COL_REGEX.find(rowHtml)?.groupValues?.get(1) ?: continue
                val title = cleanText(rawTitle)
                if (title.isBlank()) continue

                val examTypeRaw = EXAM_TYPE_COL_REGEX.find(rowHtml)?.groupValues?.get(1)
                val examType = examTypeRaw?.let { cleanText(it) }?.takeIf { it.isNotBlank() }

                val pdfRaw = FILE_COL_HREF_REGEX.find(rowHtml)?.groupValues?.get(1)
                    ?: ANY_PDF_HREF_REGEX.find(rowHtml)?.groupValues?.get(1)
                val pdfUrl = resolveUrl(pdfRaw)

                val detailRaw = DETAIL_HREF_REGEX.find(rowHtml)?.groupValues?.get(1)
                val detailUrl = resolveUrl(detailRaw) ?: "$BASE_URL/pages/psc-exams"

                val commentDateRaw = ENGLISH_COMMENT_DATE_REGEX.find(rowHtml)?.groupValues?.get(1)
                val publishDateIso = parseSlashDateToIso(commentDateRaw)

                val key = pdfUrl ?: detailUrl.takeIf { it != "$BASE_URL/pages/psc-exams" } ?: title
                val stableId = 10_000_000 + abs(key.hashCode() % 89_000_000)

                val shortLabel = when {
                    examType?.contains("বিসিএস") == true -> "BPSC • BCS"
                    examType?.contains("নন-ক্যাডার") == true -> "BPSC • NC"
                    title.contains("বিসিএস") || title.contains("বি.সি.এস") || title.contains("BCS", true) -> "BPSC • BCS"
                    else -> "BPSC"
                }

                val post = JobPost(
                    id = abs(key.hashCode()).coerceAtLeast(1),
                    jobTitle = title,
                    jobTitleBn = null,
                    organizationId = stableId,
                    vacancy = null,
                    vacancyNotSpecific = true,
                    deadlineDateIso = null,
                    advertisementFile = pdfUrl,
                    applicationSite = detailUrl,
                    detailsLoaded = true,
                    metaSubtitle = listOfNotNull(
                        examType ?: "Bangladesh Public Service Commission",
                        publishDateIso?.let { "Published ${DeadlineUtils.formatShortDate(it)}" }
                    ).joinToString(" • ")
                )

                result.add(
                    GovtOrg(
                        id = stableId,
                        name = title,
                        nameBn = examType,
                        shortName = shortLabel,
                        website = BASE_URL,
                        jobCreatedAt = publishDateIso,
                        posts = listOf(post),
                        deadlineDateIso = null,
                        advertisementFile = pdfUrl,
                        applicationSite = detailUrl,
                        sector = JobSector.GOVT,
                        govtSource = GovtSource.BPSC
                    )
                )
            }
            return result
        }

        internal fun parseSlashDateToIso(raw: String?): String? {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return null
            return try {
                LocalDate.parse(clean, SLASH_DATE_FORMAT).toString()
            } catch (_: Exception) {
                null
            }
        }

        private fun resolveUrl(href: String?): String? {
            val clean = href?.trim().orEmpty()
            if (clean.isEmpty() || clean == "#" || clean.equals("null", ignoreCase = true)) return null
            if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
                return clean
            }
            return if (clean.startsWith("/")) "$BASE_URL$clean" else "$BASE_URL/$clean"
        }

        private fun cleanText(htmlFragment: String): String {
            return htmlFragment
                .replace(TAG_REGEX, " ")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
        }
    }

    suspend fun fetchBpscCirculars(): List<GovtOrg> = withContext(Dispatchers.IO) {
        val seenKeys = LinkedHashSet<String>()
        val combined = ArrayList<GovtOrg>()
        var anySuccess = false

        for (url in FEED_URLS) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", "Mozilla/5.0")
                    .build()
                val html = client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("HTTP ${resp.code} from BPSC")
                    }
                    resp.body?.string().orEmpty()
                }
                anySuccess = true
                for (org in parseBpscHtml(html)) {
                    val key = org.advertisementFile ?: org.applicationSite ?: org.name
                    if (seenKeys.add(key)) {
                        combined.add(org)
                    }
                }
            } catch (e: Exception) {
                if (!anySuccess && url == FEED_URLS.last()) throw e
            }
        }

        if (!anySuccess) {
            throw IOException("Could not load notices from bpsc.gov.bd")
        }

        combined.sortedByDescending { it.jobCreatedAt ?: "" }
    }
}
