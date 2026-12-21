package com.example.jobwidget.ui

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.Patterns
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.example.jobwidget.MainActivity
import com.example.jobwidget.R
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.FirebaseFavoritesSync
import com.example.jobwidget.databinding.ActivityLoginBinding
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private var isSignUpMode: Boolean = false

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

        val baseLeft = binding.loginRoot.paddingLeft
        val baseTop = binding.loginRoot.paddingTop
        val baseRight = binding.loginRoot.paddingRight
        val baseBottom = binding.loginRoot.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.loginRoot) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.loginRoot.setPadding(
                baseLeft + bars.left,
                baseTop + bars.top,
                baseRight + bars.right,
                baseBottom + bars.bottom
            )
            insets
        }

        binding.tabModeSignIn.setOnClickListener { setMode(signUp = false) }
        binding.tabModeSignUp.setOnClickListener { setMode(signUp = true) }
        binding.btnEmailAuth.setOnClickListener { submitEmailPassword() }
        binding.btnEmailLinkAuth.setOnClickListener { sendEmailLink() }
        binding.btnGoogleAuth.setOnClickListener { launchGoogleSignIn() }

        setMode(signUp = false)
        handleIncomingEmailLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingEmailLink(intent)
    }

    private fun setMode(signUp: Boolean) {
        isSignUpMode = signUp
        clearError()
        styleModeTab(binding.tabModeSignIn, !signUp)
        styleModeTab(binding.tabModeSignUp, signUp)
        binding.btnEmailAuth.text = if (signUp) "Create Account" else "Sign In"
    }

    private fun styleModeTab(tab: TextView, selected: Boolean) {
        if (selected) {
            tab.setBackgroundResource(R.drawable.bg_cf_button_blue)
            tab.setTextColor(ContextCompat.getColor(this, R.color.white))
            tab.setTypeface(null, Typeface.BOLD)
        } else {
            tab.background = null
            tab.setTextColor(ContextCompat.getColor(this, R.color.cf_text_secondary))
            tab.setTypeface(null, Typeface.NORMAL)
        }
    }

    private fun submitEmailPassword() {
        clearError()
        val email = binding.etLoginEmail.text?.toString()?.trim().orEmpty()
        val password = binding.etLoginPassword.text?.toString().orEmpty()

        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            showError("Enter a valid email address.")
            return
        }
        if (password.length < 6) {
            showError("Password must be at least 6 characters.")
            return
        }

        setLoading(true)
        lifecycleScope.launch {
            val res = if (isSignUpMode) {
                FirebaseFavoritesSync.signUpWithEmailPassword(this@LoginActivity, email, password)
            } else {
                FirebaseFavoritesSync.signInWithEmailPassword(this@LoginActivity, email, password)
            }
            setLoading(false)
            res.onSuccess {
                openMainAndFinish()
            }.onFailure { err ->
                showError(err.message ?: "Authentication failed.")
            }
        }
    }

    private fun sendEmailLink() {
        clearError()
        val email = binding.etLoginEmail.text?.toString()?.trim().orEmpty()
        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            showError("Enter your email address first to receive a sign-in link.")
            return
        }
        setLoading(true)
        lifecycleScope.launch {
            val res = FirebaseFavoritesSync.sendEmailSignInLink(this@LoginActivity, email)
            setLoading(false)
            res.onSuccess {
                Toast.makeText(
                    this@LoginActivity,
                    "Sign-in link sent to $email. Open it on this device.",
                    Toast.LENGTH_LONG
                ).show()
            }.onFailure { err ->
                showError(err.message ?: "Could not send sign-in link.")
            }
        }
    }

    private fun launchGoogleSignIn() {
        clearError()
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
        binding.btnEmailAuth.isEnabled = !loading
        binding.btnEmailLinkAuth.isEnabled = !loading
        binding.btnGoogleAuth.isEnabled = !loading
    }

    private fun showError(msg: String) {
        binding.tvLoginError.text = msg
        binding.tvLoginError.visibility = View.VISIBLE
    }

    private fun clearError() {
        binding.tvLoginError.visibility = View.GONE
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
