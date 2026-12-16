package com.example.jobwidget.data

import okhttp3.OkHttpClient

class BpscApiClient(
    private val client: OkHttpClient = NationalPortalParser.defaultHttpClient()
) {
    companion object {
        private const val BASE_URL = "https://bpsc.gov.bd"
        private const val FALLBACK_DETAIL_URL = "$BASE_URL/pages/psc-exams"
        private val FEED_URLS = listOf(
            "$BASE_URL/pages/psc-exams?page=1",
            "$BASE_URL/pages/psc-exams?page=2",
            "$BASE_URL/pages/psc-exams?page=3",
            "$BASE_URL/pages/notices?page=1"
        )

        internal fun parseBpscHtml(html: String): List<GovtOrg> {
            return NationalPortalParser.parseHtml(
                html = html,
                baseUrl = BASE_URL,
                fallbackDetailUrl = FALLBACK_DETAIL_URL,
                govtSource = GovtSource.BPSC,
                idOffset = 10_000_000,
                defaultSubtitle = "Bangladesh Public Service Commission",
                shortLabelProvider = { title, examType ->
                    when {
                        examType?.contains("বিসিএস") == true -> "BPSC • BCS"
                        examType?.contains("নন-ক্যাডার") == true -> "BPSC • NC"
                        title.contains("বিসিএস") || title.contains("বি.সি.এস") || title.contains("BCS", true) -> "BPSC • BCS"
                        else -> "BPSC"
                    }
                }
            )
        }
    }

    suspend fun fetchBpscCirculars(): List<GovtOrg> {
        return NationalPortalParser.fetchFeeds(
            client = client,
            feedUrls = FEED_URLS,
            errorMessage = "Could not load notices from bpsc.gov.bd",
            parser = ::parseBpscHtml
        )
    }
}
