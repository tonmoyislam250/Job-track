package com.example.jobwidget

import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.animation.DecelerateInterpolator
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
import com.example.jobwidget.data.BdjobsIndustries
import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.GovtSource
import com.example.jobwidget.data.JobRepository
import com.example.jobwidget.data.JobSector
import com.example.jobwidget.data.JwtUtils
import com.example.jobwidget.databinding.ActivityMainBinding
import com.example.jobwidget.ui.BscsPortalActivity
import com.example.jobwidget.ui.EdgeToEdgeUtils
import com.example.jobwidget.ui.OrgDetailBottomSheet
import com.example.jobwidget.ui.OrgGridAdapter
import com.example.jobwidget.ui.PdfViewerActivity
import com.example.jobwidget.ui.TeletalkLoginActivity
import com.example.jobwidget.updater.AppUpdateManager
import com.example.jobwidget.updater.ReleaseInfo
import com.example.jobwidget.updater.UpdateCheckResult
import com.example.jobwidget.widget.JobDeadlineWidgetProvider
import com.example.jobwidget.worker.JobSyncWorker
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private enum class FilterMode { ALL, THIS_MONTH, URGENT }
    private enum class NavTab { JOBS, SETTINGS }
    private enum class GovtSourceFilter(val label: String) {
        TELETALK("Teletalk AllJobs"),
        BPSC("BPSC"),
        BSCS("BB eRecruitment (BSCS)"),
        ALL("All Govt Portals")
    }

    private lateinit var binding: ActivityMainBinding
    private val repository = JobRepository()
    private lateinit var adapter: OrgGridAdapter

    private var allOrgs: List<GovtOrg> = emptyList()
    private var filterMode: FilterMode = FilterMode.ALL
    private var currentNavTab: NavTab = NavTab.JOBS
    private var currentSector: JobSector = JobSector.GOVT
    private var govtSourceFilter: GovtSourceFilter = GovtSourceFilter.TELETALK
    private var currentIndustryId: Int = BdjobsIndustries.DEFAULT_INDUSTRY_ID
    private var searchQuery: String = ""
    private var pendingOrgIdToOpen: Int? = null
    private var pendingUpdateRelease: ReleaseInfo? = null

    companion object {
        private const val STATE_NAV_TAB = "state_nav_tab"
        private const val STATE_SECTOR = "state_sector"
    }

    private val bscsPortalLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && currentSector == JobSector.GOVT) {
            allOrgs = repository.getCachedOrgs(this, JobSector.GOVT)
            updateUi()
            animateListTransition()
        }
    }

    private val tokenLoginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        updateTokenStatusUi()
        if (result.resultCode == RESULT_OK) {
            refreshFromApi()
        }
    }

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
        EdgeToEdgeUtils.setup(this, binding.topHeaderBar, binding.bottomNavBar)

        AppUpdateManager.cleanupOldApks(this)
        currentIndustryId = AppPreferences.getPrivateIndustryId(this)
        govtSourceFilter = runCatching {
            GovtSourceFilter.valueOf(AppPreferences.getGovtSourceFilter(this))
        }.getOrDefault(GovtSourceFilter.TELETALK)

        currentNavTab = if (savedInstanceState?.getString(STATE_NAV_TAB) == NavTab.SETTINGS.name) {
            NavTab.SETTINGS
        } else {
            NavTab.JOBS
        }
        currentSector = if (savedInstanceState?.getString(STATE_SECTOR) == JobSector.PRIVATE.name) {
            JobSector.PRIVATE
        } else {
            JobSector.GOVT
        }

        pendingOrgIdToOpen = intent?.getIntExtra(JobDeadlineWidgetProvider.EXTRA_ORG_ID, 0)
            ?.takeIf { it != 0 }
        val launchSector = intent?.getStringExtra(JobDeadlineWidgetProvider.EXTRA_SECTOR)?.let {
            runCatching { JobSector.valueOf(it) }.getOrNull()
        }
        if (launchSector != null) {
            currentSector = launchSector
            currentNavTab = NavTab.JOBS
        } else if (pendingOrgIdToOpen != null) {
            currentSector = if (pendingOrgIdToOpen!! < 0) JobSector.PRIVATE else JobSector.GOVT
            currentNavTab = NavTab.JOBS
        }

        setupRecyclerView()
        setupControls()
        selectNavTab(currentNavTab)
        updateSectorButtonsUi()

        JobSyncWorker.schedulePeriodic(this)

        allOrgs = repository.getCachedOrgs(this, currentSector)
        updateUi()
        maybeOpenPendingOrg()

        refreshFromApi(userInitiated = false)
        if (savedInstanceState == null) {
            checkForAppUpdate(manual = false)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_NAV_TAB, currentNavTab.name)
        outState.putString(STATE_SECTOR, currentSector.name)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val launchSector = intent.getStringExtra(JobDeadlineWidgetProvider.EXTRA_SECTOR)?.let {
            runCatching { JobSector.valueOf(it) }.getOrNull()
        }
        val orgId = intent.getIntExtra(JobDeadlineWidgetProvider.EXTRA_ORG_ID, 0)
        if (launchSector != null && launchSector != currentSector) {
            selectSector(launchSector)
        }
        if (orgId != 0) {
            if (launchSector == null) {
                val inferredSector = if (orgId < 0) JobSector.PRIVATE else JobSector.GOVT
                if (inferredSector != currentSector) {
                    selectSector(inferredSector)
                }
            }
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
        binding.btnThemeToggle.setOnClickListener { toggleLightDarkTheme() }
        binding.btnSectorGovt.setOnClickListener { selectSector(JobSector.GOVT) }
        binding.btnSectorPrivate.setOnClickListener { selectSector(JobSector.PRIVATE) }

        binding.navJobs.setOnClickListener { selectNavTab(NavTab.JOBS) }
        binding.navSettings.setOnClickListener { selectNavTab(NavTab.SETTINGS) }

        binding.btnThemeSystem.setOnClickListener { setThemePreference(AppPreferences.THEME_SYSTEM) }
        binding.btnThemeLight.setOnClickListener { setThemePreference(AppPreferences.THEME_LIGHT) }
        binding.btnThemeDark.setOnClickListener { setThemePreference(AppPreferences.THEME_DARK) }
        binding.btnCheckUpdates.setOnClickListener { checkForAppUpdate(manual = true) }
        binding.btnAddWidgetSettings.setOnClickListener { requestPinWidget() }
        binding.btnGenerateToken.setOnClickListener { launchTokenGenerator() }
        binding.btnTokenSettings.setOnClickListener { showTokenDialog() }
        binding.tvTokenBanner.setOnClickListener { showTokenDialog() }

        val versionName = AppUpdateManager.getCurrentVersionName(this)
        val versionCode = AppUpdateManager.getCurrentVersionCode(this)
        binding.tvAppVersionInfo.text = "Installed: v$versionName (build $versionCode)"

        updateThemeControlsUi()
        updateTokenStatusUi()

        binding.tabAll.setOnClickListener { selectFilter(FilterMode.ALL) }
        binding.tabThisMonth.setOnClickListener { selectFilter(FilterMode.THIS_MONTH) }
        binding.tabUrgent.setOnClickListener { selectFilter(FilterMode.URGENT) }
        binding.btnGovtSource.setOnClickListener { showGovtSourcePickerDialog() }
        binding.tvBscsPortalBanner.setOnClickListener { launchBscsPortal() }
        binding.btnPrivateIndustry.setOnClickListener { showIndustryPickerDialog() }
        binding.btnClearSearch.setOnClickListener { binding.etSearch.setText("") }
        updateFilterTabsUi()
        updateGovtSourceUi()

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val raw = s?.toString().orEmpty()
                binding.btnClearSearch.visibility = if (raw.isEmpty()) View.GONE else View.VISIBLE
                searchQuery = raw.trim()
                applyFilters()
            }
        })
    }

    private fun selectNavTab(tab: NavTab) {
        currentNavTab = tab
        val isJobs = tab == NavTab.JOBS
        binding.layoutJobsPage.visibility = if (isJobs) View.VISIBLE else View.GONE
        binding.layoutSettingsPage.visibility = if (isJobs) View.GONE else View.VISIBLE
        binding.btnRefresh.visibility = if (isJobs) View.VISIBLE else View.GONE

        val activeColor = ContextCompat.getColor(this, R.color.cf_blue)
        val inactiveColor = ContextCompat.getColor(this, R.color.cf_text_muted)

        binding.ivNavJobs.setColorFilter(if (isJobs) activeColor else inactiveColor)
        binding.tvNavJobs.setTextColor(if (isJobs) activeColor else inactiveColor)
        binding.tvNavJobs.setTypeface(null, if (isJobs) Typeface.BOLD else Typeface.NORMAL)

        binding.ivNavSettings.setColorFilter(if (!isJobs) activeColor else inactiveColor)
        binding.tvNavSettings.setTextColor(if (!isJobs) activeColor else inactiveColor)
        binding.tvNavSettings.setTypeface(null, if (!isJobs) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun isNightModeActive(): Boolean {
        val nightMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return nightMask == Configuration.UI_MODE_NIGHT_YES
    }

    private fun toggleLightDarkTheme() {
        val nextMode = if (isNightModeActive()) {
            AppPreferences.THEME_LIGHT
        } else {
            AppPreferences.THEME_DARK
        }
        setThemePreference(nextMode)
    }

    private fun setThemePreference(mode: String) {
        AppPreferences.setThemeMode(this, mode)
        updateThemeControlsUi()
    }

    private fun updateThemeControlsUi() {
        binding.btnThemeToggle.setImageResource(
            if (isNightModeActive()) R.drawable.ic_theme_light else R.drawable.ic_theme_dark
        )
        val savedMode = AppPreferences.getThemeMode(this)
        styleTab(binding.btnThemeSystem, savedMode == AppPreferences.THEME_SYSTEM)
        styleTab(binding.btnThemeLight, savedMode == AppPreferences.THEME_LIGHT)
        styleTab(binding.btnThemeDark, savedMode == AppPreferences.THEME_DARK)
    }

    private fun selectFilter(mode: FilterMode) {
        if (filterMode == mode) return
        filterMode = mode
        updateFilterTabsUi()
        applyFilters()
        binding.rvOrgs.scrollToPosition(0)
        animateListTransition()
    }

    private fun animateListTransition() {
        binding.rvOrgs.animate().cancel()
        val shift = 10f * resources.displayMetrics.density
        binding.rvOrgs.alpha = 0f
        binding.rvOrgs.translationY = shift
        binding.rvOrgs.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator())
            .start()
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

    private fun selectSector(sector: JobSector) {
        if (currentSector == sector) return
        currentSector = sector
        updateSectorButtonsUi()
        updateTokenStatusUi()
        if (currentNavTab != NavTab.JOBS) {
            selectNavTab(NavTab.JOBS)
        }
        binding.tvErrorBanner.visibility = View.GONE
        allOrgs = repository.getCachedOrgs(this, currentSector)
        updateUi()
        binding.rvOrgs.scrollToPosition(0)
        animateListTransition()
        if (allOrgs.isEmpty()) {
            refreshFromApi()
        }
    }

    private fun updateSectorButtonsUi() {
        val isGovt = currentSector == JobSector.GOVT
        styleSectorPill(binding.btnSectorGovt, isGovt)
        styleSectorPill(binding.btnSectorPrivate, !isGovt)
        binding.btnGovtSource.visibility = if (isGovt) View.VISIBLE else View.GONE
        binding.btnPrivateIndustry.visibility = if (isGovt) View.GONE else View.VISIBLE
        binding.tvPrivateIndustryLabel.text =
            "Industry: ${BdjobsIndustries.findById(currentIndustryId).name}"
        updateGovtSourceUi()
        binding.etSearch.hint = if (isGovt) {
            getString(R.string.search_hint)
        } else {
            "Search private company, role, or location…"
        }
    }

    private fun showGovtSourcePickerDialog() {
        val sources = GovtSourceFilter.entries.toTypedArray()
        val labels = sources.map { it.label }.toTypedArray()
        val checkedIndex = sources.indexOf(govtSourceFilter).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Select Govt Job Portal")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val chosen = sources[which]
                dialog.dismiss()
                selectGovtSource(chosen)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun selectGovtSource(source: GovtSourceFilter) {
        if (govtSourceFilter == source) return
        govtSourceFilter = source
        AppPreferences.setGovtSourceFilter(this, source.name)
        updateGovtSourceUi()
        updateTokenStatusUi()
        binding.tvErrorBanner.visibility = View.GONE
        updateUi()
        binding.rvOrgs.scrollToPosition(0)
        animateListTransition()

        val needsAutoSync = when (source) {
            GovtSourceFilter.TELETALK -> allOrgs.none { it.govtSource == GovtSource.TELETALK }
            GovtSourceFilter.BPSC -> allOrgs.none { it.govtSource == GovtSource.BPSC }
            GovtSourceFilter.ALL -> allOrgs.isEmpty()
            GovtSourceFilter.BSCS -> false
        }
        if (needsAutoSync) {
            refreshFromApi(userInitiated = false)
        }
    }

    private fun updateGovtSourceUi() {
        val isGovt = currentSector == JobSector.GOVT
        binding.tvGovtSourceLabel.text = "Portal: ${govtSourceFilter.label}"

        val showBscsBanner = isGovt && govtSourceFilter == GovtSourceFilter.BSCS
        binding.tvBscsPortalBanner.visibility = if (showBscsBanner) View.VISIBLE else View.GONE
        if (showBscsBanner) {
            val hasBscs = allOrgs.any { it.govtSource == GovtSource.BSCS }
            binding.tvBscsPortalBanner.text = if (hasBscs) {
                "Showing imported BB BSCS circulars — Tap to open portal & refresh after CAPTCHA verification"
            } else {
                "BB eRecruitment (BSCS) requires image CAPTCHA verification — Tap to open portal & import circulars"
            }
        }
    }

    private fun launchBscsPortal() {
        bscsPortalLauncher.launch(Intent(this, BscsPortalActivity::class.java))
    }

    private fun showIndustryPickerDialog() {
        val industries = BdjobsIndustries.ALL
        val labels = industries.map { it.name }.toTypedArray()
        val checkedIndex = industries.indexOfFirst { it.id == currentIndustryId }.coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Select Private Industry")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val chosen = industries[which]
                dialog.dismiss()
                if (chosen.id != currentIndustryId) {
                    currentIndustryId = chosen.id
                    AppPreferences.setPrivateIndustryId(this, currentIndustryId)
                    updateSectorButtonsUi()
                    binding.tvErrorBanner.visibility = View.GONE
                    allOrgs = repository.getCachedOrgs(this, JobSector.PRIVATE)
                    updateUi()
                    binding.rvOrgs.scrollToPosition(0)
                    animateListTransition()
                    JobDeadlineWidgetProvider.notifyDataChanged(this)
                    if (allOrgs.isEmpty()) {
                        refreshFromApi()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun styleSectorPill(button: TextView, selected: Boolean) {
        if (selected) {
            button.setBackgroundResource(R.drawable.bg_cf_button_blue)
            button.setTextColor(ContextCompat.getColor(this, R.color.white))
            button.setTypeface(null, Typeface.BOLD)
        } else {
            button.background = null
            button.setTextColor(ContextCompat.getColor(this, R.color.cf_text_secondary))
            button.setTypeface(null, Typeface.NORMAL)
        }
    }

    private fun refreshFromApi(userInitiated: Boolean = true) {
        val targetSector = currentSector
        val targetIndustryId = currentIndustryId
        val targetGovtSource = govtSourceFilter

        if (targetSector == JobSector.GOVT && targetGovtSource == GovtSourceFilter.BSCS) {
            binding.swipeRefresh.isRefreshing = false
            if (userInitiated) {
                launchBscsPortal()
            }
            return
        }

        binding.progressTop.visibility = View.VISIBLE
        binding.tvErrorBanner.visibility = View.GONE

        lifecycleScope.launch {
            val result = if (targetSector == JobSector.PRIVATE) {
                repository.syncPrivateCompanies(this@MainActivity, targetIndustryId)
            } else {
                when (targetGovtSource) {
                    GovtSourceFilter.TELETALK -> repository.syncAllOrgs(this@MainActivity)
                    GovtSourceFilter.BPSC -> {
                        repository.syncBpscCirculars(this@MainActivity).map {
                            repository.getCachedOrgs(this@MainActivity, JobSector.GOVT)
                        }
                    }
                    GovtSourceFilter.ALL -> {
                        val tDeferred = async { repository.syncAllOrgs(this@MainActivity) }
                        val bDeferred = async { repository.syncBpscCirculars(this@MainActivity) }
                        val tRes = tDeferred.await()
                        val bRes = bDeferred.await()
                        if (tRes.isSuccess || bRes.isSuccess) {
                            Result.success(repository.getCachedOrgs(this@MainActivity, JobSector.GOVT))
                        } else {
                            Result.failure(
                                tRes.exceptionOrNull()
                                    ?: bRes.exceptionOrNull()
                                    ?: Exception("Network error")
                            )
                        }
                    }
                    GovtSourceFilter.BSCS -> Result.success(repository.getCachedOrgs(this@MainActivity, JobSector.GOVT))
                }
            }
            if (targetSector != currentSector ||
                (targetSector == JobSector.PRIVATE && targetIndustryId != currentIndustryId)
            ) {
                return@launch
            }

            binding.progressTop.visibility = View.GONE
            binding.swipeRefresh.isRefreshing = false

            result.onSuccess { orgs ->
                allOrgs = orgs
                updateUi()
                maybeOpenPendingOrg()
            }.onFailure { err ->
                binding.tvErrorBanner.visibility = View.VISIBLE
                binding.tvErrorBanner.text = "Sync failed: ${err.message ?: "Network error"}"
                if (allOrgs.isEmpty()) {
                    binding.tvEmptyState.visibility = View.VISIBLE
                    binding.tvEmptyState.text = "Could not load listings.\nPull down to retry."
                }
            }
        }
    }

    private fun updateUi() {
        val scopedOrgs = if (currentSector == JobSector.GOVT) {
            filterByGovtSource(allOrgs)
        } else {
            allOrgs
        }
        val monthOrgs = scopedOrgs.filter {
            DeadlineUtils.isInCurrentMonth(it.deadlineDateIso ?: if (it.govtSource == GovtSource.BPSC) it.jobCreatedAt else null)
        }
        val urgentCount = scopedOrgs.count {
            val d = DeadlineUtils.daysRemaining(it.deadlineDateIso)
            d != null && d in 0L..5L
        }
        val monthLabel = DeadlineUtils.formatCurrentMonthLabel()
        val lastSyncMs = repository.getLastSyncMs(this, currentSector)
        val syncSuffix = if (lastSyncMs > 0L) {
            " • Synced " + SimpleDateFormat("HH:mm", Locale.ENGLISH).format(Date(lastSyncMs))
        } else {
            ""
        }

        val industryName = BdjobsIndustries.findById(currentIndustryId).name
        val unitLabel = if (currentSector == JobSector.PRIVATE) {
            "companies ($industryName)"
        } else {
            when (govtSourceFilter) {
                GovtSourceFilter.ALL -> "govt listings"
                GovtSourceFilter.TELETALK -> "AllJobs orgs"
                GovtSourceFilter.BPSC -> "BPSC circulars"
                GovtSourceFilter.BSCS -> "BB BSCS circulars"
            }
        }
        val loadingLabel = if (currentSector == JobSector.PRIVATE) {
            "Loading $industryName companies from Bdjobs…"
        } else {
            when (govtSourceFilter) {
                GovtSourceFilter.BPSC -> "Loading BPSC circulars from bpsc.gov.bd…"
                GovtSourceFilter.BSCS -> "BB eRecruitment (BSCS) — Tap banner above to open portal & import"
                else -> "Loading Govt jobs from Teletalk AllJobs & BPSC…"
            }
        }

        updateGovtSourceUi()
        binding.tvSummaryLine.text = if (scopedOrgs.isEmpty()) {
            loadingLabel
        } else {
            "Showing ${scopedOrgs.size} $unitLabel • ${monthOrgs.size} in $monthLabel • $urgentCount closing ≤5d$syncSuffix"
        }

        applyFilters()
    }

    private fun filterByGovtSource(orgs: List<GovtOrg>): List<GovtOrg> {
        return when (govtSourceFilter) {
            GovtSourceFilter.ALL -> orgs
            GovtSourceFilter.TELETALK -> orgs.filter { it.govtSource == GovtSource.TELETALK }
            GovtSourceFilter.BPSC -> orgs.filter { it.govtSource == GovtSource.BPSC }
            GovtSourceFilter.BSCS -> orgs.filter { it.govtSource == GovtSource.BSCS }
        }
    }

    private fun applyFilters() {
        val baseList = if (currentSector == JobSector.GOVT) {
            filterByGovtSource(allOrgs)
        } else {
            allOrgs
        }
        val filtered = baseList
            .filter { org ->
                when (filterMode) {
                    FilterMode.ALL -> true
                    FilterMode.THIS_MONTH -> {
                        val effectiveIso = org.deadlineDateIso
                            ?: if (org.govtSource == GovtSource.BPSC) org.jobCreatedAt else null
                        DeadlineUtils.isInCurrentMonth(effectiveIso)
                    }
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
                JobRepository.sortByDaysLeftAscending(list)
            }

        adapter.submitList(filtered)

        if (filtered.isEmpty()) {
            binding.tvEmptyState.visibility = View.VISIBLE
            binding.tvEmptyState.text = if (baseList.isEmpty()) {
                if (currentSector == JobSector.PRIVATE) {
                    "Fetching private companies from Bdjobs…"
                } else {
                    when (govtSourceFilter) {
                        GovtSourceFilter.BPSC -> "Fetching BPSC circulars from bpsc.gov.bd…"
                        GovtSourceFilter.BSCS -> "No BB eRecruitment (BSCS) circulars imported yet.\nTap the orange banner above to verify CAPTCHA and import."
                        else -> "Fetching Govt jobs from Teletalk AllJobs & BPSC…"
                    }
                }
            } else {
                "No listings match the current filter."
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

        val sheet = OrgDetailBottomSheet.newInstance(orgId, currentSector)
        sheet.onOrgUpdated = { updated ->
            allOrgs = allOrgs.map { if (it.id == updated.id) updated else it }
            applyFilters()
        }
        sheet.show(supportFragmentManager, "OrgDetailBottomSheet")
    }

    private fun launchTokenGenerator() {
        tokenLoginLauncher.launch(Intent(this, TeletalkLoginActivity::class.java))
    }

    private fun updateTokenStatusUi() {
        val status = JwtUtils.inspectToken(AppPreferences.getToken(this))
        val accountPart = status.accountLabel?.let { " • $it" }.orEmpty()
        binding.tvTokenStatus.text = "${status.formatSummary()}$accountPart"

        val statusColor = when {
            status.isExpired -> R.color.cf_red
            status.isValidFormat -> R.color.cf_green
            else -> R.color.cf_text_secondary
        }
        binding.tvTokenStatus.setTextColor(ContextCompat.getColor(this, statusColor))

        val showTeletalkExpired = currentSector == JobSector.GOVT &&
            status.isExpired &&
            (govtSourceFilter == GovtSourceFilter.ALL || govtSourceFilter == GovtSourceFilter.TELETALK)
        binding.tvTokenBanner.visibility =
            if (showTeletalkExpired) View.VISIBLE else View.GONE
    }

    private fun showTokenDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_token_settings, null)
        val etToken = dialogView.findViewById<EditText>(R.id.etBearerToken)
        val tvDialogStatus = dialogView.findViewById<TextView>(R.id.tvTokenDialogStatus)
        val btnGenerate = dialogView.findViewById<View>(R.id.btnDialogGenerateToken)
        val btnPaste = dialogView.findViewById<View>(R.id.btnDialogPasteToken)

        fun refreshDialogStatus(rawText: String) {
            val status = JwtUtils.inspectToken(rawText)
            val accountPart = status.accountLabel?.let { " ($it)" }.orEmpty()
            tvDialogStatus.text = "${status.formatSummary()}$accountPart"
            val color = when {
                status.isExpired -> R.color.cf_red
                status.isValidFormat -> R.color.cf_green
                else -> R.color.cf_text_secondary
            }
            tvDialogStatus.setTextColor(ContextCompat.getColor(this, color))
        }

        val currentToken = AppPreferences.getToken(this)
        etToken.setText(currentToken)
        refreshDialogStatus(currentToken)

        etToken.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                refreshDialogStatus(s?.toString().orEmpty())
            }
        })

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("Save & Sync") { _, _ ->
                AppPreferences.saveToken(this, etToken.text.toString())
                updateTokenStatusUi()
                refreshFromApi()
            }
            .setNeutralButton("Clear Token") { _, _ ->
                AppPreferences.saveToken(this, "")
                updateTokenStatusUi()
                refreshFromApi()
            }
            .setNegativeButton("Cancel", null)
            .create()

        btnGenerate.setOnClickListener {
            dialog.dismiss()
            launchTokenGenerator()
        }

        btnPaste.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            val extracted = JwtUtils.extractJwtToken(clipText)
            if (extracted != null) {
                etToken.setText(extracted)
                Toast.makeText(this, "JWT token pasted", Toast.LENGTH_SHORT).show()
            } else if (clipText.isNotBlank()) {
                etToken.setText(clipText.trim())
                Toast.makeText(this, "Pasted clipboard text", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            }
        }

        dialog.show()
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

    private fun checkForAppUpdate(manual: Boolean) {
        if (manual) {
            binding.btnCheckUpdates.isEnabled = false
            binding.tvUpdateCheckStatus.text = "Checking GitHub Releases…"
        }
        lifecycleScope.launch {
            val result = AppUpdateManager.checkForUpdateDetailed(this@MainActivity)
            if (isFinishing || isDestroyed) return@launch

            if (manual) {
                binding.btnCheckUpdates.isEnabled = true
            }

            when (result) {
                is UpdateCheckResult.Available -> {
                    binding.tvUpdateCheckStatus.text = "Update available: ${result.release.tagName}"
                    showUpdateDialog(result.release)
                }
                is UpdateCheckResult.UpToDate -> {
                    val msg = "You're on the latest version (v${result.currentVersion})"
                    binding.tvUpdateCheckStatus.text = msg
                    if (manual) {
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
                is UpdateCheckResult.Error -> {
                    if (manual) {
                        val msg = "Update check failed: ${result.message}"
                        binding.tvUpdateCheckStatus.text = msg
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun showUpdateDialog(release: ReleaseInfo) {
        val currentVer = AppUpdateManager.getCurrentVersionName(this)
        val notes = release.notes.takeIf { it.isNotBlank() }
            ?: "• Bug fixes and performance improvements"
        val sizeMb = if (release.apkSizeBytes > 0L) {
            String.format(Locale.ENGLISH, " (%.1f MB)", release.apkSizeBytes / (1024f * 1024f))
        } else {
            ""
        }
        AlertDialog.Builder(this)
            .setTitle("Update Available (${release.tagName})")
            .setMessage("Current: v$currentVer  →  Latest: ${release.tagName}$sizeMb\n\n$notes")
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
