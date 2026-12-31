package com.example.jobwidget.data

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object AppPreferences {
    private const val PREFS_NAME = "govt_job_prefs"
    private const val KEY_BEARER_TOKEN = "bearer_token"
    private const val KEY_LAST_SYNC_MS = "last_sync_ms"
    private const val KEY_LAST_BPSC_SYNC_MS = "last_bpsc_sync_ms"
    private const val KEY_LAST_BSCS_SYNC_MS = "last_bscs_sync_ms"
    private const val KEY_LAST_PRIVATE_SYNC_MS = "last_private_sync_ms"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_PRIVATE_INDUSTRY_ID = "private_industry_id"
    private const val KEY_PRIVATE_SOURCE = "private_source"
    private const val KEY_BDRECRUIT_CATEGORY_ID = "bdrecruit_category_id"
    private const val KEY_BDRECRUIT_CATEGORIES_JSON = "bdrecruit_categories_json"
    private const val KEY_NEXTJOBZ_CATEGORY_ID = "nextjobz_category_id"
    private const val KEY_GOVT_SOURCE_FILTER = "govt_source_filter_v2"
    private const val KEY_WIDGET_SECTOR_PREFIX = "widget_sector_"
    private const val KEY_ACTIVE_FIREBASE_UID = "active_firebase_uid"
    private const val KEY_PENDING_EMAIL_LINK = "pending_email_link"
    private const val KEY_DEADLINE_NOTIFS_ENABLED = "deadline_notifs_enabled"
    private const val KEY_DEADLINE_NOTIFS_SCOPE = "deadline_notifs_scope"

    const val NOTIF_SCOPE_FAVORITES = "favorites"
    const val NOTIF_SCOPE_ALL = "all"
    private const val CACHE_FILE_NAME = "cached_orgs_v1.json"
    private const val BPSC_CACHE_FILE_NAME = "cached_bpsc_orgs_v1.json"
    private const val BSCS_CACHE_FILE_NAME = "cached_bscs_orgs_v1.json"

    private fun privateCacheFileName(industryId: Int): String = "cached_private_orgs_ind_${industryId}_v1.json"
    private fun privateSyncKey(industryId: Int): String = "${KEY_LAST_PRIVATE_SYNC_MS}_ind_$industryId"
    private fun bdrecruitCacheFileName(categoryId: Int): String = "cached_bdrecruit_orgs_cat_${categoryId}_v1.json"
    private fun bdrecruitSyncKey(categoryId: Int): String = "last_bdrecruit_sync_ms_cat_$categoryId"
    private fun nextjobzCacheFileName(categoryId: Int): String = "cached_nextjobz_orgs_cat_${categoryId}_v1.json"
    private fun nextjobzSyncKey(categoryId: Int): String = "last_nextjobz_sync_ms_cat_$categoryId"

    const val THEME_SYSTEM = "system"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    const val DEFAULT_BEARER_TOKEN =
        "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpZCI6ODczNjg1LCJuYW1lIjoiVG9ubW95IiwiZW1haWwiOiJ0b25tb3lrOTgzQGdtYWlsLmNvbSIsInBob25lX251bWJlciI6Ijg4MDEzMDQ3MTM1MDUiLCJ1c2VyX25hbWUiOm51bGwsImlzX2FjdGl2ZSI6dHJ1ZSwiaXNfc3RhZmYiOmZhbHNlLCJpc19wcmVtaXVtIjp0cnVlLCJwcm9maWxlX3ZlcmlmaWVkIjpmYWxzZSwidXNlcl90eXBlIjoxLCJqb2Jfc2Vla2VyX2lkIjoiOEVFSFQwRklYRiIsImVtYWlsX3ZlcmlmaWVkIjp0cnVlLCJwaG9uZV92ZXJpZmllZCI6dHJ1ZSwicGFja2FnZV9leHBpcmVkX2F0IjoiMjAyNy0wMy0yOVQxNzo1OTo1OS45OTlaIiwiaXNfZ292dF9yZWNydWl0ZXIiOmZhbHNlLCJpc19wcml2YXRlX3JlY3J1aXRlciI6ZmFsc2UsImlzX2dvb2dsZSI6dHJ1ZSwiaXNfZmFjZWJvb2siOmZhbHNlLCJpc19saW5rZWRfaW4iOmZhbHNlLCJpc19yZWNydWl0ZXJfc3RhZmYiOmZhbHNlLCJpc19zdXBlcl9hZG1pbiI6ZmFsc2UsImlzX2FkbWluIjpmYWxzZSwiaXNfbWFuYWdlciI6ZmFsc2UsImlhdCI6MTc5NTU4ODI5OSwiZXhwIjoxNzk2MTkzMDk5fQ.MG4KjU-AzXpckrIWpFU5HnyX84PdxYMtBxMZ1yHWDUI"

    fun getToken(context: Context): String {
        return FirebaseFavoritesSync.memoryToken ?: DEFAULT_BEARER_TOKEN
    }

    fun saveToken(context: Context, token: String) {
        val extracted = JwtUtils.extractJwtToken(token)
        val cleaned = extracted ?: token.trim().removePrefix("Bearer ").trim()
        FirebaseFavoritesSync.memoryToken = cleaned.ifBlank { null }
        FirebaseFavoritesSync.pushSettingsInBackground(context)
    }

    fun resetDefaultToken(context: Context) {
        FirebaseFavoritesSync.memoryToken = null
        FirebaseFavoritesSync.pushSettingsInBackground(context)
    }

    fun getPrivateIndustryId(context: Context): Int {
        val raw = FirebaseFavoritesSync.memoryPrivateIndustryId ?: BdjobsIndustries.DEFAULT_INDUSTRY_ID
        return BdjobsIndustries.findById(raw).id
    }

    fun setPrivateIndustryId(context: Context, industryId: Int) {
        val resolved = BdjobsIndustries.findById(industryId).id
        FirebaseFavoritesSync.memoryPrivateIndustryId = resolved
        FirebaseFavoritesSync.pushSettingsInBackground(context)
    }

    fun getPrivateSource(context: Context): PrivateSource {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PRIVATE_SOURCE, PrivateSource.BDJOBS.name)
        return raw?.let { runCatching { PrivateSource.valueOf(it) }.getOrNull() } ?: PrivateSource.BDJOBS
    }

    fun setPrivateSource(context: Context, source: PrivateSource) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PRIVATE_SOURCE, source.name)
            .apply()
    }

    fun getBdrecruitCategoryId(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_BDRECRUIT_CATEGORY_ID, 0)
    }

    fun setBdrecruitCategoryId(context: Context, categoryId: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_BDRECRUIT_CATEGORY_ID, categoryId)
            .apply()
    }

    fun saveBdrecruitCategories(context: Context, categories: List<BdrecruitCategory>) {
        val arr = JSONArray()
        for (cat in categories) {
            arr.put(JSONObject().apply {
                put("id", cat.id)
                put("name", cat.name)
                put("slug", cat.slug)
                put("count", cat.count)
            })
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BDRECRUIT_CATEGORIES_JSON, arr.toString())
            .apply()
    }

    fun loadBdrecruitCategories(context: Context): List<BdrecruitCategory> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_BDRECRUIT_CATEGORIES_JSON, null)
            ?.takeIf { it.isNotBlank() } ?: return BdrecruitApiClient.DEFAULT_CATEGORIES
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<BdrecruitCategory>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    BdrecruitCategory(
                        id = obj.optInt("id", 0),
                        name = obj.optString("name", ""),
                        slug = obj.optString("slug", ""),
                        count = obj.optInt("count", 0)
                    )
                )
            }
            list.ifEmpty { BdrecruitApiClient.DEFAULT_CATEGORIES }
        } catch (_: Exception) {
            BdrecruitApiClient.DEFAULT_CATEGORIES
        }
    }

    fun saveBdrecruitOrgs(
        context: Context,
        categoryId: Int,
        orgs: List<GovtOrg>,
        syncTimeMs: Long = System.currentTimeMillis()
    ) {
        writeOrgsToFile(
            context = context,
            orgs = orgs,
            fileName = bdrecruitCacheFileName(categoryId),
            syncKey = bdrecruitSyncKey(categoryId),
            syncTimeMs = syncTimeMs
        )
    }

    fun loadBdrecruitOrgs(context: Context, categoryId: Int): List<GovtOrg> {
        return readOrgsFromFile(
            context = context,
            fileName = bdrecruitCacheFileName(categoryId),
            defaultSector = JobSector.PRIVATE,
            defaultGovtSource = GovtSource.TELETALK
        )
    }

    fun getNextjobzCategoryId(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_NEXTJOBZ_CATEGORY_ID, NextjobzCategory.PRIVATE.id)
    }

    fun setNextjobzCategoryId(context: Context, categoryId: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_NEXTJOBZ_CATEGORY_ID, categoryId)
            .apply()
    }

    fun saveNextjobzOrgs(
        context: Context,
        categoryId: Int,
        orgs: List<GovtOrg>,
        syncTimeMs: Long = System.currentTimeMillis()
    ) {
        writeOrgsToFile(
            context = context,
            orgs = orgs,
            fileName = nextjobzCacheFileName(categoryId),
            syncKey = nextjobzSyncKey(categoryId),
            syncTimeMs = syncTimeMs
        )
    }

    fun loadNextjobzOrgs(context: Context, categoryId: Int): List<GovtOrg> {
        return readOrgsFromFile(
            context = context,
            fileName = nextjobzCacheFileName(categoryId),
            defaultSector = JobSector.PRIVATE,
            defaultGovtSource = GovtSource.TELETALK
        )
    }

    fun getGovtSourceFilter(context: Context): String {
        return FirebaseFavoritesSync.memoryGovtSourceFilter ?: GovtSource.TELETALK.name
    }

    fun setGovtSourceFilter(context: Context, filterName: String) {
        FirebaseFavoritesSync.memoryGovtSourceFilter = filterName
        FirebaseFavoritesSync.pushSettingsInBackground(context)
    }

    fun getLastSyncMs(
        context: Context,
        sector: JobSector = JobSector.GOVT,
        privateIndustryId: Int = getPrivateIndustryId(context)
    ): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return if (sector == JobSector.PRIVATE) {
            when (getPrivateSource(context)) {
                PrivateSource.BDRECRUIT -> prefs.getLong(bdrecruitSyncKey(getBdrecruitCategoryId(context)), 0L)
                PrivateSource.NEXTJOBZ -> prefs.getLong(nextjobzSyncKey(getNextjobzCategoryId(context)), 0L)
                PrivateSource.BDJOBS -> prefs.getLong(privateSyncKey(privateIndustryId), 0L)
            }
        } else {
            GovtSource.entries.maxOf { getGovtSourceSyncMs(context, it) }
        }
    }

    fun getGovtSourceSyncMs(context: Context, source: GovtSource): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(govtSourceSyncKey(source), 0L)
    }

    private fun govtSourceCacheFileName(source: GovtSource): String = when (source) {
        GovtSource.TELETALK -> CACHE_FILE_NAME
        else -> "cached_${source.name.lowercase()}_orgs_v1.json"
    }

    private fun govtSourceSyncKey(source: GovtSource): String = when (source) {
        GovtSource.TELETALK -> KEY_LAST_SYNC_MS
        GovtSource.BPSC -> KEY_LAST_BPSC_SYNC_MS
        GovtSource.BSCS -> KEY_LAST_BSCS_SYNC_MS
        else -> "last_${source.name.lowercase()}_sync_ms"
    }

    fun saveGovtSourceOrgs(
        context: Context,
        source: GovtSource,
        orgs: List<GovtOrg>,
        syncTimeMs: Long = System.currentTimeMillis()
    ) {
        val tagged = orgs.map { it.copy(sector = JobSector.GOVT, govtSource = source) }
        writeOrgsToFile(
            context = context,
            orgs = tagged,
            fileName = govtSourceCacheFileName(source),
            syncKey = govtSourceSyncKey(source),
            syncTimeMs = syncTimeMs
        )
    }

    fun loadGovtSourceOrgs(context: Context, source: GovtSource): List<GovtOrg> {
        return readOrgsFromFile(
            context = context,
            fileName = govtSourceCacheFileName(source),
            defaultSector = JobSector.GOVT,
            defaultGovtSource = source
        )
    }

    fun getThemeMode(context: Context): String {
        return FirebaseFavoritesSync.memoryThemeMode ?: THEME_SYSTEM
    }

    fun setThemeMode(context: Context, mode: String) {
        FirebaseFavoritesSync.memoryThemeMode = mode
        applyTheme(mode)
        FirebaseFavoritesSync.pushSettingsInBackground(context)
    }

    fun applySavedTheme(context: Context) {
        applyTheme(getThemeMode(context))
    }

    fun getWidgetSector(context: Context, appWidgetId: Int): JobSector {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("$KEY_WIDGET_SECTOR_PREFIX$appWidgetId", JobSector.GOVT.name)
        return raw?.let { runCatching { JobSector.valueOf(it) }.getOrNull() } ?: JobSector.GOVT
    }

    fun setWidgetSector(context: Context, appWidgetId: Int, sector: JobSector) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("$KEY_WIDGET_SECTOR_PREFIX$appWidgetId", sector.name)
            .apply()
    }

    private fun applyTheme(mode: String) {
        val delegateMode = when (mode) {
            THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(delegateMode)
    }

    fun saveCachedOrgs(
        context: Context,
        orgs: List<GovtOrg>,
        syncTimeMs: Long = System.currentTimeMillis(),
        sector: JobSector = JobSector.GOVT,
        privateIndustryId: Int = getPrivateIndustryId(context)
    ) {
        val fileName = if (sector == JobSector.PRIVATE) privateCacheFileName(privateIndustryId) else CACHE_FILE_NAME
        val syncKey = if (sector == JobSector.PRIVATE) privateSyncKey(privateIndustryId) else KEY_LAST_SYNC_MS
        writeOrgsToFile(context, orgs, fileName, syncKey, syncTimeMs)
    }

    internal fun orgToJson(org: GovtOrg): JSONObject {
        return JSONObject().apply {
            put("id", org.id)
            put("name", org.name)
            putOpt("nameBn", org.nameBn)
            put("shortName", org.shortName)
            putOpt("logoPath", org.logoPath)
            putOpt("website", org.website)
            putOpt("jobCreatedAt", org.jobCreatedAt)
            putOpt("deadlineDateIso", org.deadlineDateIso)
            putOpt("advertisementFile", org.advertisementFile)
            putOpt("applicationSite", org.applicationSite)
            put("sector", org.sector.name)
            put("govtSource", org.govtSource.name)
            putOpt("ageText", org.ageText)
            putOpt("locationText", org.locationText)
            putOpt("experienceText", org.experienceText)
            val postsArr = JSONArray()
            for (post in org.posts) {
                postsArr.put(JSONObject().apply {
                    put("id", post.id)
                    put("jobTitle", post.jobTitle)
                    putOpt("jobTitleBn", post.jobTitleBn)
                    put("organizationId", post.organizationId)
                    putOpt("vacancy", post.vacancy)
                    put("vacancyNotSpecific", post.vacancyNotSpecific)
                    putOpt("deadlineDateIso", post.deadlineDateIso)
                    putOpt("advertisementFile", post.advertisementFile)
                    putOpt("applicationSite", post.applicationSite)
                    if (post.minAge != null) put("minAge", post.minAge)
                    if (post.maxAge != null) put("maxAge", post.maxAge)
                    put("detailsLoaded", post.detailsLoaded)
                    putOpt("metaSubtitle", post.metaSubtitle)
                    putOpt("ageText", post.ageText)
                    putOpt("locationText", post.locationText)
                    putOpt("experienceText", post.experienceText)
                    putOpt("responsibilitiesText", post.responsibilitiesText)
                    putOpt("requirementsText", post.requirementsText)
                })
            }
            put("posts", postsArr)
        }
    }

    internal fun jsonToOrg(
        obj: JSONObject,
        defaultSector: JobSector,
        defaultGovtSource: GovtSource
    ): GovtOrg {
        val postsArr = obj.optJSONArray("posts") ?: JSONArray()
        val posts = ArrayList<JobPost>(postsArr.length())
        for (j in 0 until postsArr.length()) {
            val p = postsArr.getJSONObject(j)
            posts.add(
                JobPost(
                    id = p.getInt("id"),
                    jobTitle = p.optString("jobTitle", ""),
                    jobTitleBn = p.optStringOrNull("jobTitleBn"),
                    organizationId = p.optInt("organizationId", obj.getInt("id")),
                    vacancy = p.optStringOrNull("vacancy"),
                    vacancyNotSpecific = p.optBoolean("vacancyNotSpecific", false),
                    deadlineDateIso = p.optStringOrNull("deadlineDateIso"),
                    advertisementFile = p.optStringOrNull("advertisementFile"),
                    applicationSite = p.optStringOrNull("applicationSite"),
                    minAge = if (p.has("minAge") && !p.isNull("minAge")) p.getInt("minAge") else null,
                    maxAge = if (p.has("maxAge") && !p.isNull("maxAge")) p.getInt("maxAge") else null,
                    detailsLoaded = p.optBoolean("detailsLoaded", false),
                    metaSubtitle = p.optStringOrNull("metaSubtitle"),
                    ageText = p.optStringOrNull("ageText"),
                    locationText = p.optStringOrNull("locationText"),
                    experienceText = p.optStringOrNull("experienceText"),
                    responsibilitiesText = p.optStringOrNull("responsibilitiesText"),
                    requirementsText = p.optStringOrNull("requirementsText")
                )
            )
        }
        val parsedSector = obj.optStringOrNull("sector")?.let {
            runCatching { JobSector.valueOf(it) }.getOrNull()
        } ?: defaultSector
        val parsedGovtSource = obj.optStringOrNull("govtSource")?.let {
            runCatching { GovtSource.valueOf(it) }.getOrNull()
        } ?: defaultGovtSource
        return GovtOrg(
            id = obj.getInt("id"),
            name = obj.optString("name", ""),
            nameBn = obj.optStringOrNull("nameBn"),
            shortName = obj.optString("shortName", ""),
            logoPath = obj.optStringOrNull("logoPath"),
            website = obj.optStringOrNull("website"),
            jobCreatedAt = obj.optStringOrNull("jobCreatedAt"),
            posts = posts,
            deadlineDateIso = obj.optStringOrNull("deadlineDateIso"),
            advertisementFile = obj.optStringOrNull("advertisementFile"),
            applicationSite = obj.optStringOrNull("applicationSite"),
            sector = parsedSector,
            govtSource = parsedGovtSource,
            ageText = obj.optStringOrNull("ageText"),
            locationText = obj.optStringOrNull("locationText"),
            experienceText = obj.optStringOrNull("experienceText")
        )
    }

    private fun writeOrgsToFile(
        context: Context,
        orgs: List<GovtOrg>,
        fileName: String,
        syncKey: String,
        syncTimeMs: Long
    ) {
        val jsonArray = JSONArray()
        for (org in orgs) {
            jsonArray.put(orgToJson(org))
        }

        val cacheFile = File(context.filesDir, fileName)
        cacheFile.writeText(jsonArray.toString())

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(syncKey, syncTimeMs)
            .apply()
    }

    fun loadCachedOrgs(
        context: Context,
        sector: JobSector = JobSector.GOVT,
        privateIndustryId: Int = getPrivateIndustryId(context)
    ): List<GovtOrg> {
        if (sector == JobSector.PRIVATE) {
            return when (getPrivateSource(context)) {
                PrivateSource.BDRECRUIT -> loadBdrecruitOrgs(context, getBdrecruitCategoryId(context))
                PrivateSource.NEXTJOBZ -> loadNextjobzOrgs(context, getNextjobzCategoryId(context))
                PrivateSource.BDJOBS -> readOrgsFromFile(
                    context = context,
                    fileName = privateCacheFileName(privateIndustryId),
                    defaultSector = JobSector.PRIVATE,
                    defaultGovtSource = GovtSource.TELETALK
                )
            }
        }
        return GovtSource.entries.flatMap { loadGovtSourceOrgs(context, it) }
    }

    private fun readOrgsFromFile(
        context: Context,
        fileName: String,
        defaultSector: JobSector,
        defaultGovtSource: GovtSource
    ): List<GovtOrg> {
        val cacheFile = File(context.filesDir, fileName)
        if (!cacheFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(cacheFile.readText())
            val list = ArrayList<GovtOrg>(arr.length())
            for (i in 0 until arr.length()) {
                list.add(jsonToOrg(arr.getJSONObject(i), defaultSector, defaultGovtSource))
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getPendingEmailLink(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PENDING_EMAIL_LINK, null)
            ?.takeIf { it.isNotBlank() }
    }

    fun setPendingEmailLink(context: Context, email: String?) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PENDING_EMAIL_LINK, email)
            .apply()
    }

    fun isDeadlineNotificationsEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DEADLINE_NOTIFS_ENABLED, true)
    }

    fun setDeadlineNotificationsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DEADLINE_NOTIFS_ENABLED, enabled)
            .apply()
    }

    fun getDeadlineNotificationScope(context: Context): String {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DEADLINE_NOTIFS_SCOPE, NOTIF_SCOPE_FAVORITES)
        return if (raw == NOTIF_SCOPE_ALL) NOTIF_SCOPE_ALL else NOTIF_SCOPE_FAVORITES
    }

    fun setDeadlineNotificationScope(context: Context, scope: String) {
        val resolved = if (scope == NOTIF_SCOPE_ALL) NOTIF_SCOPE_ALL else NOTIF_SCOPE_FAVORITES
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DEADLINE_NOTIFS_SCOPE, resolved)
            .apply()
    }
}

internal fun JSONObject.optStringOrNull(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val value = optString(key, "").trim()
    return if (value.isEmpty() || value.equals("null", ignoreCase = true)) null else value
}
