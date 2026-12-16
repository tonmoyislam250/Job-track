package com.example.jobwidget.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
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
        private const val EXTRA_INITIAL_URL = "extra_initial_url"
        private const val EXTRA_ALLOW_DIRECT_PDF = "extra_allow_direct_pdf"

        fun createIntent(
            context: Context,
            url: String = PORTAL_URL,
            allowDirectPdfInWebView: Boolean = false
        ): Intent {
            return Intent(context, BscsPortalActivity::class.java).apply {
                putExtra(EXTRA_INITIAL_URL, url)
                putExtra(EXTRA_ALLOW_DIRECT_PDF, allowDirectPdfInWebView)
            }
        }

        private val EXTRACT_DOM_JS = """
            (function() {
              try {
                var results = [];
                var seen = {};
                function absUrl(doc, raw) {
                  if (!raw) return '';
                  raw = String(raw).trim();
                  if (!raw || raw === '#' || raw.toLowerCase().indexOf('javascript:') === 0) return '';
                  try { return new URL(raw, doc.baseURI || window.location.href).href; } catch (e) { return raw; }
                }
                function urlFromAttr(doc, str) {
                  if (!str) return '';
                  var m = String(str).match(/['"]([^'"]*(?:\.pdf|\.php|\?[^'"]+|circular|adv|notice|job|apply)[^'"]*)['"]/i);
                  return m ? absUrl(doc, m[1]) : '';
                }
                function isUiNoise(t) {
                  return /^(apply|apply online|view|pdf|download|details|click here|register|login|open|sl\.?|no\.?|action|circular)$/i.test(t)
                    || /^\d+$/.test(t)
                    || /^\d{1,2}[-/\s][A-Za-z0-9]{2,9}[-/\s,]+\d{2,4}$/.test(t);
                }
                function looksLikeRequirement(t) {
                  return /bachelor|master'?s|honours|honors|\bcgpa\b|\bgpa\b|division|class\s+degree|university|equivalent\s+degree|minimum\s+qualification|academic|at\s+least\s+two\s+first|passed\s+in/i.test(t)
                    || t.length > 140;
                }
                function detectTableColumns(table) {
                  var cols = { post: -1, org: -1, req: -1, date: -1 };
                  var firstRows = table.querySelectorAll('tr');
                  for (var r = 0; r < firstRows.length && r < 2; r++) {
                    var hr = firstRows[r];
                    if (hr.closest('table') !== table) continue;
                    var cells = hr.querySelectorAll('th, td');
                    var hasTh = hr.querySelectorAll('th').length > 0;
                    var joined = (hr.innerText || '').toLowerCase();
                    if (!hasTh && !/post|designation|qualif|last\s*date|deadline|title/.test(joined)) continue;
                    for (var c = 0; c < cells.length; c++) {
                      var h = (cells[c].innerText || '').replace(/\s+/g, ' ').trim().toLowerCase();
                      if (!h) continue;
                      if (cols.post < 0 && /post|designation|job\s*title|name\s*of|position|title|পদ/.test(h)) {
                        cols.post = c;
                      } else if (cols.org < 0 && /bank|organization|institution|company|dept|প্রতিষ্ঠান/.test(h)) {
                        cols.org = c;
                      } else if (cols.req < 0 && /educat|qualif|eligib|require|যোগ্যতা|শিক্ষা/.test(h)) {
                        cols.req = c;
                      } else if (cols.date < 0 && /last\s*date|deadline|closing|end\s*date|তারিখ/.test(h)) {
                        cols.date = c;
                      }
                    }
                    if (cols.post >= 0 || cols.req >= 0 || cols.date >= 0) break;
                  }
                  return cols;
                }
                function collectFromDoc(doc) {
                  if (!doc || !doc.body) return;
                  var tables = doc.querySelectorAll('table');
                  for (var tIdx = 0; tIdx < tables.length; tIdx++) {
                    var table = tables[tIdx];
                    var cols = detectTableColumns(table);
                    var rows = table.querySelectorAll('tr');
                    for (var r = 0; r < rows.length; r++) {
                      var row = rows[r];
                      if (row.closest('table') !== table) continue;
                      if (row.querySelector('table')) continue;
                      var thCount = row.querySelectorAll('th').length;
                      var tdList = row.querySelectorAll('td');
                      if (thCount > 0 && tdList.length === 0) continue;
                      if (tdList.length === 0) continue;
                      var rowText = (row.innerText || '').replace(/\s+/g, ' ').trim();
                      if (!rowText || rowText.length < 8) continue;
                      if (/what code is in the image|support id|human visitor/i.test(rowText)) continue;

                      var pdfUrl = '';
                      var detailUrl = '';
                      var hasAction = false;
                      var linkTitle = '';

                      var clickables = row.querySelectorAll('a, button, input[type="button"], input[type="submit"]');
                      for (var k = 0; k < clickables.length; k++) {
                        var el = clickables[k];
                        hasAction = true;
                        var rawHref = el.getAttribute('href') || '';
                        var hUrl = absUrl(doc, rawHref);
                        var onClickUrl = urlFromAttr(doc, el.getAttribute('onclick') || rawHref);
                        var candidate = hUrl || onClickUrl;
                        if (candidate) {
                          if (candidate.toLowerCase().indexOf('.pdf') !== -1 || /circular|adv/i.test(candidate)) {
                            if (!pdfUrl) pdfUrl = candidate;
                          } else if (!detailUrl) {
                            detailUrl = candidate;
                          }
                        }
                        var elText = (el.innerText || el.value || '').replace(/\s+/g, ' ').trim();
                        if (!linkTitle && elText.length >= 4 && !isUiNoise(elText) && !looksLikeRequirement(elText)) {
                          linkTitle = elText;
                        }
                      }

                      var forms = row.querySelectorAll('form[action]');
                      for (var f = 0; f < forms.length; f++) {
                        hasAction = true;
                        var fUrl = absUrl(doc, forms[f].getAttribute('action'));
                        if (fUrl && !detailUrl) detailUrl = fUrl;
                      }

                      var reqText = '';
                      if (cols.req >= 0 && cols.req < tdList.length) {
                        reqText = (tdList[cols.req].innerText || '').replace(/\s+/g, ' ').trim();
                      }

                      var postTitle = '';
                      if (cols.post >= 0 && cols.post < tdList.length) {
                        var rawPostCell = (tdList[cols.post].innerText || '').trim();
                        var postLines = rawPostCell.split(/\n+/).map(function(x){ return x.replace(/\s+/g, ' ').trim(); }).filter(function(x){ return x.length >= 4 && !isUiNoise(x); });
                        var firstLine = postLines[0] || '';
                        var cleanPost = rawPostCell.replace(/\s+/g, ' ').trim();
                        var candidatePost = (firstLine && (postLines.length > 1 || looksLikeRequirement(cleanPost))) ? firstLine : cleanPost;
                        if (candidatePost && !isUiNoise(candidatePost) && !looksLikeRequirement(candidatePost)) {
                          postTitle = candidatePost;
                        }
                      }
                      if (postTitle && cols.org >= 0 && cols.org < tdList.length) {
                        var orgTxt = (tdList[cols.org].innerText || '').replace(/\s+/g, ' ').trim();
                        if (orgTxt && !isUiNoise(orgTxt) && postTitle.toLowerCase().indexOf(orgTxt.toLowerCase()) === -1) {
                          postTitle = postTitle + ' of ' + orgTxt;
                        }
                      }

                      if (!postTitle) {
                        var fallbackTitle = '';
                        for (var c = 0; c < tdList.length; c++) {
                          if (c === cols.req || c === cols.date) continue;
                          var ct = (tdList[c].innerText || '').replace(/\s+/g, ' ').trim();
                          if (!ct || isUiNoise(ct) || ct.length < 4) continue;
                          if (looksLikeRequirement(ct)) {
                            if (!reqText) reqText = ct;
                            continue;
                          }
                          if (!fallbackTitle) fallbackTitle = ct;
                        }
                        postTitle = fallbackTitle || linkTitle;
                      }

                      var dateSource = (cols.date >= 0 && cols.date < tdList.length)
                        ? (tdList[cols.date].innerText || '').replace(/\s+/g, ' ').trim()
                        : rowText;
                      var hasDate = /\d{1,2}[-/\s][A-Za-z0-9]{2,9}[-/\s,]+\d{4}/.test(dateSource) ||
                        /\d{1,2}[-/\s][A-Za-z0-9]{2,9}[-/\s,]+\d{4}/.test(rowText);

                      if (postTitle && (pdfUrl || detailUrl || hasAction || hasDate)) {
                        var key = pdfUrl || detailUrl || postTitle;
                        if (!seen[key]) {
                          seen[key] = true;
                          results.push({
                            title: postTitle,
                            rowText: dateSource || rowText,
                            requirements: reqText,
                            pdfUrl: pdfUrl,
                            detailUrl: detailUrl
                          });
                        }
                      }
                    }
                  }

                  if (results.length === 0) {
                    var blocks = doc.querySelectorAll('li, .card, .panel, .list-group-item, .job-item, .row, p, div');
                    for (var b = 0; b < blocks.length; b++) {
                      var blk = blocks[b];
                      if (blk.children && blk.children.length > 8) continue;
                      var bText = (blk.innerText || '').replace(/\s+/g, ' ').trim();
                      if (!bText || bText.length < 15 || bText.length > 450) continue;
                      if (/captcha|what code is in the image|support id|home\s+apply/i.test(bText)) continue;
                      var bLinks = blk.querySelectorAll('a[href], a[onclick], button[onclick]');
                      var bPdf = '', bDet = '';
                      for (var bl = 0; bl < bLinks.length; bl++) {
                        var u = absUrl(doc, bLinks[bl].getAttribute('href')) || urlFromAttr(doc, bLinks[bl].getAttribute('onclick') || bLinks[bl].getAttribute('href'));
                        if (!u) continue;
                        if (u.toLowerCase().indexOf('.pdf') !== -1) bPdf = u;
                        else if (!bDet) bDet = u;
                      }
                      var looksLikeJob = bPdf || /apply|officer|director|bank|bscs|circular|post|last date|deadline/i.test(bText);
                      if (looksLikeJob && (bPdf || bDet || bLinks.length > 0)) {
                        var lines = (blk.innerText || '').split(/\n+/).map(function(x){ return x.trim(); }).filter(function(x){ return x.length >= 4 && !isUiNoise(x) && !looksLikeRequirement(x); });
                        var bTitle = lines[0] || bText.slice(0, 100);
                        var bKey = bPdf || bDet || bTitle;
                        if (!seen[bKey]) {
                          seen[bKey] = true;
                          results.push({ title: bTitle, rowText: bText, requirements: '', pdfUrl: bPdf, detailUrl: bDet });
                        }
                      }
                    }
                  }
                }

                collectFromDoc(document);
                var frames = document.querySelectorAll('iframe, frame');
                for (var i = 0; i < frames.length; i++) {
                  try { collectFromDoc(frames[i].contentDocument || frames[i].contentWindow.document); } catch (e) {}
                }
                return JSON.stringify(results);
              } catch (e) {
                return '[]';
              }
            })();
        """.trimIndent()

        private val DATE_REGEX = Regex(
            """(\d{4}-\d{1,2}-\d{1,2}|\d{1,2}[-/\s](?:\d{1,2}|[A-Za-z]{3,9})[-/\s,]+\d{4}|[A-Za-z]{3,9}\s+\d{1,2},?\s+\d{4})"""
        )
        private val FORMATTERS = listOf(
            DateTimeFormatter.ofPattern("yyyy-M-d", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d-M-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("MMM d yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("MMMM d yyyy", Locale.ENGLISH)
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
                val requirements = obj.optString("requirements", "").trim().takeIf { it.isNotEmpty() }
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
                    metaSubtitle = "BB eRecruitment (BSCS)",
                    requirementsText = requirements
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

        internal fun extractDateIso(text: String): String? {
            val m = DATE_REGEX.findAll(text).lastOrNull() ?: return null
            val raw = m.value.trim()
            val normalized = raw
                .replace(",", " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            val candidates = listOf(
                normalized.replace("/", "-"),
                normalized.replace("-", " ").replace("/", " ")
            )
            for (cand in candidates) {
                for (fmt in FORMATTERS) {
                    try {
                        return LocalDate.parse(cand, fmt).toString()
                    } catch (_: Exception) {
                    }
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

        val initialUrl = intent.getStringExtra(EXTRA_INITIAL_URL)?.takeIf { it.isNotBlank() } ?: PORTAL_URL
        val allowDirectPdf = intent.getBooleanExtra(EXTRA_ALLOW_DIRECT_PDF, false)

        binding.webViewBscs.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString().orEmpty()
                if (!allowDirectPdf && url.lowercase(Locale.ENGLISH).contains(".pdf")) {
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

        binding.webViewBscs.loadUrl(initialUrl)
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
