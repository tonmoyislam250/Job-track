package com.example.jobwidget

import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.JobRepository
import com.example.jobwidget.databinding.ActivityMainBinding
import com.example.jobwidget.ui.OrgDetailBottomSheet
import com.example.jobwidget.ui.OrgGridAdapter
import com.example.jobwidget.ui.PdfViewerActivity
import com.example.jobwidget.updater.AppUpdateManager
import com.example.jobwidget.updater.ReleaseInfo
import com.example.jobwidget.widget.JobDeadlineWidgetProvider
import com.example.jobwidget.worker.JobSyncWorker
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private enum class FilterMode { ALL, THIS_MONTH, URGENT }

    private lateinit var binding: ActivityMainBinding
    private val repository = JobRepository()
    private lateinit var adapter: OrgGridAdapter

    private var allOrgs: List<GovtOrg> = emptyList()
    private var filterMode: FilterMode = FilterMode.ALL
    private var searchQuery: String = ""
    private var pendingOrgIdToOpen: Int? = null
    private var pendingUpdateRelease: ReleaseInfo? = null

    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val release = pendingUpdateRelease
        if (release != null && AppUpdateManager.canRequestPackageInstalls(this)) {
            pendingUpdateRelease = null
            startUpdateDownload(release)
        } else if (release != null) {
            Toast.makeText(
                this,
                "Allow \"Install unknown apps\" to auto-update.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        AppUpdateManager.cleanupOldApks(this)

        pendingOrgIdToOpen = intent?.getIntExtra(JobDeadlineWidgetProvider.EXTRA_ORG_ID, -1)
            ?.takeIf { it > 0 }

        setupRecyclerView()
        setupControls()

        JobSyncWorker.schedulePeriodic(this)

        allOrgs = repository.getCachedOrgs(this)
        updateUi()
        maybeOpenPendingOrg()

        refreshFromApi()
        checkForAppUpdate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val orgId = intent.getIntExtra(JobDeadlineWidgetProvider.EXTRA_ORG_ID, -1)
        if (orgId > 0) {
            pendingOrgIdToOpen = orgId
            maybeOpenPendingOrg()
        }
    }

    private fun setupRecyclerView() {
        adapter = OrgGridAdapter(
            onOrgClick = { org -> openOrgSheet(org.id) },
            onPdfClick = { org ->
                val pdfUrl = org.circularPdfUrl
                if (pdfUrl != null) {
                    startActivity(
                        PdfViewerActivity.createIntent(
                            context = this,
                            pdfUrl = pdfUrl,
                            title = "Job Circular",
                            orgShortName = org.displayShortName
                        )
                    )
                }
            },
            onOrgLongClick = { org ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("Org name", org.name))
                Toast.makeText(this, "Copied Org name", Toast.LENGTH_SHORT).show()
            }
        )
        binding.rvOrgs.layoutManager = LinearLayoutManager(this)
        binding.rvOrgs.adapter = adapter
    }

    private fun setupControls() {
        binding.swipeRefresh.setColorSchemeResources(R.color.cf_blue_primary, R.color.cf_orange)
        binding.swipeRefresh.setProgressBackgroundColorSchemeResource(R.color.cf_surface)
        binding.swipeRefresh.setOnRefreshListener { refreshFromApi() }

        binding.btnRefresh.setOnClickListener { refreshFromApi() }
        binding.btnTokenSettings.setOnClickListener { showTokenDialog() }
        binding.btnAddWidgetPrimary.setOnClickListener { requestPinWidget() }

        binding.tabAll.setOnClickListener { selectFilter(FilterMode.ALL) }
        binding.tabThisMonth.setOnClickListener { selectFilter(FilterMode.THIS_MONTH) }
        binding.tabUrgent.setOnClickListener { selectFilter(FilterMode.URGENT) }
        updateFilterTabsUi()

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString().orEmpty().trim()
                applyFilters()
            }
        })
    }

    private fun selectFilter(mode: FilterMode) {
        filterMode = mode
        updateFilterTabsUi()
        applyFilters()
    }

    private fun updateFilterTabsUi() {
        styleTab(binding.tabAll, filterMode == FilterMode.ALL)
        styleTab(binding.tabThisMonth, filterMode == FilterMode.THIS_MONTH)
        styleTab(binding.tabUrgent, filterMode == FilterMode.URGENT)
    }

    private fun styleTab(tab: TextView, selected: Boolean) {
        if (selected) {
            tab.setBackgroundResource(R.drawable.bg_cf_pill_neutral)
            tab.setTextColor(ContextCompat.getColor(this, R.color.cf_text_primary))
            tab.setTypeface(null, Typeface.BOLD)
        } else {
            tab.setBackgroundResource(R.drawable.bg_cf_button_outline)
            tab.setTextColor(ContextCompat.getColor(this, R.color.cf_text_secondary))
            tab.setTypeface(null, Typeface.NORMAL)
        }
    }

    private fun refreshFromApi() {
        binding.progressTop.visibility = View.VISIBLE
        binding.tvErrorBanner.visibility = View.GONE
        binding.tvSyncBadge.text = "syncing"

        lifecycleScope.launch {
            val result = repository.syncAllOrgs(this@MainActivity)
            binding.progressTop.visibility = View.GONE
            binding.swipeRefresh.isRefreshing = false

            result.onSuccess { orgs ->
                allOrgs = orgs
                updateUi()
                maybeOpenPendingOrg()
            }.onFailure { err ->
                binding.tvSyncBadge.text = "cached"
                binding.tvErrorBanner.visibility = View.VISIBLE
                binding.tvErrorBanner.text = "Sync failed: ${err.message ?: "Network error"}"
                if (allOrgs.isEmpty()) {
                    binding.tvEmptyState.visibility = View.VISIBLE
                    binding.tvEmptyState.text = "Could not load jobs.\nPull down to retry or check API token."
                }
            }
        }
    }

    private fun updateUi() {
        val monthOrgs = JobRepository.getCurrentMonthOrgs(allOrgs)
        val urgentCount = allOrgs.count {
            val d = DeadlineUtils.daysRemaining(it.deadlineDateIso)
            d != null && d in 0L..5L
        }
        val monthLabel = DeadlineUtils.formatCurrentMonthLabel()

        binding.tvSummaryLine.text = if (allOrgs.isEmpty()) {
            "Loading organizations from Teletalk…"
        } else {
            "Showing ${allOrgs.size} organizations • ${monthOrgs.size} due in $monthLabel • $urgentCount closing ≤5d"
        }

        val lastSyncMs = repository.getLastSyncMs(this)
        binding.tvSyncBadge.text = if (lastSyncMs > 0L) {
            SimpleDateFormat("HH:mm", Locale.ENGLISH).format(Date(lastSyncMs))
        } else {
            "live"
        }

        applyFilters()
    }

    private fun applyFilters() {
        val filtered = allOrgs
            .filter { org ->
                when (filterMode) {
                    FilterMode.ALL -> true
                    FilterMode.THIS_MONTH -> DeadlineUtils.isInCurrentMonth(org.deadlineDateIso)
                    FilterMode.URGENT -> {
                        val d = DeadlineUtils.daysRemaining(org.deadlineDateIso)
                        d != null && d in 0L..5L
                    }
                }
            }
            .filter { org ->
                if (searchQuery.isEmpty()) {
                    true
                } else {
                    val q = searchQuery.lowercase(Locale.ENGLISH)
                    org.name.lowercase(Locale.ENGLISH).contains(q) ||
                        org.displayShortName.lowercase(Locale.ENGLISH).contains(q) ||
                        (org.nameBn?.contains(searchQuery) == true) ||
                        org.posts.any {
                            it.jobTitle.lowercase(Locale.ENGLISH).contains(q) ||
                                (it.jobTitleBn?.contains(searchQuery) == true)
                        }
                }
            }
            .let { list ->
                if (filterMode == FilterMode.THIS_MONTH || filterMode == FilterMode.URGENT) {
                    list.sortedWith(
                        compareBy<GovtOrg>(
                            { DeadlineUtils.parseDeadlineLocalDate(it.deadlineDateIso) },
                            { it.displayShortName }
                        )
                    )
                } else {
                    list
                }
            }

        adapter.submitList(filtered)

        if (filtered.isEmpty()) {
            binding.tvEmptyState.visibility = View.VISIBLE
            binding.tvEmptyState.text = if (allOrgs.isEmpty()) {
                "Fetching organizations from Teletalk…"
            } else {
                "No organizations match the current filter."
            }
        } else {
            binding.tvEmptyState.visibility = View.GONE
        }
    }

    private fun maybeOpenPendingOrg() {
        val targetId = pendingOrgIdToOpen ?: return
        if (allOrgs.any { it.id == targetId }) {
            pendingOrgIdToOpen = null
            openOrgSheet(targetId)
        }
    }

    private fun openOrgSheet(orgId: Int) {
        val existing = supportFragmentManager.findFragmentByTag("OrgDetailBottomSheet")
        if (existing != null) return

        val sheet = OrgDetailBottomSheet.newInstance(orgId)
        sheet.onOrgUpdated = { updated ->
            allOrgs = allOrgs.map { if (it.id == updated.id) updated else it }
        }
        sheet.show(supportFragmentManager, "OrgDetailBottomSheet")
    }

    private fun showTokenDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_token_settings, null)
        val etToken = dialogView.findViewById<EditText>(R.id.etBearerToken)
        etToken.setText(AppPreferences.getToken(this))

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("Save & Sync") { _, _ ->
                AppPreferences.saveToken(this, etToken.text.toString())
                refreshFromApi()
            }
            .setNeutralButton("Reset Default") { _, _ ->
                AppPreferences.resetDefaultToken(this)
                refreshFromApi()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun requestPinWidget() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val appWidgetManager = getSystemService(AppWidgetManager::class.java)
            val provider = ComponentName(this, JobDeadlineWidgetProvider::class.java)
            if (appWidgetManager != null && appWidgetManager.isRequestPinAppWidgetSupported) {
                val requested = appWidgetManager.requestPinAppWidget(provider, null, null)
                if (requested) return
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Add Current-Month Widget")
            .setMessage("Long-press your home screen → Widgets → select \"${getString(R.string.app_name)}\" → drag \"${getString(R.string.widget_name)}\" onto your home screen.")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun checkForAppUpdate() {
        lifecycleScope.launch {
            val release = AppUpdateManager.checkForUpdate(this@MainActivity) ?: return@launch
            if (isFinishing || isDestroyed) return@launch
            showUpdateDialog(release)
        }
    }

    private fun showUpdateDialog(release: ReleaseInfo) {
        val currentVer = AppUpdateManager.getCurrentVersionName(this)
        val notes = release.notes.takeIf { it.isNotBlank() }?.let { "\n\n$it" }.orEmpty()
        AlertDialog.Builder(this)
            .setTitle("Update Available (${release.tagName})")
            .setMessage("Current version: v$currentVer\nLatest version: ${release.tagName}$notes")
            .setPositiveButton("Update Now") { _, _ ->
                if (AppUpdateManager.canRequestPackageInstalls(this)) {
                    startUpdateDownload(release)
                } else {
                    pendingUpdateRelease = release
                    installPermissionLauncher.launch(
                        AppUpdateManager.buildInstallPermissionIntent(this)
                    )
                }
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun startUpdateDownload(release: ReleaseInfo) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val statusText = TextView(this).apply {
            text = "Downloading ${release.tagName}… 0%"
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.cf_text_primary))
            textSize = 14f
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = 0
            val topMargin = (12 * resources.displayMetrics.density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                this.topMargin = topMargin
            }
        }
        container.addView(statusText)
        container.addView(progressBar)

        val progressDialog = AlertDialog.Builder(this)
            .setTitle("Updating App")
            .setView(container)
            .setCancelable(false)
            .create()
        progressDialog.show()

        lifecycleScope.launch {
            val result = AppUpdateManager.downloadAndInstallUpdate(
                context = this@MainActivity,
                release = release,
                onProgress = { pct ->
                    progressBar.progress = pct
                    statusText.text = "Downloading ${release.tagName}… $pct%"
                }
            )
            if (!isFinishing && !isDestroyed) {
                progressDialog.dismiss()
            }
            result.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "Update failed: ${err.message ?: "Download error"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
