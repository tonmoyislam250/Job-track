package com.example.jobwidget.ui

import android.content.Intent
import android.os.Bundle
import android.util.Patterns
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.jobwidget.MainActivity
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.FirebaseFavoritesSync
import com.example.jobwidget.databinding.ActivityLoginBinding
import com.example.jobwidget.updater.AppUpdateDialogHelper
import com.example.jobwidget.updater.AppUpdateManager
import com.example.jobwidget.updater.ReleaseInfo
import com.example.jobwidget.updater.UpdateCheckResult
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private var pendingUpdateRelease: ReleaseInfo? = null

    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val release = pendingUpdateRelease
        if (release != null && AppUpdateManager.canRequestPackageInstalls(this)) {
            pendingUpdateRelease = null
            AppUpdateDialogHelper.startUpdateDownload(this, release)
        } else if (release != null) {
            Toast.makeText(
                this,
                "Allow \"Install unknown apps\" to auto-update.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val googleSignInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            val idToken = account.idToken
            if (idToken.isNullOrBlank()) {
                showError("Google Sign-In failed: missing ID token.")
                return@registerForActivityResult
            }
            setLoading(true)
            lifecycleScope.launch {
                val res = FirebaseFavoritesSync.signInWithGoogleIdToken(this@LoginActivity, idToken)
                setLoading(false)
                res.onSuccess {
                    openMainAndFinish()
                }.onFailure { err ->
                    showError(err.message ?: "Google Sign-In failed.")
                }
            }
        } catch (e: ApiException) {
            if (result.resultCode != RESULT_CANCELED) {
                showError("Google Sign-In failed (code ${e.statusCode}).")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!FirebaseFavoritesSync.isIncomingEmailLink(this, intent) &&
            FirebaseFavoritesSync.currentUser(this) != null
        ) {
            openMainAndFinish()
            return
        }

        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeUtils.setup(this, binding.loginRoot, binding.loginRoot)
        animateLoginCardEntrance()

        binding.btnEmailLinkAuth.setOnClickListener { sendEmailLink() }
        binding.btnGoogleAuth.setOnClickListener { launchGoogleSignIn() }

        handleIncomingEmailLink(intent)
        if (savedInstanceState == null) {
            checkForAppUpdate()
        }
    }

    private fun checkForAppUpdate() {
        lifecycleScope.launch {
            val result = AppUpdateManager.checkForUpdateDetailed(this@LoginActivity)
            if (isFinishing || isDestroyed) return@launch
            if (result is UpdateCheckResult.Available) {
                AppUpdateDialogHelper.showUpdateDialog(this@LoginActivity, result.release) { release ->
                    pendingUpdateRelease = release
                    installPermissionLauncher.launch(
                        AppUpdateManager.buildInstallPermissionIntent(this@LoginActivity)
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingEmailLink(intent)
    }

    private fun sendEmailLink() {
        clearMessages()
        val email = binding.etLoginEmail.text?.toString()?.trim().orEmpty()
        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            showError("Enter a valid email address.")
            return
        }
        setLoading(true)
        lifecycleScope.launch {
            val res = FirebaseFavoritesSync.sendEmailSignInLink(this@LoginActivity, email)
            setLoading(false)
            res.onSuccess {
                binding.tvEmailLinkSent.text =
                    "Sign-in link sent to $email. Check your inbox (or spam) and tap the link on this device."
                binding.tvEmailLinkSent.alpha = 0f
                binding.tvEmailLinkSent.visibility = View.VISIBLE
                binding.tvEmailLinkSent.animate().alpha(1f).setDuration(220L).start()
            }.onFailure { err ->
                showError(err.message ?: "Could not send sign-in link.")
            }
        }
    }

    private fun launchGoogleSignIn() {
        clearMessages()
        val client = FirebaseFavoritesSync.buildGoogleSignInClient(this)
        if (client == null) {
            showError("Google Sign-In is not configured.")
            return
        }
        googleSignInLauncher.launch(client.signInIntent)
    }

    private fun handleIncomingEmailLink(intent: Intent?) {
        if (!FirebaseFavoritesSync.isIncomingEmailLink(this, intent)) return
        val link = intent?.data?.toString() ?: return
        val savedEmail = AppPreferences.getPendingEmailLink(this)
        if (!savedEmail.isNullOrBlank()) {
            completeEmailLink(savedEmail, link)
        } else {
            val input = EditText(this).apply {
                hint = "Confirm your email"
                inputType = android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                setPadding(48, 32, 48, 16)
            }
            AlertDialog.Builder(this)
                .setTitle("Complete Email Sign-In")
                .setMessage("Enter the email address you used to request this link.")
                .setView(input)
                .setPositiveButton("Verify") { _, _ ->
                    val email = input.text?.toString()?.trim().orEmpty()
                    if (email.isNotEmpty()) completeEmailLink(email, link)
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun completeEmailLink(email: String, link: String) {
        setLoading(true)
        lifecycleScope.launch {
            val res = FirebaseFavoritesSync.completeEmailLinkSignIn(this@LoginActivity, email, link)
            setLoading(false)
            res.onSuccess {
                openMainAndFinish()
            }.onFailure { err ->
                showError(err.message ?: "Invalid or expired email link.")
            }
        }
    }

    private fun setLoading(loading: Boolean) {
        binding.progressLogin.visibility = if (loading) View.VISIBLE else View.GONE
        binding.btnEmailLinkAuth.isEnabled = !loading
        binding.btnGoogleAuth.isEnabled = !loading
    }

    private fun animateLoginCardEntrance() {
        val shift = 18f * resources.displayMetrics.density
        binding.loginCard.alpha = 0f
        binding.loginCard.translationY = shift
        binding.loginCard.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(300L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun showError(msg: String) {
        binding.tvLoginError.text = msg
        binding.tvLoginError.alpha = 0f
        binding.tvLoginError.visibility = View.VISIBLE
        binding.tvLoginError.animate().alpha(1f).setDuration(180L).start()
    }

    private fun clearMessages() {
        binding.tvLoginError.visibility = View.GONE
        binding.tvEmailLinkSent.visibility = View.GONE
    }

    private fun openMainAndFinish() {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        )
        finish()
    }
}
