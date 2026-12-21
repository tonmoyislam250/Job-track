package com.example.jobwidget.data

import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.ActionCodeSettings
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject

object FirebaseFavoritesSync {

    private data class FavoriteOrgEntry(
        val org: GovtOrg,
        val favoritePostIds: LinkedHashSet<Int>
    )

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cachedUid: String? = null
    private val memoryFavorites = LinkedHashMap<String, FavoriteOrgEntry>()

    @Volatile
    var memoryToken: String? = null

    @Volatile
    var memoryThemeMode: String? = null

    @Volatile
    var memoryPrivateIndustryId: Int? = null

    @Volatile
    var memoryGovtSourceFilter: String? = null

    private fun ensureInitialized(context: Context): Boolean {
        return try {
            if (FirebaseApp.getApps(context).isNotEmpty()) {
                true
            } else {
                FirebaseApp.initializeApp(context) != null
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isConfigured(context: Context): Boolean = ensureInitialized(context)

    fun currentUser(context: Context): FirebaseUser? {
        if (!ensureInitialized(context)) return null
        return try {
            FirebaseAuth.getInstance().currentUser
        } catch (_: Exception) {
            null
        }
    }

    fun buildGoogleSignInClient(context: Context): GoogleSignInClient? {
        if (!ensureInitialized(context)) return null
        val clientIdRes = context.resources.getIdentifier(
            "default_web_client_id",
            "string",
            context.packageName
        )
        if (clientIdRes == 0) return null
        val webClientId = context.getString(clientIdRes).trim()
        if (webClientId.isEmpty()) return null

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(webClientId)
            .requestEmail()
            .build()
        return GoogleSignIn.getClient(context, gso)
    }

    suspend fun signInWithEmailPassword(
        context: Context,
        email: String,
        password: String
    ): Result<FirebaseUser> = withContext(Dispatchers.IO) {
        if (!ensureInitialized(context)) {
            return@withContext Result.failure(IllegalStateException("Firebase is not configured yet."))
        }
        return@withContext try {
            val result = FirebaseAuth.getInstance()
                .signInWithEmailAndPassword(email.trim(), password)
                .await()
            val user = result.user ?: throw IllegalStateException("No user returned by Firebase")
            syncFromCloud(context)
            Result.success(user)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun signUpWithEmailPassword(
        context: Context,
        email: String,
        password: String
    ): Result<FirebaseUser> = withContext(Dispatchers.IO) {
        if (!ensureInitialized(context)) {
            return@withContext Result.failure(IllegalStateException("Firebase is not configured yet."))
        }
        return@withContext try {
            val result = FirebaseAuth.getInstance()
                .createUserWithEmailAndPassword(email.trim(), password)
                .await()
            val user = result.user ?: throw IllegalStateException("No user returned by Firebase")
            syncFromCloud(context)
            Result.success(user)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun signInWithGoogleIdToken(
        context: Context,
        idToken: String
    ): Result<FirebaseUser> = withContext(Dispatchers.IO) {
        if (!ensureInitialized(context)) {
            return@withContext Result.failure(IllegalStateException("Firebase is not configured yet."))
        }
        return@withContext try {
            val credential = GoogleAuthProvider.getCredential(idToken, null)
            val result = FirebaseAuth.getInstance().signInWithCredential(credential).await()
            val user = result.user ?: throw IllegalStateException("No user returned by Firebase")
            syncFromCloud(context)
            Result.success(user)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun sendEmailSignInLink(
        context: Context,
        email: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!ensureInitialized(context)) {
            return@withContext Result.failure(IllegalStateException("Firebase is not configured yet."))
        }
        return@withContext try {
            val projectId = FirebaseApp.getInstance().options.projectId
            val continueUrl = if (!projectId.isNullOrBlank()) {
                "https://$projectId.firebaseapp.com/auth"
            } else {
                "https://${context.packageName}.firebaseapp.com/auth"
            }
            val settings = ActionCodeSettings.newBuilder()
                .setUrl(continueUrl)
                .setHandleCodeInApp(true)
                .setAndroidPackageName(context.packageName, true, null)
                .build()
            FirebaseAuth.getInstance().sendSignInLinkToEmail(email.trim(), settings).await()
            AppPreferences.setPendingEmailLink(context, email.trim())
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun isIncomingEmailLink(context: Context, intent: Intent?): Boolean {
        if (!ensureInitialized(context)) return false
        val link = intent?.data?.toString() ?: return false
        return try {
            FirebaseAuth.getInstance().isSignInWithEmailLink(link)
        } catch (_: Exception) {
            false
        }
    }

    suspend fun completeEmailLinkSignIn(
        context: Context,
        email: String,
        link: String
    ): Result<FirebaseUser> = withContext(Dispatchers.IO) {
        if (!ensureInitialized(context)) {
            return@withContext Result.failure(IllegalStateException("Firebase is not configured yet."))
        }
        return@withContext try {
            val result = FirebaseAuth.getInstance().signInWithEmailLink(email.trim(), link).await()
            val user = result.user ?: throw IllegalStateException("No user returned by Firebase")
            AppPreferences.setPendingEmailLink(context, null)
            syncFromCloud(context)
            Result.success(user)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun signOut(context: Context) = withContext(Dispatchers.IO) {
        if (ensureInitialized(context)) {
            runCatching { FirebaseAuth.getInstance().signOut() }
            runCatching { buildGoogleSignInClient(context)?.signOut()?.await() }
        }
        synchronized(memoryFavorites) {
            cachedUid = null
            memoryFavorites.clear()
        }
        memoryToken = null
        memoryThemeMode = null
        memoryPrivateIndustryId = null
        memoryGovtSourceFilter = null
    }

    fun pushSettingsInBackground(context: Context) {
        val appCtx = context.applicationContext
        bgScope.launch {
            pushSettingsToCloud(appCtx)
        }
    }

    suspend fun pushSettingsToCloud(context: Context) = withContext(Dispatchers.IO) {
        val user = currentUser(context) ?: return@withContext
        try {
            val payload = hashMapOf<String, Any?>(
                "teletalkToken" to memoryToken,
                "themeMode" to (memoryThemeMode ?: AppPreferences.THEME_SYSTEM),
                "privateIndustryId" to (memoryPrivateIndustryId ?: BdjobsIndustries.DEFAULT_INDUSTRY_ID),
                "govtSourceFilter" to (memoryGovtSourceFilter ?: GovtSource.TELETALK.name),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            FirebaseFirestore.getInstance()
                .collection("users")
                .document(user.uid)
                .collection("settings")
                .document("preferences")
                .set(payload)
                .await()
        } catch (_: Exception) {
        }
    }

    private fun docIdFor(sector: JobSector, orgId: Int): String = "${sector.name}_$orgId"

    fun getFavoritePostIdsForOrg(sector: JobSector, orgId: Int): Set<Int> {
        synchronized(memoryFavorites) {
            return memoryFavorites[docIdFor(sector, orgId)]?.favoritePostIds?.toSet() ?: emptySet()
        }
    }

    fun loadFavoriteOrgs(sector: JobSector): List<GovtOrg> {
        synchronized(memoryFavorites) {
            return memoryFavorites.values
                .filter { it.org.sector == sector && it.favoritePostIds.isNotEmpty() }
                .map { it.org }
        }
    }

    fun loadFavoriteOrgById(sector: JobSector, orgId: Int): GovtOrg? {
        synchronized(memoryFavorites) {
            return memoryFavorites[docIdFor(sector, orgId)]?.org
        }
    }

    fun toggleFavoritePostInMemory(org: GovtOrg, post: JobPost): Set<Int> {
        val key = docIdFor(org.sector, org.id)
        synchronized(memoryFavorites) {
            val existing = memoryFavorites[key]
            if (existing != null) {
                if (existing.favoritePostIds.contains(post.id)) {
                    existing.favoritePostIds.remove(post.id)
                    if (existing.favoritePostIds.isEmpty()) {
                        memoryFavorites.remove(key)
                        return emptySet()
                    }
                    memoryFavorites[key] = existing.copy(org = org)
                } else {
                    existing.favoritePostIds.add(post.id)
                    memoryFavorites[key] = existing.copy(org = org)
                }
                return existing.favoritePostIds.toSet()
            } else {
                val ids = linkedSetOf(post.id)
                memoryFavorites[key] = FavoriteOrgEntry(org = org, favoritePostIds = ids)
                return ids.toSet()
            }
        }
    }

    fun updateFavoriteOrgSnapshotInMemoryIfPresent(org: GovtOrg): Set<Int>? {
        val key = docIdFor(org.sector, org.id)
        synchronized(memoryFavorites) {
            val existing = memoryFavorites[key] ?: return null
            memoryFavorites[key] = existing.copy(org = org)
            return existing.favoritePostIds.toSet()
        }
    }

    suspend fun pushOrgFavoriteToCloud(
        context: Context,
        org: GovtOrg,
        favoritePostIds: Set<Int>
    ) = withContext(Dispatchers.IO) {
        val user = currentUser(context) ?: return@withContext
        try {
            val docRef = FirebaseFirestore.getInstance()
                .collection("users")
                .document(user.uid)
                .collection("favorites")
                .document(docIdFor(org.sector, org.id))

            if (favoritePostIds.isEmpty()) {
                docRef.delete().await()
            } else {
                val payload = hashMapOf(
                    "orgJson" to AppPreferences.orgToJson(org).toString(),
                    "favoritePostIds" to favoritePostIds.toList(),
                    "sector" to org.sector.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(payload).await()
            }
        } catch (_: Exception) {
        }
    }

    suspend fun syncFromCloud(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        val user = currentUser(context)
            ?: return@withContext Result.failure(IllegalStateException("Not signed in"))
        return@withContext try {
            val snapshot = FirebaseFirestore.getInstance()
                .collection("users")
                .document(user.uid)
                .collection("favorites")
                .get()
                .await()

            val loaded = LinkedHashMap<String, FavoriteOrgEntry>()
            for (doc in snapshot.documents) {
                val orgJsonStr = doc.getString("orgJson") ?: continue
                val org = AppPreferences.jsonToOrg(
                    JSONObject(orgJsonStr),
                    JobSector.GOVT,
                    GovtSource.TELETALK
                )
                val rawIds = doc.get("favoritePostIds") as? List<*> ?: continue
                val favIds = LinkedHashSet<Int>()
                for (item in rawIds) {
                    val num = (item as? Number)?.toInt()
                    if (num != null) favIds.add(num)
                }
                if (favIds.isNotEmpty()) {
                    loaded[docIdFor(org.sector, org.id)] = FavoriteOrgEntry(org, favIds)
                }
            }

            synchronized(memoryFavorites) {
                cachedUid = user.uid
                memoryFavorites.clear()
                memoryFavorites.putAll(loaded)
            }

            val settingsDoc = FirebaseFirestore.getInstance()
                .collection("users")
                .document(user.uid)
                .collection("settings")
                .document("preferences")
                .get()
                .await()
            if (settingsDoc.exists()) {
                memoryToken = settingsDoc.getString("teletalkToken")?.takeIf { it.isNotBlank() }
                memoryThemeMode = settingsDoc.getString("themeMode")?.takeIf { it.isNotBlank() }
                memoryPrivateIndustryId = (settingsDoc.get("privateIndustryId") as? Number)?.toInt()
                memoryGovtSourceFilter = settingsDoc.getString("govtSourceFilter")?.takeIf { it.isNotBlank() }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
