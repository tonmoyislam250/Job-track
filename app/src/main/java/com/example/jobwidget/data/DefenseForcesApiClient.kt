package com.example.jobwidget.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class DefenseForcesApiClient(
    private val client: OkHttpClient = defaultHttpClient()
) {
    companion object {
        private const val ARMY_BASE_URL = "https://join.army.mil.bd"
        private const val ARMY_NEWS_URL = "$ARMY_BASE_URL/home/page/news-list"
        private const val ARMY_HOME_URL = "$ARMY_BASE_URL/home"

        private const val NAVY_API_BASE = "https://joinnavyofficer.org"
        private const val NAVY_RUNNING_BATCH_URL = "$NAVY_API_BASE/api/content/running-batch2"
        private const val NAVY_CONTENT_URL = "$NAVY_API_BASE/api/content?type=7"
        private const val NAVY_SITE_URL = "https://joinnavy.navy.mil.bd/"

        private val BAF_CIRCULAR_PAGES = listOf(
            "Officer" to "https://joinairforce.baf.mil.bd/job-circular/officer",
            "Airmen" to "https://joinairforce.baf.mil.bd/job-circular/airmen",
            "MODC" to "https://joinairforce.baf.mil.bd/job-circular/modc",
            "Civilian" to "https://joinairforce-civ.baf.mil.bd/job-circular"
        )

        private val TR_REGEX = Regex("""<tr[^>]*>([\s\S]*?)</tr>""", RegexOption.IGNORE_CASE)
        private val TD_REGEX = Regex("""<td[^>]*>([\s\S]*?)</td>""", RegexOption.IGNORE_CASE)
        private val HREF_REGEX = Regex("""href="([^"]+)"""", RegexOption.IGNORE_CASE)
        private val ARMY_HOME_CIRCULAR_REGEX = Regex(
            """href="([^"]+/upl/(?:img|doc)/[^"]+\.(?:pdf|jpg|jpeg|png))"\s+[^>]*download[^>]*>""",
            RegexOption.IGNORE_CASE
        )

        private val NAVY_HOME_CIRCULAR_REGEX = Regex(
            """<h3[^>]*>([\s\S]*?)</h3>[\s\S]{0,400}<iframe[^>]+src="([^"]+\.pdf)[^"]*"""",
            RegexOption.IGNORE_CASE
        )

        private val BAF_TITLE_REGEX = Regex(
            """<h2[^>]*class="[^"]*apply-title[^"]*"[^>]*>([\s\S]*?)</h2>([\s\S]{0,1800}?)(?=<h2[^>]*class="[^"]*apply-title|$)""",
            RegexOption.IGNORE_CASE
        )
        private val MEDIA_URL_REGEX = Regex(
            """(?:https?://[^"'\s<>]+|/[^"'\s<>]+)/job/[^"'\s<>]+\.(?:pdf|png|jpg|jpeg)""",
            RegexOption.IGNORE_CASE
        )

        private val TAG_REGEX = Regex("""<[^>]+>""")
        private val WS_REGEX = Regex("""\s+""")
        private val DMY_SLASH = DateTimeFormatter.ofPattern("d/M/yyyy", Locale.ENGLISH)

        fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        internal fun parseArmyHtml(newsListHtml: String, homeHtml: String = ""): List<GovtOrg> {
            val out = ArrayList<GovtOrg>()
            val seen = HashSet<String>()

            // Active circular poster/PDF from Army home if present
            ARMY_HOME_CIRCULAR_REGEX.findAll(homeHtml).forEachIndexed { idx, m ->
                val mediaUrl = resolveUrl(ARMY_BASE_URL, m.groupValues[1]) ?: return@forEachIndexed
                if (!seen.add(mediaUrl)) return@forEachIndexed
                val title = if (idx == 0) {
                    "Bangladesh Army Active Course Circular"
                } else {
                    "Bangladesh Army Circular #${idx + 1}"
                }
                out.add(
                    buildOrg(
                        key = mediaUrl,
                        idOffset = 300_000_000,
                        name = title,
                        shortName = "ARMY • LIVE",
                        website = ARMY_HOME_URL,
                        publishDateIso = null,
                        deadlineDateIso = null,
                        mediaUrl = mediaUrl,
                        detailUrl = ARMY_HOME_URL,
                        govtSource = GovtSource.ARMY,
                        subtitle = "Bangladesh Army Recruitment"
                    )
                )
            }

            // News & course circular table rows
            for (rowMatch in TR_REGEX.findAll(newsListHtml)) {
                val tds = TD_REGEX.findAll(rowMatch.groupValues[1]).map { it.groupValues[1] }.toList()
                if (tds.size < 3) continue
                val dateIso = parseDmyToIso(cleanText(tds[1]))
                val title = cleanText(tds[2])
                if (title.isBlank() || title.equals("Title", ignoreCase = true)) continue

                val detailHref = HREF_REGEX.find(tds[2])?.groupValues?.get(1)
                val detailUrl = resolveUrl(ARMY_BASE_URL, detailHref) ?: ARMY_NEWS_URL
                val pdfHref = if (tds.size >= 4) HREF_REGEX.find(tds[3])?.groupValues?.get(1) else null
                val pdfUrl = resolveUrl(ARMY_BASE_URL, pdfHref)

                val key = pdfUrl ?: detailUrl
                if (!seen.add(key)) continue
                out.add(
                    buildOrg(
                        key = key,
                        idOffset = 300_000_000,
                        name = title,
                        shortName = "ARMY",
                        website = ARMY_BASE_URL,
                        publishDateIso = dateIso,
                        deadlineDateIso = null,
                        mediaUrl = pdfUrl,
                        detailUrl = detailUrl,
                        govtSource = GovtSource.ARMY,
                        subtitle = listOfNotNull(
                            "Bangladesh Army",
                            dateIso?.let { DeadlineUtils.formatShortDate(it) }
                        ).joinToString(" • ")
                    )
                )
            }
            return out
        }

        internal fun parseNavyRunningBatchJson(json: String): List<GovtOrg> {
            val out = ArrayList<GovtOrg>()
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return out
            val dataObj = root.optJSONObject("data")?.optJSONObject("data") ?: return out

            val keys = dataObj.keys()
            while (keys.hasNext()) {
                val categoryKey = keys.next()
                val arr = dataObj.optJSONArray(categoryKey) ?: continue
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val batchName = item.optString("name", "").trim()
                    val candidateType = item.optString("candidate_type", "").trim()
                    val title = listOfNotNull(
                        candidateType.takeIf { it.isNotBlank() },
                        batchName.takeIf { it.isNotBlank() }
                    ).joinToString(" — ").ifBlank { continue }

                    val closeRaw = item.optStringOrNull("circular_close_date")
                    val deadlineIso = closeRaw?.take(10)?.takeIf { it.length == 10 }
                    val pdfUrl = item.optStringOrNull("circular_pdf")
                        ?: item.optStringOrNull("circular_image")
                    val key = pdfUrl ?: "navy_batch_${categoryKey}_$batchName"

                    out.add(
                        buildOrg(
                            key = key,
                            idOffset = 400_000_000,
                            name = title,
                            shortName = "NAVY • LIVE",
                            website = NAVY_SITE_URL,
                            publishDateIso = item.optStringOrNull("circular_start_date")?.take(10),
                            deadlineDateIso = deadlineIso,
                            mediaUrl = pdfUrl,
                            detailUrl = NAVY_API_BASE,
                            govtSource = GovtSource.NAVY,
                            subtitle = listOfNotNull(
                                "Bangladesh Navy",
                                deadlineIso?.let { "Closes ${DeadlineUtils.formatShortDate(it)}" }
                            ).joinToString(" • ")
                        )
                    )
                }
            }
            return out
        }

        internal fun parseNavyContentJson(json: String): List<GovtOrg> {
            val out = ArrayList<GovtOrg>()
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return out
            val wrapper = root.optJSONObject("data") ?: return out
            val fileBase = wrapper.optString("fileUrl", "").trim().trimEnd('/')
            val arr = wrapper.optJSONArray("data") ?: return out

            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val title = cleanText(item.optString("title", ""))
                val fileRel = item.optStringOrNull("file") ?: continue
                if (title.isBlank()) continue
                val pdfUrl = if (fileRel.startsWith("http", ignoreCase = true)) {
                    fileRel
                } else {
                    "$fileBase/${fileRel.trimStart('/')}"
                }
                val dateIso = item.optStringOrNull("updated_at")?.take(10)
                    ?: item.optStringOrNull("created_at")?.take(10)

                out.add(
                    buildOrg(
                        key = pdfUrl,
                        idOffset = 400_000_000,
                        name = title,
                        shortName = "NAVY",
                        website = NAVY_SITE_URL,
                        publishDateIso = dateIso,
                        deadlineDateIso = null,
                        mediaUrl = pdfUrl,
                        detailUrl = NAVY_SITE_URL,
                        govtSource = GovtSource.NAVY,
                        subtitle = listOfNotNull(
                            "Bangladesh Navy",
                            dateIso?.let { "Updated ${DeadlineUtils.formatShortDate(it)}" }
                        ).joinToString(" • ")
                    )
                )
            }
            return out.sortedByDescending { it.jobCreatedAt ?: "" }
        }

        internal fun parseNavyHomeHtml(html: String): List<GovtOrg> {
            val out = ArrayList<GovtOrg>()
            for (m in NAVY_HOME_CIRCULAR_REGEX.findAll(html)) {
                val title = cleanText(m.groupValues[1])
                val pdfUrl = resolveUrl(NAVY_SITE_URL, m.groupValues[2]) ?: continue
                if (title.isBlank()) continue
                out.add(
                    buildOrg(
                        key = pdfUrl,
                        idOffset = 400_000_000,
                        name = title,
                        shortName = "NAVY",
                        website = NAVY_SITE_URL,
                        publishDateIso = null,
                        deadlineDateIso = null,
                        mediaUrl = pdfUrl,
                        detailUrl = NAVY_SITE_URL,
                        govtSource = GovtSource.NAVY,
                        subtitle = "Bangladesh Navy Notice"
                    )
                )
            }
            return out
        }

        internal fun parseAirForcePageHtml(
            html: String,
            pageUrl: String,
            categoryTag: String
        ): List<GovtOrg> {
            val out = ArrayList<GovtOrg>()
            val baseOrigin = pageUrl.substringBefore("/job-circular")
            for (m in BAF_TITLE_REGEX.findAll(html)) {
                val rawTitle = cleanText(m.groupValues[1]).trim('*', ' ')
                if (rawTitle.isBlank()) continue
                val sectionBody = m.groupValues[2]
                val mediaRaw = MEDIA_URL_REGEX.find(sectionBody)?.value ?: continue
                val mediaUrl = resolveUrl(baseOrigin, mediaRaw) ?: continue

                out.add(
                    buildOrg(
                        key = mediaUrl,
                        idOffset = 500_000_000,
                        name = rawTitle,
                        shortName = "BAF • ${categoryTag.uppercase(Locale.ENGLISH)}",
                        website = baseOrigin,
                        publishDateIso = null,
                        deadlineDateIso = null,
                        mediaUrl = mediaUrl,
                        detailUrl = pageUrl,
                        govtSource = GovtSource.AIRFORCE,
                        subtitle = "Bangladesh Air Force ($categoryTag)"
                    )
                )
            }
            return out
        }

        private fun buildOrg(
            key: String,
            idOffset: Int,
            name: String,
            shortName: String,
            website: String,
            publishDateIso: String?,
            deadlineDateIso: String?,
            mediaUrl: String?,
            detailUrl: String,
            govtSource: GovtSource,
            subtitle: String
        ): GovtOrg {
            val stableId = idOffset + abs(key.hashCode() % 89_000_000)
            val post = JobPost(
                id = abs(key.hashCode()).coerceAtLeast(1),
                jobTitle = name,
                organizationId = stableId,
                vacancyNotSpecific = true,
                deadlineDateIso = deadlineDateIso,
                advertisementFile = mediaUrl,
                applicationSite = detailUrl,
                detailsLoaded = true,
                metaSubtitle = subtitle
            )
            return GovtOrg(
                id = stableId,
                name = name,
                shortName = shortName,
                website = website,
                jobCreatedAt = publishDateIso,
                posts = listOf(post),
                deadlineDateIso = deadlineDateIso,
                advertisementFile = mediaUrl,
                applicationSite = detailUrl,
                sector = JobSector.GOVT,
                govtSource = govtSource
            )
        }

        private fun parseDmyToIso(raw: String): String? {
            if (raw.isBlank()) return null
            return try {
                LocalDate.parse(raw.trim(), DMY_SLASH).toString()
            } catch (_: Exception) {
                null
            }
        }

        private fun resolveUrl(baseUrl: String, href: String?): String? {
            val clean = href?.trim().orEmpty()
            if (clean.isEmpty() || clean == "#" || clean.equals("null", ignoreCase = true)) return null
            if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
                return clean
            }
            val base = baseUrl.trimEnd('/')
            return if (clean.startsWith("/")) "$base$clean" else "$base/$clean"
        }

        private fun cleanText(html: String): String {
            return html
                .replace(TAG_REGEX, " ")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ")
                .replace(WS_REGEX, " ")
                .trim()
        }
    }

    private fun getBodyOrNull(url: String): String? {
        return try {
            val request = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "Mozilla/5.0")
                .build()
            client.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchArmyCirculars(): List<GovtOrg> = withContext(Dispatchers.IO) {
        val newsHtml = getBodyOrNull(ARMY_NEWS_URL)
        val homeHtml = getBodyOrNull(ARMY_HOME_URL)
        if (newsHtml == null && homeHtml == null) {
            throw IOException("Could not load circulars from join.army.mil.bd")
        }
        parseArmyHtml(newsHtml.orEmpty(), homeHtml.orEmpty())
    }

    suspend fun fetchNavyCirculars(): List<GovtOrg> = withContext(Dispatchers.IO) {
        val batchJson = getBodyOrNull(NAVY_RUNNING_BATCH_URL)
        val contentJson = getBodyOrNull(NAVY_CONTENT_URL)
        val homeHtml = getBodyOrNull(NAVY_SITE_URL)
        if (batchJson == null && contentJson == null && homeHtml == null) {
            throw IOException("Could not load circulars from Bangladesh Navy portals")
        }

        val combined = ArrayList<GovtOrg>()
        val seen = HashSet<String>()
        fun appendUnique(list: List<GovtOrg>) {
            for (org in list) {
                val key = org.advertisementFile ?: org.name
                if (seen.add(key)) combined.add(org)
            }
        }

        batchJson?.let { appendUnique(parseNavyRunningBatchJson(it)) }
        homeHtml?.let { appendUnique(parseNavyHomeHtml(it)) }
        contentJson?.let { appendUnique(parseNavyContentJson(it)) }
        combined
    }

    suspend fun fetchAirForceCirculars(): List<GovtOrg> = withContext(Dispatchers.IO) {
        val combined = ArrayList<GovtOrg>()
        val seen = HashSet<String>()
        var anySuccess = false

        for ((categoryTag, url) in BAF_CIRCULAR_PAGES) {
            val html = getBodyOrNull(url) ?: continue
            anySuccess = true
            for (org in parseAirForcePageHtml(html, url, categoryTag)) {
                val key = org.advertisementFile ?: org.name
                if (seen.add(key)) combined.add(org)
            }
        }

        if (!anySuccess) {
            throw IOException("Could not load circulars from joinairforce.baf.mil.bd")
        }
        combined
    }
}
