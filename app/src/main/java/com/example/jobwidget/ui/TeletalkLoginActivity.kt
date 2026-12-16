package com.example.jobwidget.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.JwtUtils
import com.example.jobwidget.databinding.ActivityTeletalkLoginBinding

class TeletalkLoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTeletalkLoginBinding
    private val handler = Handler(Looper.getMainLooper())
    private var captured = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!captured && !isFinishing && !isDestroyed) {
                injectAndScanTokens()
                handler.postDelayed(this, 1500L)
            }
        }
    }

    companion object {
        private const val LOGIN_URL = "https://alljobs.teletalk.com.bd/"
        private const val JS_BRIDGE_NAME = "TokenCaptureBridge"

        private val CAPTURE_JS = """
            (function() {
              try {
                if (!window.__cfTokenHooked) {
                  window.__cfTokenHooked = true;
                  var origFetch = window.fetch;
                  if (origFetch) {
                    window.fetch = function(input, init) {
                      try {
                        if (init && init.headers) {
                          var h = init.headers;
                          var auth = (typeof h.get === 'function') ? h.get('Authorization') : (h['Authorization'] || h['authorization']);
                          if (auth && window.$JS_BRIDGE_NAME) window.$JS_BRIDGE_NAME.onCandidate(String(auth));
                        }
                      } catch (e) {}
                      return origFetch.apply(this, arguments);
                    };
                  }
                  var origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
                  XMLHttpRequest.prototype.setRequestHeader = function(name, value) {
                    try {
                      if (name && name.toLowerCase() === 'authorization' && value && window.$JS_BRIDGE_NAME) {
                        window.$JS_BRIDGE_NAME.onCandidate(String(value));
                      }
                    } catch (e) {}
                    return origSetHeader.apply(this, arguments);
                  };
                }
                var storages = [window.localStorage, window.sessionStorage];
                for (var s = 0; s < storages.length; s++) {
                  var st = storages[s];
                  if (!st) continue;
                  for (var i = 0; i < st.length; i++) {
                    var k = st.key(i);
                    var v = st.getItem(k);
                    if (v && v.indexOf('eyJ') !== -1 && window.$JS_BRIDGE_NAME) {
                      window.$JS_BRIDGE_NAME.onCandidate(String(v));
                    }
                  }
                }
                if (document.cookie && document.cookie.indexOf('eyJ') !== -1 && window.$JS_BRIDGE_NAME) {
                  window.$JS_BRIDGE_NAME.onCandidate(String(document.cookie));
                }
              } catch (e) {}
            })();
        """.trimIndent()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTeletalkLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeUtils.setup(this, binding.topLoginBar, binding.root)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnScanToken.setOnClickListener {
            injectAndScanTokens(showNotFoundFeedback = true)
        }

        // Clear any expired cookie/storage session so user gets a genuinely fresh token
        val currentStatus = JwtUtils.inspectToken(AppPreferences.getToken(this))
        if (currentStatus.isExpired) {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }

        val webView = binding.webViewLogin
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            useWideViewPort = true
            loadWithOverviewMode = true
            // Remove WebView "; wv" token so standard login providers load cleanly
            userAgentString = userAgentString.replace("; wv", "")
        }

        webView.addJavascriptInterface(TokenJsBridge(), JS_BRIDGE_NAME)
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress >= 100) {
                    binding.progressWeb.visibility = View.GONE
                } else {
                    binding.progressWeb.visibility = View.VISIBLE
                    binding.progressWeb.progress = newProgress
                }
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean = false

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectAndScanTokens()
            }
        }

        webView.loadUrl(LOGIN_URL)
        handler.postDelayed(pollRunnable, 1500L)
    }

    private fun injectAndScanTokens(showNotFoundFeedback: Boolean = false) {
        if (captured) return
        binding.webViewLogin.evaluateJavascript(CAPTURE_JS) {
            if (showNotFoundFeedback && !captured) {
                Toast.makeText(
                    this,
                    "No fresh token found yet. Sign in first, then tap Grab Token.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private inner class TokenJsBridge {
        @JavascriptInterface
        fun onCandidate(raw: String) {
            if (captured) return
            val jwt = JwtUtils.extractJwtToken(raw) ?: return
            val status = JwtUtils.inspectToken(jwt)
            if (!status.isValidFormat || status.isExpired) return

            captured = true
            runOnUiThread {
                AppPreferences.saveToken(this@TeletalkLoginActivity, jwt)
                Toast.makeText(
                    this@TeletalkLoginActivity,
                    "Token updated (${status.formatSummary()})",
                    Toast.LENGTH_LONG
                ).show()
                setResult(RESULT_OK, Intent())
                finish()
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        binding.webViewLogin.destroy()
        super.onDestroy()
    }
}
