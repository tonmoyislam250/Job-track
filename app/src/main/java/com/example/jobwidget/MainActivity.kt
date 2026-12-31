@file:Suppress("DEPRECATION", "SpellCheckingInspection", "UsePropertyAccessSyntax")

package com.example.jobwidget

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.BdjobsIndustries
import com.example.jobwidget.data.BdrecruitCategory
import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.FirebaseFavoritesSync
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.GovtSource
import com.example.jobwidget.data.JobRepository
import com.example.jobwidget.data.JobSector
import com.example.jobwidget.data.JwtUtils
import com.example.jobwidget.data.NextjobzCategory
import com.example.jobwidget.data.PrivateSource
import com.example.jobwidget.notifications.DeadlineNotificationScheduler
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import com.example.jobwidget.databinding.ActivityMainBinding
import com.example.jobwidget.ui.BscsPortalActivity
import com.example.jobwidget.ui.EdgeToEdgeUtils
import com.example.jobwidget.ui.LoginActivity
import com.example.jobwidget.ui.OrgDetailBottomSheet
import com.example.jobwidget.ui.OrgGridAdapter
import com.example.jobwidget.ui.PdfViewerActivity
import com.example.jobwidget.ui.TeletalkLoginActivity
import com.example.jobwidget.updater.AppUpdateDialogHelper
import com.example.jobwidget.updater.AppUpdateManager
import com.example.jobwidget.updater.ReleaseInfo
import com.example.jobwidget.updater.UpdateCheckResult
import com.example.jobwidget.widget.JobDeadlineWidgetProvider
import com.example.jobwidget.worker.JobSyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private enum class FilterMode { ALL, THIS_MONTH, URGENT }
    private enum class NavTab { JOBS, FAVORITES, SETTINGS }
    private enum class GovtSourceFilter(val label: String, val source: GovtSource?) {
        TELETALK("Teletalk AllJobs", GovtSource.TELETALK),
        BPSC("BPSC", GovtSource.BPSC),
        NTRCA("NTRCA", GovtSource.NTRCA),
        BSCS("BB eRecruitment (BSCS)", GovtSource.BSCS),
        ARMY("Bangladesh Army", GovtSource.ARMY),
        NAVY("Bangladesh Navy", GovtSource.NAVY),
        ALL("All Govt Portals", null)
    }

    private lateinit var binding: ActivityMainBinding
    private val repository = JobRepository()
    private lateinit var adapter: OrgGridAdapter

    private var allOrgs: List<GovtOrg> = emptyList()
    private var filterMode: FilterMode = FilterMode.ALL
    private var currentNavTab: NavTab = NavTab.JOBS
    private var currentSector: JobSector = JobSector.GOVT
    private var govtSourceFilter: GovtSourceFilter = GovtSourceFilter.TELETALK
    private var privateSource: PrivateSource = PrivateSource.BDJOBS
    private var currentIndustryId: Int = BdjobsIndustries.DEFAULT_INDUSTRY_ID
    private var currentBdrecruitCategoryId: Int = 0
    private var bdrecruitCategories: List<BdrecruitCategory> = emptyList()
    private var currentNextjobzCategoryId: Int = NextjobzCategory.PRIVATE.id
    private var searchQuery: String = ""
    private var pendingOrgIdToOpen: Int? = null
    private var pendingUpdateRelease: ReleaseInfo? = null
    private var rescheduleNotificationsJob: Job? = null
    private val sidebarGovtRows = mutableMapOf<GovtSourceFilter, TextView>()
    private val sidebarPrivateRows = mutableMapOf<Int, TextView>()
    private val sidebarBdrecruitRows = mutableMapOf<Int, TextView>()
    private val sidebarNextjobzRows = mutableMapOf<Int, TextView>()
    private var isGovtDropdownExpanded: Boolean = false
    private var isPrivateDropdownExpanded: Boolean = false
    private var isBdrecruitDropdownExpanded: Boolean = false
    private var isNextjobzDropdownExpanded: Boolean = false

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
            AppUpdateDialogHelper.startUpdateDownload(this, release)
        } else if (release != null) {
            Toast.makeText(
                this,
                "Allow \"Install unknown apps\" to auto-update.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            rescheduleDeadlineNotifications()
        } else {
            updateNotificationControlsUi()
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
                Toast.makeText(this, "Google Sign-In failed: missing ID token", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            lifecycleScope.launch {
                val res = FirebaseFavoritesSync.signInWithGoogleIdToken(this@MainActivity, idToken)
                res.onSuccess { user ->
                    updateAccountUi()
                    if (currentNavTab == NavTab.FAVORITES) updateUi()
                    rescheduleDeadlineNotifications()
                    Toast.makeText(
                        this@MainActivity,
                        "Signed in as ${user.email ?: user.uid}",
                        Toast.LENGTH_SHORT
                    ).show()
                }.onFailure { err ->
                    Toast.makeText(
                        this@MainActivity,
                        "Sign-in failed: ${err.message ?: "Unknown error"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        } catch (e: ApiException) {
            if (result.resultCode != RESULT_CANCELED) {
                Toast.makeText(
                    this,
                    "Google Sign-In failed (code ${e.statusCode})",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (FirebaseFavoritesSync.currentUser(this) == null &&
            !FirebaseFavoritesSync.isIncomingEmailLink(this, intent)
        ) {
            startActivity(
                Intent(this, LoginActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                }
            )
            finish()
            return
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeUtils.setup(this, binding.topHeaderBar, binding.bottomNavBar)

        AppUpdateManager.cleanupOldApks(this)
        privateSource = AppPreferences.getPrivateSource(this)
        currentIndustryId = AppPreferences.getPrivateIndustryId(this)
        currentBdrecruitCategoryId = AppPreferences.getBdrecruitCategoryId(this)
        bdrecruitCategories = AppPreferences.loadBdrecruitCategories(this)
        currentNextjobzCategoryId = AppPreferences.getNextjobzCategoryId(this)
        govtSourceFilter = runCatching {
            GovtSourceFilter.valueOf(AppPreferences.getGovtSourceFilter(this))
        }.getOrDefault(GovtSourceFilter.TELETALK)

        currentNavTab = savedInstanceState?.getString(STATE_NAV_TAB)?.let {
            runCatching { NavTab.valueOf(it) }.getOrNull()
        } ?: NavTab.JOBS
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
        setupSidebar()
        setupControls()
        selectNavTab(currentNavTab)
        updateSectorButtonsUi()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        JobSyncWorker.schedulePeriodic(this)
        maybeRequestNotificationPermission()
        rescheduleDeadlineNotifications()

        allOrgs = repository.getCachedOrgs(this, currentSector)
        updateUi()
        maybeOpenPendingOrg()

        refreshFromApi(userInitiated = false)
        loadBdrecruitCategoriesFromApi()
        handleIncomingEmailLinkIntent(intent)
        if (FirebaseFavoritesSync.currentUser(this) != null) {
            lifecycleScope.launch {
                FirebaseFavoritesSync.syncFromCloud(this@MainActivity)
                applySyncedSettingsUi()
            }
        }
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
        handleIncomingEmailLinkIntent(intent)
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
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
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
        binding.navFavorites.setOnClickListener { selectNavTab(NavTab.FAVORITES) }
        binding.navSettings.setOnClickListener { selectNavTab(NavTab.SETTINGS) }

        binding.btnThemeSystem.setOnClickListener { setThemePreference(AppPreferences.THEME_SYSTEM) }
        binding.btnThemeLight.setOnClickListener { setThemePreference(AppPreferences.THEME_LIGHT) }
        binding.btnThemeDark.setOnClickListener { setThemePreference(AppPreferences.THEME_DARK) }
        binding.btnNotifOn.setOnClickListener {
            AppPreferences.setDeadlineNotificationsEnabled(this, true)
            maybeRequestNotificationPermission()
            rescheduleDeadlineNotifications()
        }
        binding.btnNotifOff.setOnClickListener {
            AppPreferences.setDeadlineNotificationsEnabled(this, false)
            rescheduleDeadlineNotifications()
        }
        binding.btnNotifScopeFavorites.setOnClickListener {
            AppPreferences.setDeadlineNotificationScope(this, AppPreferences.NOTIF_SCOPE_FAVORITES)
            rescheduleDeadlineNotifications()
        }
        binding.btnNotifScopeAll.setOnClickListener {
            AppPreferences.setDeadlineNotificationScope(this, AppPreferences.NOTIF_SCOPE_ALL)
            rescheduleDeadlineNotifications()
        }
        binding.tvNotifStatus.setOnClickListener {
            if (!DeadlineNotificationScheduler.hasNotificationPermission(this)) {
                maybeRequestNotificationPermission()
            }
        }
        binding.btnSignInGoogle.setOnClickListener { launchGoogleSignIn() }
        binding.btnSignInEmailLink.setOnClickListener { showEmailLinkDialog() }
        binding.btnSyncFavorites.setOnClickListener { syncFavoritesNow() }
        binding.btnSignOut.setOnClickListener { confirmSignOutAccount() }
        binding.btnCheckUpdates.setOnClickListener { checkForAppUpdate(manual = true) }
        binding.btnLatestReleaseUrl.setOnClickListener {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(AppUpdateManager.LATEST_RELEASE_WEB_URL)))
            }.onFailure {
                Toast.makeText(this, "No browser found to open release page", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnAddWidgetSettings.setOnClickListener { requestPinWidget() }
        binding.btnGenerateToken.setOnClickListener { launchTokenGenerator() }
        binding.btnTokenSettings.setOnClickListener { showTokenDialog() }
        binding.tvTokenBanner.setOnClickListener { showTokenDialog() }

        val versionName = AppUpdateManager.getCurrentVersionName(this)
        val versionCode = AppUpdateManager.getCurrentVersionCode(this)
        binding.tvAppVersionInfo.text = getString(R.string.installed_version_format, versionName, versionCode)

        updateThemeControlsUi()
        updateNotificationControlsUi()
        updateAccountUi()
        updateTokenStatusUi()

        binding.navFilterAll.setOnClickListener {
            selectFilter(FilterMode.ALL)
            binding.drawerLayout.closeDrawer(GravityCompat.START)
        }
        binding.navFilterThisMonth.setOnClickListener {
            selectFilter(FilterMode.THIS_MONTH)
            binding.drawerLayout.closeDrawer(GravityCompat.START)
        }
        binding.navFilterUrgent.setOnClickListener {
            selectFilter(FilterMode.URGENT)
            binding.drawerLayout.closeDrawer(GravityCompat.START)
        }
        binding.btnMenu.setOnClickListener { binding.drawerLayout.openDrawer(GravityCompat.START) }
        binding.btnCloseSidebar.setOnClickListener { binding.drawerLayout.closeDrawer(GravityCompat.START) }
        binding.tvSummaryLine.setOnClickListener { binding.drawerLayout.openDrawer(GravityCompat.START) }
        binding.tvBscsPortalBanner.setOnClickListener { launchBscsPortal() }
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
        val isFavorites = tab == NavTab.FAVORITES
        val isSettings = tab == NavTab.SETTINGS
        val showList = isJobs || isFavorites

        binding.layoutJobsPage.visibility = if (showList) View.VISIBLE else View.GONE
        binding.layoutSettingsPage.visibility = if (isSettings) View.VISIBLE else View.GONE
        binding.btnRefresh.visibility = if (isJobs) View.VISIBLE else View.GONE
        binding.swipeRefresh.isEnabled = isJobs
        if (!isJobs) {
            binding.swipeRefresh.isRefreshing = false
        }

        val activeColor = ContextCompat.getColor(this, R.color.cf_blue)
        val inactiveColor = ContextCompat.getColor(this, R.color.cf_text_muted)

        binding.ivNavJobs.setColorFilter(if (isJobs) activeColor else inactiveColor)
        binding.tvNavJobs.setTextColor(if (isJobs) activeColor else inactiveColor)
        binding.tvNavJobs.setTypeface(null, if (isJobs) Typeface.BOLD else Typeface.NORMAL)

        binding.ivNavFavorites.setColorFilter(if (isFavorites) activeColor else inactiveColor)
        binding.tvNavFavorites.setTextColor(if (isFavorites) activeColor else inactiveColor)
        binding.tvNavFavorites.setTypeface(null, if (isFavorites) Typeface.BOLD else Typeface.NORMAL)

        binding.ivNavSettings.setColorFilter(if (isSettings) activeColor else inactiveColor)
        binding.tvNavSettings.setTextColor(if (isSettings) activeColor else inactiveColor)
        binding.tvNavSettings.setTypeface(null, if (isSettings) Typeface.BOLD else Typeface.NORMAL)

        if (showList) {
            updateUi()
            binding.rvOrgs.scrollToPosition(0)
            animateListTransition()
        }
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

    private fun setupSidebar() {
        val headerBaseLeft = binding.sidebarHeader.paddingLeft
        val headerBaseTop = binding.sidebarHeader.paddingTop
        val headerBaseRight = binding.sidebarHeader.paddingRight
        val headerBaseBottom = binding.sidebarHeader.paddingBottom

        val scrollBaseLeft = binding.sidebarScroll.paddingLeft
        val scrollBaseTop = binding.sidebarScroll.paddingTop
        val scrollBaseRight = binding.sidebarScroll.paddingRight
        val scrollBaseBottom = binding.sidebarScroll.paddingBottom

        val drawerBaseLeft = binding.leftSidebarDrawer.paddingLeft
        val drawerBaseTop = binding.leftSidebarDrawer.paddingTop
        val drawerBaseRight = binding.leftSidebarDrawer.paddingRight
        val drawerBaseBottom = binding.leftSidebarDrawer.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.drawerLayout) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.leftSidebarDrawer.setPadding(
                drawerBaseLeft + bars.left,
                drawerBaseTop,
                drawerBaseRight,
                drawerBaseBottom + bars.bottom
            )
            binding.sidebarHeader.setPadding(
                headerBaseLeft,
                headerBaseTop + bars.top,
                headerBaseRight,
                headerBaseBottom
            )
            binding.sidebarScroll.setPadding(
                scrollBaseLeft,
                scrollBaseTop,
                scrollBaseRight,
                scrollBaseBottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(binding.drawerLayout)

        binding.sidebarGovtHeader.setOnClickListener {
            isGovtDropdownExpanded = !isGovtDropdownExpanded
            updateSidebarDropdownsUi()
        }
        binding.sidebarPrivateHeader.setOnClickListener {
            isPrivateDropdownExpanded = !isPrivateDropdownExpanded
            updateSidebarDropdownsUi()
        }
        binding.sidebarBdrecruitHeader.setOnClickListener {
            isBdrecruitDropdownExpanded = !isBdrecruitDropdownExpanded
            updateSidebarDropdownsUi()
            if (isBdrecruitDropdownExpanded && bdrecruitCategories.size <= 1) {
                loadBdrecruitCategoriesFromApi()
            }
        }
        binding.sidebarNextjobzHeader.setOnClickListener {
            isNextjobzDropdownExpanded = !isNextjobzDropdownExpanded
            updateSidebarDropdownsUi()
        }

        binding.sidebarGovtContainer.removeAllViews()
        sidebarGovtRows.clear()
        for (source in GovtSourceFilter.entries) {
            val row = buildSidebarItem(source.label) {
                if (currentNavTab != NavTab.JOBS) selectNavTab(NavTab.JOBS)
                if (currentSector != JobSector.GOVT) {
                    govtSourceFilter = source
                    AppPreferences.setGovtSourceFilter(this, source.name)
                    selectSector(JobSector.GOVT)
                } else {
                    selectGovtSource(source)
                }
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            }
            sidebarGovtRows[source] = row
            binding.sidebarGovtContainer.addView(row)
        }

        binding.sidebarPrivateContainer.removeAllViews()
        sidebarPrivateRows.clear()
        for ((industryId, industryName) in BdjobsIndustries.ALL) {
            val row = buildSidebarItem(industryName) {
                if (currentNavTab != NavTab.JOBS) selectNavTab(NavTab.JOBS)
                selectPrivateIndustryFromSidebar(industryId)
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            }
            sidebarPrivateRows[industryId] = row
            binding.sidebarPrivateContainer.addView(row)
        }
        rebuildBdrecruitSidebarRows()
        rebuildNextjobzSidebarRows()
        updateSidebarDropdownsUi()
        updateSidebarSelectionUi()
    }

    private fun rebuildNextjobzSidebarRows() {
        binding.sidebarNextjobzContainer.removeAllViews()
        sidebarNextjobzRows.clear()
        for (cat in NextjobzCategory.entries) {
            val row = buildSidebarItem(cat.label) {
                if (currentNavTab != NavTab.JOBS) selectNavTab(NavTab.JOBS)
                selectNextjobzCategoryFromSidebar(cat.id)
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            }
            sidebarNextjobzRows[cat.id] = row
            binding.sidebarNextjobzContainer.addView(row)
        }
    }

    private fun rebuildBdrecruitSidebarRows() {
        binding.sidebarBdrecruitContainer.removeAllViews()
        sidebarBdrecruitRows.clear()
        val cats = bdrecruitCategories.ifEmpty { AppPreferences.loadBdrecruitCategories(this) }
        for (cat in cats) {
            val label = if (cat.count > 0) "${cat.name} (${cat.count})" else cat.name
            val row = buildSidebarItem(label) {
                if (currentNavTab != NavTab.JOBS) selectNavTab(NavTab.JOBS)
                selectBdrecruitCategoryFromSidebar(cat.id)
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            }
            sidebarBdrecruitRows[cat.id] = row
            binding.sidebarBdrecruitContainer.addView(row)
        }
    }

    private fun loadBdrecruitCategoriesFromApi() {
        lifecycleScope.launch {
            repository.syncBdrecruitCategories(this@MainActivity).onSuccess { categories ->
                bdrecruitCategories = categories
                rebuildBdrecruitSidebarRows()
                updateSidebarSelectionUi()
            }
        }
    }

    private fun updateSidebarDropdownsUi() {
        binding.sidebarGovtContainer.visibility = if (isGovtDropdownExpanded) View.VISIBLE else View.GONE
        binding.ivGovtChevron.rotation = if (isGovtDropdownExpanded) 180f else 0f

        binding.sidebarPrivateContainer.visibility = if (isPrivateDropdownExpanded) View.VISIBLE else View.GONE
        binding.ivPrivateChevron.rotation = if (isPrivateDropdownExpanded) 180f else 0f

        binding.sidebarBdrecruitContainer.visibility = if (isBdrecruitDropdownExpanded) View.VISIBLE else View.GONE
        binding.ivBdrecruitChevron.rotation = if (isBdrecruitDropdownExpanded) 180f else 0f

        binding.sidebarNextjobzContainer.visibility = if (isNextjobzDropdownExpanded) View.VISIBLE else View.GONE
        binding.ivNextjobzChevron.rotation = if (isNextjobzDropdownExpanded) 180f else 0f
    }

    private fun buildSidebarItem(label: String, onClick: () -> Unit): TextView {
        val density = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            textSize = 12.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            minHeight = (35 * density).toInt()
            setPadding((10 * density).toInt(), (6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (2 * density).toInt()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun styleSidebarRow(row: TextView, selected: Boolean) {
        if (selected) {
            row.setBackgroundResource(R.drawable.bg_cf_pill_neutral)
            row.setTextColor(ContextCompat.getColor(this, R.color.cf_blue))
            row.setTypeface(null, Typeface.BOLD)
        } else {
            row.background = null
            row.setTextColor(ContextCompat.getColor(this, R.color.cf_text_secondary))
            row.setTypeface(null, Typeface.NORMAL)
        }
    }

    private fun updateSidebarSelectionUi() {
        styleSidebarRow(binding.navFilterAll, filterMode == FilterMode.ALL)
        styleSidebarRow(binding.navFilterThisMonth, filterMode == FilterMode.THIS_MONTH)
        styleSidebarRow(binding.navFilterUrgent, filterMode == FilterMode.URGENT)

        val isGovt = currentSector == JobSector.GOVT
        val isBdjobs = !isGovt && privateSource == PrivateSource.BDJOBS
        val isBdrecruit = !isGovt && privateSource == PrivateSource.BDRECRUIT
        val isNextjobz = !isGovt && privateSource == PrivateSource.NEXTJOBZ

        binding.tvGovtSelectedHint.text = govtSourceFilter.label
        binding.tvGovtSelectedHint.setTextColor(
            ContextCompat.getColor(this, if (isGovt) R.color.cf_blue else R.color.cf_text_secondary)
        )
        binding.tvPrivateSelectedHint.text = BdjobsIndustries.findById(currentIndustryId).name
        binding.tvPrivateSelectedHint.setTextColor(
            ContextCompat.getColor(this, if (isBdjobs) R.color.cf_blue else R.color.cf_text_secondary)
        )
        val activeBdrecruitCat = bdrecruitCategories.firstOrNull { it.id == currentBdrecruitCategoryId }
        binding.tvBdrecruitSelectedHint.text = activeBdrecruitCat?.name ?: "All Categories"
        binding.tvBdrecruitSelectedHint.setTextColor(
            ContextCompat.getColor(this, if (isBdrecruit) R.color.cf_blue else R.color.cf_text_secondary)
        )
        binding.tvNextjobzSelectedHint.text = NextjobzCategory.fromId(currentNextjobzCategoryId).label
        binding.tvNextjobzSelectedHint.setTextColor(
            ContextCompat.getColor(this, if (isNextjobz) R.color.cf_blue else R.color.cf_text_secondary)
        )

        sidebarGovtRows.forEach { (source, view) ->
            styleSidebarRow(view, isGovt && govtSourceFilter == source)
        }
        sidebarPrivateRows.forEach { (indId, view) ->
            styleSidebarRow(view, isBdjobs && currentIndustryId == indId)
        }
        sidebarBdrecruitRows.forEach { (catId, view) ->
            styleSidebarRow(view, isBdrecruit && currentBdrecruitCategoryId == catId)
        }
        sidebarNextjobzRows.forEach { (catId, view) ->
            styleSidebarRow(view, isNextjobz && currentNextjobzCategoryId == catId)
        }
    }

    private fun selectPrivateIndustryFromSidebar(industryId: Int) {
        val changedSource = privateSource != PrivateSource.BDJOBS
        val changedIndustry = currentIndustryId != industryId
        if (changedSource) {
            privateSource = PrivateSource.BDJOBS
            AppPreferences.setPrivateSource(this, PrivateSource.BDJOBS)
        }
        if (changedIndustry) {
            currentIndustryId = industryId
            AppPreferences.setPrivateIndustryId(this, currentIndustryId)
        }
        if (currentSector != JobSector.PRIVATE) {
            selectSector(JobSector.PRIVATE)
            return
        }
        if (!changedSource && !changedIndustry) return

        updateSectorButtonsUi()
        binding.tvErrorBanner.visibility = View.GONE
        allOrgs = repository.getCachedOrgs(this, JobSector.PRIVATE)
        updateUi()
        binding.rvOrgs.scrollToPosition(0)
        animateListTransition()
        JobDeadlineWidgetProvider.notifyDataChanged(this)
        if (allOrgs.isEmpty()) {
            refreshFromApi(userInitiated = false)
        }
    }

    private fun selectBdrecruitCategoryFromSidebar(categoryId: Int) {
        val changedSource = privateSource != PrivateSource.BDRECRUIT
        val changedCategory = currentBdrecruitCategoryId != categoryId
        if (changedSource) {
            privateSource = PrivateSource.BDRECRUIT
            AppPreferences.setPrivateSource(this, PrivateSource.BDRECRUIT)
        }
        if (changedCategory) {
            currentBdrecruitCategoryId = categoryId
            AppPreferences.setBdrecruitCategoryId(this, categoryId)
        }
        if (currentSector != JobSector.PRIVATE) {
            selectSector(JobSector.PRIVATE)
            return
        }
        if (!changedSource && !changedCategory) return

        updateSectorButtonsUi()
        binding.tvErrorBanner.visibility = View.GONE
        allOrgs = repository.getCachedOrgs(this, JobSector.PRIVATE)
        updateUi()
        binding.rvOrgs.scrollToPosition(0)
        animateListTransition()
        JobDeadlineWidgetProvider.notifyDataChanged(this)
        if (allOrgs.isEmpty()) {
            refreshFromApi(userInitiated = false)
        }
    }

    private fun selectNextjobzCategoryFromSidebar(categoryId: Int) {
        val changedSource = privateSource != PrivateSource.NEXTJOBZ
        val changedCategory = currentNextjobzCategoryId != categoryId
        if (changedSource) {
            privateSource = PrivateSource.NEXTJOBZ
            AppPreferences.setPrivateSource(this, PrivateSource.NEXTJOBZ)
        }
        if (changedCategory) {
            currentNextjobzCategoryId = categoryId
            AppPreferences.setNextjobzCategoryId(this, categoryId)
        }
        if (currentSector != JobSector.PRIVATE) {
            selectSector(JobSector.PRIVATE)
            return
        }
        if (!changedSource && !changedCategory) return

        updateSectorButtonsUi()
        binding.tvErrorBanner.visibility = View.GONE
        allOrgs = repository.getCachedOrgs(this, JobSector.PRIVATE)
        updateUi()
        binding.rvOrgs.scrollToPosition(0)
        animateListTransition()
        JobDeadlineWidgetProvider.notifyDataChanged(this)
        if (allOrgs.isEmpty()) {
            refreshFromApi(userInitiated = false)
        }
    }

    private fun updateFilterTabsUi() {
        updateSidebarSelectionUi()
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
        if (currentNavTab == NavTab.SETTINGS) {
            selectNavTab(NavTab.JOBS)
        }
        binding.tvErrorBanner.visibility = View.GONE
        allOrgs = repository.getCachedOrgs(this, currentSector)
        updateUi()
        binding.rvOrgs.scrollToPosition(0)
        animateListTransition()
        if (currentNavTab == NavTab.FAVORITES) return
        val scopedEmpty = if (currentSector == JobSector.GOVT) {
            filterByGovtSource(allOrgs).isEmpty()
        } else {
            allOrgs.isEmpty()
        }
        if (scopedEmpty) {
            refreshFromApi(userInitiated = false)
        }
    }

    private fun updateSectorButtonsUi() {
        val isGovt = currentSector == JobSector.GOVT
        styleSectorPill(binding.btnSectorGovt, isGovt)
        styleSectorPill(binding.btnSectorPrivate, !isGovt)
        updateGovtSourceUi()
        updateSidebarSelectionUi()
        binding.etSearch.hint = if (isGovt) {
            getString(R.string.search_hint)
        } else {
            "Search private company, role, or location…"
        }
    }

    private fun selectGovtSource(source: GovtSourceFilter) {
        if (govtSourceFilter == source) return
        govtSourceFilter = source
        AppPreferences.setGovtSourceFilter(this, source.name)
        updateGovtSourceUi()
        updateSidebarSelectionUi()
        updateTokenStatusUi()
        binding.tvErrorBanner.visibility = View.GONE
        updateUi()
        binding.rvOrgs.scrollToPosition(0)
        animateListTransition()

        val mappedSource = source.source
        val needsAutoSync = when {
            mappedSource == GovtSource.BSCS -> false
            mappedSource != null -> allOrgs.none { it.govtSource == mappedSource }
            else -> allOrgs.isEmpty()
        }
        if (needsAutoSync) {
            refreshFromApi(userInitiated = false)
        }
    }

    private fun updateGovtSourceUi() {
        val isGovt = currentSector == JobSector.GOVT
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
        val targetPrivateSource = privateSource
        val targetIndustryId = currentIndustryId
        val targetBdrecruitCategoryId = currentBdrecruitCategoryId
        val targetNextjobzCategoryId = currentNextjobzCategoryId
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
                when (targetPrivateSource) {
                    PrivateSource.BDRECRUIT -> {
                        repository.syncBdrecruitCategories(this@MainActivity).onSuccess { categories ->
                            bdrecruitCategories = categories
                            rebuildBdrecruitSidebarRows()
                            updateSidebarSelectionUi()
                        }
                        repository.syncBdrecruitJobs(this@MainActivity, targetBdrecruitCategoryId)
                    }
                    PrivateSource.NEXTJOBZ -> {
                        repository.syncNextjobzJobs(this@MainActivity, targetNextjobzCategoryId)
                    }
                    PrivateSource.BDJOBS -> {
                        repository.syncPrivateCompanies(this@MainActivity, targetIndustryId)
                    }
                }
            } else {
                val singleSource = targetGovtSource.source
                if (singleSource != null) {
                    repository.syncGovtSource(this@MainActivity, singleSource).map {
                        repository.getCachedOrgs(this@MainActivity, JobSector.GOVT)
                    }
                } else {
                    val autoSources = listOf(
                        GovtSource.TELETALK,
                        GovtSource.BPSC,
                        GovtSource.NTRCA,
                        GovtSource.ARMY,
                        GovtSource.NAVY
                    )
                    val results = autoSources.map { s ->
                        async { repository.syncGovtSource(this@MainActivity, s) }
                    }.awaitAll()
                    val firstError = results.firstOrNull { it.isFailure }?.exceptionOrNull()
                    if (results.any { it.isSuccess }) {
                        Result.success(repository.getCachedOrgs(this@MainActivity, JobSector.GOVT))
                    } else {
                        Result.failure(firstError ?: Exception("Network error"))
                    }
                }
            }
            if (targetSector != currentSector ||
                (targetSector == JobSector.PRIVATE && targetPrivateSource != privateSource) ||
                (targetSector == JobSector.PRIVATE && targetPrivateSource == PrivateSource.BDJOBS && targetIndustryId != currentIndustryId) ||
                (targetSector == JobSector.PRIVATE && targetPrivateSource == PrivateSource.BDRECRUIT && targetBdrecruitCategoryId != currentBdrecruitCategoryId) ||
                (targetSector == JobSector.PRIVATE && targetPrivateSource == PrivateSource.NEXTJOBZ && targetNextjobzCategoryId != currentNextjobzCategoryId)
            ) {
                return@launch
            }

            binding.progressTop.visibility = View.GONE
            binding.swipeRefresh.isRefreshing = false

            result.onSuccess { orgs ->
                allOrgs = orgs
                updateUi()
                maybeOpenPendingOrg()
                rescheduleDeadlineNotifications()
            }.onFailure { err ->
                binding.tvErrorBanner.visibility = View.VISIBLE
                binding.tvErrorBanner.text = getString(R.string.sync_failed_format, err.message ?: "Network error")
                if (allOrgs.isEmpty()) {
                    binding.tvEmptyState.visibility = View.VISIBLE
                    binding.tvEmptyState.text = getString(R.string.could_not_load_listings)
                }
            }
        }
    }

    private fun updateUi() {
        if (currentNavTab == NavTab.FAVORITES) {
            val favOrgs = FirebaseFavoritesSync.loadFavoriteOrgs(currentSector)
            val sectorLabel = if (currentSector == JobSector.GOVT) "Govt" else "Private"
            val unitLabel = if (favOrgs.size == 1) "company" else "companies"
            updateGovtSourceUi()
            updateSidebarSelectionUi()
            binding.tvSummaryLine.text = getString(R.string.favorites_summary_format, sectorLabel, favOrgs.size, unitLabel)
            applyFilters()
            return
        }

        val scopedOrgs = (if (currentSector == JobSector.GOVT) {
            filterByGovtSource(allOrgs)
        } else {
            allOrgs
        }).filterNot { DeadlineUtils.isDeadlinePassed(it) }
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
        val bdrecruitCatName = bdrecruitCategories
            .firstOrNull { it.id == currentBdrecruitCategoryId }
            ?.name ?: "All Categories"
        val nextjobzCatName = NextjobzCategory.fromId(currentNextjobzCategoryId).label
        val unitLabel = if (currentSector == JobSector.PRIVATE) {
            when (privateSource) {
                PrivateSource.BDRECRUIT -> "companies (bdRecruit • $bdrecruitCatName)"
                PrivateSource.NEXTJOBZ -> "companies (Nextjobz • $nextjobzCatName)"
                PrivateSource.BDJOBS -> "companies ($industryName)"
            }
        } else {
            when (govtSourceFilter) {
                GovtSourceFilter.ALL -> "govt listings"
                GovtSourceFilter.TELETALK -> "AllJobs orgs"
                else -> "${govtSourceFilter.label} circulars"
            }
        }
        val loadingLabel = if (currentSector == JobSector.PRIVATE) {
            when (privateSource) {
                PrivateSource.BDRECRUIT -> "Loading $bdrecruitCatName jobs from bdRecruit…"
                PrivateSource.NEXTJOBZ -> "Loading $nextjobzCatName jobs from Nextjobz…"
                PrivateSource.BDJOBS -> "Loading $industryName companies from Bdjobs…"
            }
        } else if (govtSourceFilter == GovtSourceFilter.BSCS) {
            "BB eRecruitment (BSCS) — Tap banner above to open portal & import"
        } else {
            "Loading ${govtSourceFilter.label}…"
        }

        val filterTag = when (filterMode) {
            FilterMode.ALL -> "All"
            FilterMode.THIS_MONTH -> monthLabel
            FilterMode.URGENT -> "≤5d"
        }
        val sourceTag = if (currentSector == JobSector.PRIVATE) {
            when (privateSource) {
                PrivateSource.BDRECRUIT -> "bdRecruit • $bdrecruitCatName"
                PrivateSource.NEXTJOBZ -> "Nextjobz • $nextjobzCatName"
                PrivateSource.BDJOBS -> industryName
            }
        } else {
            govtSourceFilter.label
        }

        updateGovtSourceUi()
        updateSidebarSelectionUi()
        binding.tvSummaryLine.text = if (scopedOrgs.isEmpty()) {
            loadingLabel
        } else {
            "$sourceTag ($filterTag) • ${scopedOrgs.size} $unitLabel • $urgentCount closing ≤5d$syncSuffix"
        }

        applyFilters()
    }

    private fun filterByGovtSource(orgs: List<GovtOrg>): List<GovtOrg> {
        val target = govtSourceFilter.source ?: return orgs
        return orgs.filter { it.govtSource == target }
    }

    private fun applyFilters() {
        val isFavorites = currentNavTab == NavTab.FAVORITES
        val baseList = if (isFavorites) {
            FirebaseFavoritesSync.loadFavoriteOrgs(currentSector)
        } else {
            (if (currentSector == JobSector.GOVT) {
                filterByGovtSource(allOrgs)
            } else {
                allOrgs
            }).filterNot { DeadlineUtils.isDeadlinePassed(it) }
        }
        val filtered = baseList
            .filter { org ->
                when (filterMode) {
                    FilterMode.ALL -> true
                    FilterMode.THIS_MONTH -> {
                        val effectiveIso = org.deadlineDateIso ?: org.jobCreatedAt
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
                if (isFavorites) {
                    val sectorWord = if (currentSector == JobSector.GOVT) "govt" else "private"
                    "No favorite $sectorWord jobs yet.\nTap the heart icon on any post to add it here."
                } else if (currentSector == JobSector.PRIVATE) {
                    "Fetching private companies from Bdjobs…"
                } else {
                    if (govtSourceFilter == GovtSourceFilter.BSCS) {
                        "No BB eRecruitment (BSCS) circulars imported yet.\nTap the orange banner above to verify CAPTCHA and import."
                    } else {
                        "Fetching circulars from ${govtSourceFilter.label}…"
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

        val currentIds = adapter.currentList.map { it.id }.toIntArray()
        val sheet = OrgDetailBottomSheet.newInstance(orgId, currentSector, currentIds)
        sheet.onOrgUpdated = { updated ->
            allOrgs = allOrgs.map { if (it.id == updated.id) updated else it }
            applyFilters()
        }
        sheet.onFavoriteChanged = {
            if (currentNavTab == NavTab.FAVORITES) {
                updateUi()
            }
            updateNotificationControlsUi()
        }
        sheet.show(supportFragmentManager, "OrgDetailBottomSheet")
    }

    private fun updateAccountUi() {
        val configured = FirebaseFavoritesSync.isConfigured(this)
        val user = FirebaseFavoritesSync.currentUser(this)
        when {
            !configured -> {
                binding.tvAccountStatus.text = getString(R.string.account_not_configured)
                binding.tvAccountStatus.setTextColor(ContextCompat.getColor(this, R.color.cf_text_muted))
                binding.layoutSignedOutActions.visibility = View.VISIBLE
                binding.layoutSignedInActions.visibility = View.GONE
            }
            user != null -> {
                val label = user.email?.takeIf { it.isNotBlank() } ?: user.uid
                binding.tvAccountStatus.text = getString(R.string.account_signed_in_format, label)
                binding.tvAccountStatus.setTextColor(ContextCompat.getColor(this, R.color.cf_green))
                binding.layoutSignedOutActions.visibility = View.GONE
                binding.layoutSignedInActions.visibility = View.VISIBLE
            }
            else -> {
                binding.tvAccountStatus.text = getString(R.string.account_not_signed_in)
                binding.tvAccountStatus.setTextColor(ContextCompat.getColor(this, R.color.cf_text_secondary))
                binding.layoutSignedOutActions.visibility = View.VISIBLE
                binding.layoutSignedInActions.visibility = View.GONE
            }
        }
    }

    private fun launchGoogleSignIn() {
        val client = FirebaseFavoritesSync.buildGoogleSignInClient(this)
        if (client == null) {
            Toast.makeText(
                this,
                "Add app/google-services.json from Firebase Console first.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        googleSignInLauncher.launch(client.signInIntent)
    }

    private fun showEmailLinkDialog() {
        if (!FirebaseFavoritesSync.isConfigured(this)) {
            Toast.makeText(
                this,
                "Add app/google-services.json from Firebase Console first.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val input = EditText(this).apply {
            hint = "you@example.com"
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setPadding(48, 32, 48, 16)
        }
        AlertDialog.Builder(this)
            .setTitle("Sign in with Email Link")
            .setMessage("Enter your email to receive a passwordless sign-in link.")
            .setView(input)
            .setPositiveButton("Send Link") { _, _ ->
                val email = input.text?.toString()?.trim().orEmpty()
                if (email.isEmpty() || !android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                    Toast.makeText(this, "Enter a valid email address", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    val res = FirebaseFavoritesSync.sendEmailSignInLink(this@MainActivity, email)
                    res.onSuccess {
                        Toast.makeText(
                            this@MainActivity,
                            "Sign-in link sent to $email. Open it on this device.",
                            Toast.LENGTH_LONG
                        ).show()
                    }.onFailure { err ->
                        Toast.makeText(
                            this@MainActivity,
                            "Could not send link: ${err.message ?: "Error"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun handleIncomingEmailLinkIntent(intent: Intent?) {
        if (!FirebaseFavoritesSync.isIncomingEmailLink(this, intent)) return
        val link = intent?.data?.toString() ?: return
        val savedEmail = AppPreferences.getPendingEmailLink(this)
        if (!savedEmail.isNullOrBlank()) {
            completeEmailSignIn(savedEmail, link)
        } else {
            val input = EditText(this).apply {
                hint = "Confirm your email"
                inputType = android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                setPadding(48, 32, 48, 16)
            }
            AlertDialog.Builder(this)
                .setTitle("Complete Email Sign-In")
                .setMessage("Enter the email address you used to request this sign-in link.")
                .setView(input)
                .setPositiveButton("Verify") { _, _ ->
                    val email = input.text?.toString()?.trim().orEmpty()
                    if (email.isNotEmpty()) completeEmailSignIn(email, link)
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun completeEmailSignIn(email: String, link: String) {
        lifecycleScope.launch {
            val res = FirebaseFavoritesSync.completeEmailLinkSignIn(this@MainActivity, email, link)
            res.onSuccess { user ->
                updateAccountUi()
                if (currentNavTab == NavTab.FAVORITES) updateUi()
                Toast.makeText(
                    this@MainActivity,
                    "Signed in as ${user.email ?: user.uid}",
                    Toast.LENGTH_SHORT
                ).show()
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "Email sign-in failed: ${err.message ?: "Invalid or expired link"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun applySyncedSettingsUi() {
        currentIndustryId = AppPreferences.getPrivateIndustryId(this)
        govtSourceFilter = runCatching {
            GovtSourceFilter.valueOf(AppPreferences.getGovtSourceFilter(this))
        }.getOrDefault(GovtSourceFilter.TELETALK)
        AppPreferences.applySavedTheme(this)
        updateThemeControlsUi()
        updateTokenStatusUi()
        updateSidebarSelectionUi()
        if (currentSector == JobSector.PRIVATE) {
            allOrgs = repository.getCachedOrgs(this, JobSector.PRIVATE)
        }
        updateUi()
        rescheduleDeadlineNotifications()
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            AppPreferences.isDeadlineNotificationsEnabled(this) &&
            !DeadlineNotificationScheduler.hasNotificationPermission(this)
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun rescheduleDeadlineNotifications() {
        rescheduleNotificationsJob?.cancel()
        val appCtx = applicationContext
        rescheduleNotificationsJob = lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                DeadlineNotificationScheduler.scheduleAll(appCtx)
            }
            updateNotificationControlsUi()
        }
    }

    private fun updateNotificationControlsUi() {
        val enabled = AppPreferences.isDeadlineNotificationsEnabled(this)
        val scope = AppPreferences.getDeadlineNotificationScope(this)
        val hasPerm = DeadlineNotificationScheduler.hasNotificationPermission(this)

        styleTab(binding.btnNotifOn, enabled)
        styleTab(binding.btnNotifOff, !enabled)
        binding.layoutNotifScope.visibility = if (enabled) View.VISIBLE else View.GONE
        styleTab(binding.btnNotifScopeFavorites, scope == AppPreferences.NOTIF_SCOPE_FAVORITES)
        styleTab(binding.btnNotifScopeAll, scope == AppPreferences.NOTIF_SCOPE_ALL)

        val scheduledCount = DeadlineNotificationScheduler.getScheduledCount(this)
        binding.tvNotifStatus.text = when {
            !enabled -> "Deadline reminders are turned off"
            !hasPerm -> "Notification permission required — tap here to allow"
            scheduledCount == 0 -> if (scope == AppPreferences.NOTIF_SCOPE_FAVORITES) {
                "Active • Favorite a job to schedule its 6 reminders"
            } else {
                "Active • No upcoming deadlines to schedule"
            }
            else -> "Active • $scheduledCount upcoming reminder${if (scheduledCount == 1) "" else "s"} scheduled"
        }
    }

    private fun syncFavoritesNow() {
        lifecycleScope.launch {
            val res = FirebaseFavoritesSync.syncFromCloud(this@MainActivity)
            res.onSuccess {
                applySyncedSettingsUi()
                Toast.makeText(this@MainActivity, "Favorites & settings synced", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "Sync failed: ${err.message ?: "Network error"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun confirmSignOutAccount() {
        AlertDialog.Builder(this)
            .setTitle("Log out")
            .setMessage("Are you sure you want to log out?")
            .setPositiveButton("OK") { _, _ ->
                signOutAccount()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun signOutAccount() {
        Toast.makeText(this, "Signing out…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            FirebaseFavoritesSync.signOut(this@MainActivity)
            DeadlineNotificationScheduler.scheduleAll(this@MainActivity)
            startActivity(
                Intent(this@MainActivity, LoginActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                }
            )
            finish()
        }
    }

    private fun launchTokenGenerator() {
        tokenLoginLauncher.launch(Intent(this, TeletalkLoginActivity::class.java))
    }

    private fun updateTokenStatusUi() {
        val status = JwtUtils.inspectToken(AppPreferences.getToken(this))
        val accountPart = status.accountLabel?.let { " • $it" }.orEmpty()
        binding.tvTokenStatus.text = getString(R.string.token_status_with_account, status.formatSummary(), accountPart)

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
            tvDialogStatus.text = getString(R.string.token_status_with_account, status.formatSummary(), accountPart)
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
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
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
            binding.tvUpdateCheckStatus.text = getString(R.string.update_checking)
        }
        lifecycleScope.launch {
            val result = AppUpdateManager.checkForUpdateDetailed(this@MainActivity)
            if (isFinishing || isDestroyed) return@launch

            if (manual) {
                binding.btnCheckUpdates.isEnabled = true
            }

            when (result) {
                is UpdateCheckResult.Available -> {
                    binding.tvUpdateCheckStatus.text = getString(R.string.update_available_format, result.release.tagName)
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
        AppUpdateDialogHelper.showUpdateDialog(this, release) { neededRelease ->
            pendingUpdateRelease = neededRelease
            installPermissionLauncher.launch(
                AppUpdateManager.buildInstallPermissionIntent(this)
            )
        }
    }
}
