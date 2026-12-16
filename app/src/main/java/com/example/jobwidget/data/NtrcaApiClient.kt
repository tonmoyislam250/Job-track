package com.example.jobwidget.data

import okhttp3.OkHttpClient

class NtrcaApiClient(
    private val client: OkHttpClient = NationalPortalParser.defaultHttpClient()
) {
    companion object {
        private const val BASE_URL = "https://ntrca.gov.bd"
        private const val FALLBACK_DETAIL_URL = "$BASE_URL/pages/notices"
        private val FEED_URLS = listOf(
            "$BASE_URL/pages/notices?page=1",
            "$BASE_URL/pages/notices?page=2",
            "$BASE_URL/pages/news?page=1"
        )

        internal fun parseNtrcaHtml(html: String): List<GovtOrg> {
            return NationalPortalParser.parseHtml(
                html = html,
                baseUrl = BASE_URL,
                fallbackDetailUrl = FALLBACK_DETAIL_URL,
                govtSource = GovtSource.NTRCA,
                idOffset = 200_000_000,
                defaultSubtitle = "NTRCA Circular / Notice",
                shortLabelProvider = { title, _ ->
                    when {
                        title.contains("গণবিজ্ঞপ্তি") || title.contains("সুপারিশ") -> "NTRCA • রেকমেন্ডেশন"
                        title.contains("বিজ্ঞপ্তি") || title.contains("নিয়োগ") -> "NTRCA • বিজ্ঞপ্তি"
                        else -> "NTRCA"
                    }
                }
            )
        }
    }

    suspend fun fetchNtrcaCirculars(): List<GovtOrg> {
        return NationalPortalParser.fetchFeeds(
            client = client,
            feedUrls = FEED_URLS,
            errorMessage = "Could not load circulars from ntrca.gov.bd",
            parser = ::parseNtrcaHtml
        )
    }
}
