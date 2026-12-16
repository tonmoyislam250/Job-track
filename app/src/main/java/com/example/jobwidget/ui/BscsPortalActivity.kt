package com.example.jobwidget.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.GovtSource
import com.example.jobwidget.data.JobPost
import com.example.jobwidget.data.JobSector
import com.example.jobwidget.databinding.ActivityBscsPortalBinding
import com.example.jobwidget.widget.JobDeadlineWidgetProvider
import org.json.JSONArray
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

class BscsPortalActivity : AppCompatActivity() {

    private lateinit var binding: ActivityBscsPortalBinding

    companion object {
        const val PORTAL_URL = "https://erecruitment.bb.org.bd/onlineapp/joblist.php"

        private val EXTRACT_DOM_JS = """
            (function() {
              try {
                var results = [];
                var seen = {};
                var rows = document.querySelectorAll('table tr');
                for (var r = 0; r < rows.length; r++) {
                  var row = rows[r];
                  var rowText = (row.innerText || '').replace(/\s+/g, ' ').trim();
                  if (!rowText || rowText.length < 6) continue;
                  var links = row.querySelectorAll('a[href]');
                  var pdfUrl = '';
                  var detailUrl = '';
                  var title = '';
                  for (var l = 0; l < links.length; l++) {
                    var href = links[l].href || '';
                    var text = (links[l].innerText || '').replace(/\s+/g, ' ').trim();
                    if (!href || href.indexOf('javascript:') === 0) continue;
                    if (href.toLowerCase().indexOf('.pdf') !== -1) {
                      pdfUrl = href;
                    } else if (!detailUrl) {
                      detailUrl = href;
                    }
                    if (!title && text.length >= 4 && !/^(apply|view|pdf|download|details)$/i.test(text)) {
                      title = text;
                    }
                  }
                  if (!title) {
                    var cells = row.querySelectorAll('td');
                    for (var c = 0; c < cells.length; c++) {
                      var ct = (cells[c].innerText || '').replace(/\s+/g, ' ').trim();
                      if (ct.length > title.length && !/^\d+$/.test(ct)) {
                        title = ct;
                      }
                    }
                  }
                  if (title && (pdfUrl || detailUrl)) {
                    var key = pdfUrl || detailUrl || title;
                    if (!seen[key]) {
                      seen[key] = true;
                      results.push({ title: title, rowText: rowText, pdfUrl: pdfUrl, detailUrl: detailUrl });
                    }
                  }
                }
                return JSON.stringify(results);
              } catch (e) {
                return '[]';
              }
            })();
        """.trimIndent()

        private val DATE_REGEX = Regex("""(\d{1,2})[-/](\d{1,2}|[A-Za-z]{3,9})[-/](\d{4})""")
        private val FORMATTERS = listOf(
            DateTimeFormatter.ofPattern("d-M-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d/M/yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d-MMMM-yyyy", Locale.ENGLISH)
        )

        internal fun parseBscsDomJson(jsonArrayText: String): List<GovtOrg> {
            val cleanJson = unquoteJsJson(jsonArrayText)
            val arr = runCatching { JSONArray(cleanJson) }.getOrNull() ?: return emptyList()
            val out = ArrayList<GovtOrg>()

            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val title = obj.optString("title", "").trim()
                if (title.isBlank()) continue
                val rowText = obj.optString("rowText", "")
                val pdfUrl = obj.optString("pdfUrl", "").trim().takeIf { it.isNotEmpty() }
                val detailUrl = obj.optString("detailUrl", "").trim().takeIf { it.isNotEmpty() } ?: PORTAL_URL
                val deadlineIso = extractDateIso(rowText)

                val key = pdfUrl ?: detailUrl.takeIf { it != PORTAL_URL } ?: title
                val stableId = 100_000_000 + abs(key.hashCode() % 89_000_000)

                val post = JobPost(
                    id = abs(key.hashCode()).coerceAtLeast(1),
                    jobTitle = title,
                    organizationId = stableId,
                    vacancyNotSpecific = true,
                    deadlineDateIso = deadlineIso,
                    advertisementFile = pdfUrl,
                    applicationSite = detailUrl,
                    detailsLoaded = true,
                    metaSubtitle = "BB eRecruitment (BSCS)"
                )

                out.add(
                    GovtOrg(
                        id = stableId,
                        name = title,
                        shortName = "BB BSCS",
                        website = "https://erecruitment.bb.org.bd",
                        posts = listOf(post),
                        deadlineDateIso = deadlineIso,
                        advertisementFile = pdfUrl,
                        applicationSite = detailUrl,
                        sector = JobSector.GOVT,
                        govtSource = GovtSource.BSCS
                    )
                )
            }
            return out
        }

        private fun unquoteJsJson(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2) {
                return trimmed.substring(1, trimmed.length - 1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
            }
            return trimmed
        }

        private fun extractDateIso(text: String): String? {
            val m = DATE_REGEX.findAll(text).lastOrNull() ?: return null
            val candidate = m.value.replace("/", "-")
            for (fmt in FORMATTERS) {
                try {
                    return LocalDate.parse(candidate, fmt).toString()
                } catch (_: Exception) {
                }
            }
            return null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBscsPortalBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeUtils.setup(this, binding.topPortalBar, binding.webViewBscs)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnImportCirculars.setOnClickListener { importLoadedCirculars() }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(binding.webViewBscs, true)

        binding.webViewBscs.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }

        binding.webViewBscs.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progressPortal.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }
        }

        binding.webViewBscs.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString().orEmpty()
                if (url.lowercase(Locale.ENGLISH).contains(".pdf")) {
                    startActivity(
                        PdfViewerActivity.createIntent(
                            context = this@BscsPortalActivity,
                            pdfUrl = url,
                            title = "BB BSCS Circular",
                            orgShortName = "BB_BSCS"
                        )
                    )
                    return true
                }
                return false
            }
        }

        binding.webViewBscs.loadUrl(PORTAL_URL)
    }

    private fun importLoadedCirculars() {
        binding.webViewBscs.evaluateJavascript(EXTRACT_DOM_JS) { rawJson ->
            val parsed = parseBscsDomJson(rawJson ?: "[]")
            if (parsed.isEmpty()) {
                Toast.makeText(
                    this,
                    "No circular rows found yet. Complete verification and wait for joblist to load.",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                AppPreferences.saveGovtSourceOrgs(this, GovtSource.BSCS, parsed)
                JobDeadlineWidgetProvider.notifyDataChanged(this)
                Toast.makeText(
                    this,
                    "Imported ${parsed.size} BB BSCS circular(s).",
                    Toast.LENGTH_SHORT
                ).show()
                setResult(RESULT_OK)
                finish()
            }
        }
    }
}
