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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject

object FirebaseFavoritesSync {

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
            FirebaseAuth.getInstance().currentUser?.also { user ->
                if (AppPreferences.getActiveFirebaseUid(context) != user.uid) {
                    AppPreferences.setActiveFirebaseUid(context, user.uid)
                }
            }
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
            AppPreferences.setActiveFirebaseUid(context, user.uid)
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
            AppPreferences.setActiveFirebaseUid(context, user.uid)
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
        AppPreferences.setActiveFirebaseUid(context, null)
    }

    private fun docIdFor(sector: JobSector, orgId: Int): String = "${sector.name}_$orgId"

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
            // Firestore offline persistence or next sync will handle transient network errors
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

            val cloudRecords = mutableListOf<AppPreferences.FavoriteOrgRecord>()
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
                    cloudRecords.add(AppPreferences.FavoriteOrgRecord(org, favIds))
                }
            }

            if (cloudRecords.isNotEmpty()) {
                AppPreferences.replaceAllFavoriteRecords(context, cloudRecords)
            } else {
                // If cloud is empty for this user, push any existing local favorites for this user up to cloud
                val local = AppPreferences.getAllFavoriteRecords(context)
                for (record in local) {
                    pushOrgFavoriteToCloud(context, record.org, record.favoritePostIds)
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
