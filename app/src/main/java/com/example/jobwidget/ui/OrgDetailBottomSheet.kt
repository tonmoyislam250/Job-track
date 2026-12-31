package com.example.jobwidget.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.example.jobwidget.R
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.FirebaseFavoritesSync
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.GovtSource
import com.example.jobwidget.data.JobPost
import com.example.jobwidget.data.JobRepository
import com.example.jobwidget.data.JobSector
import com.example.jobwidget.notifications.DeadlineNotificationScheduler
import com.example.jobwidget.databinding.BottomSheetOrgDetailBinding
import com.example.jobwidget.databinding.BottomSheetOrgDetailPagerBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class OrgDetailBottomSheet : BottomSheetDialogFragment() {

    private enum class DetailTab { POSTS, RESPONSIBILITIES, REQUIREMENTS }

    private var _binding: BottomSheetOrgDetailPagerBinding? = null
    private val binding get() = _binding!!

    private val repository = JobRepository()
    private val orgList = mutableListOf<GovtOrg>()
    private var bottomInsetPx: Int = 0

    var onOrgUpdated: ((GovtOrg) -> Unit)? = null
    var onFavoriteChanged: (() -> Unit)? = null

    companion object {
        private const val ARG_ORG_ID = "arg_org_id"
        private const val ARG_SECTOR = "arg_sector"
        private const val ARG_ORG_IDS = "arg_org_ids"

        fun newInstance(
            orgId: Int,
            sector: JobSector = JobSector.GOVT,
            orgIds: IntArray? = null
        ): OrgDetailBottomSheet {
            return OrgDetailBottomSheet().apply {
                arguments = Bundle().apply {
                    putInt(ARG_ORG_ID, orgId)
                    putString(ARG_SECTOR, sector.name)
                    if (orgIds != null && orgIds.isNotEmpty()) {
                        putIntArray(ARG_ORG_IDS, orgIds)
                    }
                }
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetOrgDetailPagerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        val dialog = dialog as? BottomSheetDialog ?: return
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val orgId = arguments?.getInt(ARG_ORG_ID) ?: -1
        val sector = arguments?.getString(ARG_SECTOR)?.let {
            runCatching { JobSector.valueOf(it) }.getOrNull()
        } ?: JobSector.GOVT

        val cachedById = AppPreferences.loadCachedOrgs(requireContext(), sector).associateBy { it.id }
        val favById = FirebaseFavoritesSync.loadFavoriteOrgs(sector).associateBy { it.id }

        val requestedIds = arguments?.getIntArray(ARG_ORG_IDS)
        orgList.clear()
        if (requestedIds != null && requestedIds.isNotEmpty()) {
            for (id in requestedIds) {
                val resolved = cachedById[id] ?: favById[id] ?: continue
                orgList.add(resolved)
            }
        }
        if (orgList.isEmpty()) {
            val single = cachedById[orgId] ?: favById[orgId]
            if (single != null) {
                orgList.add(single)
            }
        }
        if (orgList.isEmpty()) {
            dismissAllowingStateLoss()
            return
        }

        val initialIndex = orgList.indexOfFirst { it.id == orgId }.coerceAtLeast(0)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            bottomInsetPx = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            insets
        }

        val layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        val snapHelper = PagerSnapHelper()
        val pagerAdapter = OrgDetailPageAdapter()

        binding.rvOrgDetailPager.layoutManager = layoutManager
        binding.rvOrgDetailPager.adapter = pagerAdapter
        binding.rvOrgDetailPager.isNestedScrollingEnabled = false
        snapHelper.attachToRecyclerView(binding.rvOrgDetailPager)

        binding.tvSwipeHint.visibility = if (orgList.size > 1) View.VISIBLE else View.GONE
        updatePositionIndicator(initialIndex)

        binding.rvOrgDetailPager.scrollToPosition(initialIndex)

        binding.rvOrgDetailPager.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val snapView = snapHelper.findSnapView(layoutManager) ?: return
                val pos = layoutManager.getPosition(snapView)
                if (pos != RecyclerView.NO_POSITION) {
                    updatePositionIndicator(pos)
                }
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    binding.root.requestLayout()
                }
            }
        })
    }

    private fun updatePositionIndicator(position: Int) {
        if (_binding == null || orgList.isEmpty()) return
        val clamped = position.coerceIn(0, orgList.lastIndex)
        binding.tvPagerPosition.text = "${clamped + 1} / ${orgList.size}"
    }

    private inner class OrgDetailPageAdapter : RecyclerView.Adapter<OrgDetailPageAdapter.PageViewHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
            val pageBinding = BottomSheetOrgDetailBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return PageViewHolder(pageBinding)
        }

        override fun getItemCount(): Int = orgList.size

        override fun onBindViewHolder(holder: PageViewHolder, position: Int) {
            holder.bind(orgList[position], position)
        }

        override fun onViewRecycled(holder: PageViewHolder) {
            super.onViewRecycled(holder)
            holder.cancelPendingDetails()
        }

        inner class PageViewHolder(
            private val pageBinding: BottomSheetOrgDetailBinding
        ) : RecyclerView.ViewHolder(pageBinding.root) {

            private val basePostsBottom = pageBinding.rvPosts.paddingBottom
            private val baseScrollBottom = pageBinding.scrollDetailSection.paddingBottom
            private var currentOrg: GovtOrg? = null
            private var activeTab: DetailTab = DetailTab.POSTS
            private var detailsJob: Job? = null
            private var boundOrgId: Int = -1

            private val postAdapter = PostVacancyAdapter(
                onPostClick = { post ->
                    val postPdf = DeadlineUtils.formatMediaUrl(post.advertisementFile)
                        ?: currentOrg?.circularPdfUrl
                    if (postPdf != null) {
                        openPdfInApp(postPdf, post.jobTitle, currentOrg?.displayShortName ?: "GOVT")
                    } else {
                        val site = post.applicationSite ?: currentOrg?.applicationSite
                        if (site != null) openUrl(site)
                    }
                },
                onPostLongClick = { post ->
                    copyToClipboard("Post name", post.jobTitle)
                },
                onFavoriteClick = { post ->
                    val activeOrg = currentOrg ?: return@PostVacancyAdapter
                    val favIds = FirebaseFavoritesSync.toggleFavoritePostInMemory(activeOrg, post)
                    updatePostsList(activeOrg, favIds, animateDiff = true)
                    onFavoriteChanged?.invoke()
                    val appCtx = requireContext().applicationContext
                    DeadlineNotificationScheduler.scheduleAll(appCtx)
                    viewLifecycleOwner.lifecycleScope.launch {
                        FirebaseFavoritesSync.pushOrgFavoriteToCloud(appCtx, activeOrg, favIds)
                    }
                }
            )

            init {
                pageBinding.rvPosts.layoutManager = LinearLayoutManager(pageBinding.root.context)
                pageBinding.rvPosts.adapter = postAdapter

                pageBinding.tvPostsHeader.setOnClickListener { selectTab(DetailTab.POSTS) }
                pageBinding.tabDetailResponsibilities.setOnClickListener { selectTab(DetailTab.RESPONSIBILITIES) }
                pageBinding.tabDetailRequirements.setOnClickListener { selectTab(DetailTab.REQUIREMENTS) }
            }

            fun cancelPendingDetails() {
                detailsJob?.cancel()
                detailsJob = null
            }

            fun bind(org: GovtOrg, position: Int) {
                cancelPendingDetails()
                boundOrgId = org.id
                currentOrg = org
                activeTab = DetailTab.POSTS

                pageBinding.rvPosts.setPadding(
                    pageBinding.rvPosts.paddingLeft,
                    pageBinding.rvPosts.paddingTop,
                    pageBinding.rvPosts.paddingRight,
                    basePostsBottom + bottomInsetPx
                )
                pageBinding.scrollDetailSection.setPadding(
                    pageBinding.scrollDetailSection.paddingLeft,
                    pageBinding.scrollDetailSection.paddingTop,
                    pageBinding.scrollDetailSection.paddingRight,
                    baseScrollBottom + bottomInsetPx
                )

                renderOrg(org)
                pageBinding.rvPosts.scrollToPosition(0)

                val needsDetailsFetch = if (org.sector == JobSector.PRIVATE) {
                    org.posts.any {
                        !it.detailsLoaded ||
                            (it.responsibilitiesText.isNullOrBlank() && it.requirementsText.isNullOrBlank())
                    }
                } else {
                    org.posts.any { !it.detailsLoaded }
                }

                if (needsDetailsFetch) {
                    pageBinding.progressPosts.visibility = View.VISIBLE
                    detailsJob = viewLifecycleOwner.lifecycleScope.launch {
                        val updated = repository.loadAllPostVacanciesForOrg(requireContext(), org)
                        val updatedFavIds = FirebaseFavoritesSync.updateFavoriteOrgSnapshotInMemoryIfPresent(updated)
                        if (updatedFavIds != null) {
                            val appCtx = requireContext().applicationContext
                            DeadlineNotificationScheduler.scheduleAll(appCtx)
                            FirebaseFavoritesSync.pushOrgFavoriteToCloud(
                                appCtx,
                                updated,
                                updatedFavIds
                            )
                        }
                        if (position in orgList.indices && orgList[position].id == updated.id) {
                            orgList[position] = updated
                        }
                        onOrgUpdated?.invoke(updated)
                        if (_binding != null && boundOrgId == updated.id) {
                            currentOrg = updated
                            pageBinding.progressPosts.visibility = View.GONE
                            renderOrg(updated)
                        }
                    }
                } else {
                    pageBinding.progressPosts.visibility = View.GONE
                }
            }

            private fun updatePostsList(
                org: GovtOrg,
                favIds: Set<Int>,
                animateDiff: Boolean = false
            ) {
                postAdapter.submitPosts(
                    sortPostsWithFavoritesFirst(org.posts, favIds),
                    favIds,
                    animateDiff = animateDiff
                )
            }

            private fun renderOrg(org: GovtOrg) {
                pageBinding.tvDetailShortName.text = org.displayShortName
                pageBinding.tvDetailOrgName.text = org.name
                pageBinding.tvDetailOrgName.setOnLongClickListener {
                    copyToClipboard("Org name", org.name)
                    true
                }

                val subtitle = if (org.sector == JobSector.PRIVATE) {
                    listOfNotNull(
                        org.ageText?.let { if (it.contains("age", true)) it else "Age $it" },
                        org.locationText,
                        org.experienceText
                    ).joinToString(" • ")
                } else {
                    org.nameBn?.trim().orEmpty()
                }

                if (subtitle.isNotEmpty()) {
                    pageBinding.tvDetailOrgNameBn.visibility = View.VISIBLE
                    pageBinding.tvDetailOrgNameBn.text = subtitle
                    pageBinding.tvDetailOrgNameBn.setOnLongClickListener {
                        val label = if (org.sector == JobSector.PRIVATE) "Job info" else "Org name (BN)"
                        copyToClipboard(label, subtitle)
                        true
                    }
                } else {
                    pageBinding.tvDetailOrgNameBn.visibility = View.GONE
                    pageBinding.tvDetailOrgNameBn.setOnLongClickListener(null)
                }

                val showTime = org.sector == JobSector.GOVT && org.govtSource == GovtSource.TELETALK
                val fullDate = DeadlineUtils.formatFullDate(org.deadlineDateIso, includeTime = showTime)
                val badge = DeadlineUtils.formatDaysLeftBadge(org.deadlineDateIso)
                pageBinding.tvDetailDeadline.text = "Deadline: $fullDate • $badge"

                val hasResponsibilities = org.posts.any { !it.responsibilitiesText.isNullOrBlank() }
                val hasRequirements = org.posts.any { !it.requirementsText.isNullOrBlank() }
                val hasExtraTabs = hasResponsibilities || hasRequirements

                pageBinding.tvPostsHeader.text = if (hasExtraTabs) {
                    "Posts & Vacancies (${org.posts.size})"
                } else {
                    "POSTS & VACANCIES (${org.posts.size})"
                }
                val favIds = FirebaseFavoritesSync.getFavoritePostIdsForOrg(org.sector, org.id)
                updatePostsList(org, favIds)

                if (hasExtraTabs) {
                    pageBinding.tabDetailResponsibilities.visibility =
                        if (hasResponsibilities) View.VISIBLE else View.GONE
                    pageBinding.tabDetailRequirements.visibility =
                        if (hasRequirements) View.VISIBLE else View.GONE

                    if (activeTab == DetailTab.RESPONSIBILITIES && !hasResponsibilities) {
                        activeTab = DetailTab.POSTS
                    } else if (activeTab == DetailTab.REQUIREMENTS && !hasRequirements) {
                        activeTab = DetailTab.POSTS
                    }
                } else {
                    pageBinding.tabDetailResponsibilities.visibility = View.GONE
                    pageBinding.tabDetailRequirements.visibility = View.GONE
                    activeTab = DetailTab.POSTS
                }
                renderActiveTab(hasExtraTabs)

                val pdfUrl = org.circularPdfUrl
                if (org.sector == JobSector.PRIVATE && pdfUrl == null) {
                    pageBinding.btnOpenCircular.visibility = View.GONE
                } else {
                    pageBinding.btnOpenCircular.visibility = View.VISIBLE
                    pageBinding.btnOpenCircular.isEnabled = pdfUrl != null
                    pageBinding.btnOpenCircular.alpha = if (pdfUrl != null) 1f else 0.5f
                    pageBinding.btnOpenCircular.setOnClickListener {
                        if (pdfUrl != null) {
                            openPdfInApp(pdfUrl, "Job Circular", org.displayShortName)
                        } else {
                            Toast.makeText(requireContext(), "No circular PDF listed", Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                val portalUrl = normalizeExternalUrl(org.applicationSite ?: org.website)
                pageBinding.btnApplyOnline.isEnabled = portalUrl != null
                pageBinding.btnApplyOnline.alpha = if (portalUrl != null) 1f else 0.5f
                pageBinding.btnApplyOnline.setOnClickListener {
                    if (portalUrl != null) {
                        openUrl(portalUrl)
                    }
                }
                pageBinding.btnApplyOnline.setOnLongClickListener {
                    if (portalUrl != null) {
                        copyToClipboard("Portal URL", portalUrl)
                        true
                    } else {
                        false
                    }
                }
            }

            private fun selectTab(tab: DetailTab) {
                if (activeTab == tab) return
                val org = currentOrg ?: return
                val hasExtraTabs = org.posts.any {
                    !it.responsibilitiesText.isNullOrBlank() || !it.requirementsText.isNullOrBlank()
                }
                if (!hasExtraTabs && tab != DetailTab.POSTS) return
                activeTab = tab
                renderActiveTab(hasExtraTabs, animate = true)
                binding.root.requestLayout()
            }

            private fun renderActiveTab(hasExtraTabs: Boolean, animate: Boolean = false) {
                val ctx = context ?: return
                if (hasExtraTabs) {
                    styleTab(pageBinding.tvPostsHeader, activeTab == DetailTab.POSTS)
                    styleTab(pageBinding.tabDetailResponsibilities, activeTab == DetailTab.RESPONSIBILITIES)
                    styleTab(pageBinding.tabDetailRequirements, activeTab == DetailTab.REQUIREMENTS)
                } else {
                    pageBinding.tvPostsHeader.background = null
                    pageBinding.tvPostsHeader.setTextColor(ContextCompat.getColor(ctx, R.color.cf_text_secondary))
                    pageBinding.tvPostsHeader.setTypeface(null, Typeface.BOLD)
                }

                val org = currentOrg ?: return
                val targetView: View = when (activeTab) {
                    DetailTab.POSTS -> {
                        pageBinding.rvPosts.visibility = View.VISIBLE
                        pageBinding.scrollDetailSection.visibility = View.GONE
                        pageBinding.rvPosts
                    }
                    DetailTab.RESPONSIBILITIES -> {
                        pageBinding.rvPosts.visibility = View.GONE
                        pageBinding.scrollDetailSection.visibility = View.VISIBLE
                        pageBinding.tvDetailSectionBody.text =
                            buildSectionText(org.posts) { it.responsibilitiesText }
                        pageBinding.scrollDetailSection.scrollTo(0, 0)
                        pageBinding.scrollDetailSection
                    }
                    DetailTab.REQUIREMENTS -> {
                        pageBinding.rvPosts.visibility = View.GONE
                        pageBinding.scrollDetailSection.visibility = View.VISIBLE
                        pageBinding.tvDetailSectionBody.text =
                            buildSectionText(org.posts) { it.requirementsText }
                        pageBinding.scrollDetailSection.scrollTo(0, 0)
                        pageBinding.scrollDetailSection
                    }
                }
                if (animate) {
                    targetView.alpha = 0f
                    targetView.animate().alpha(1f).setDuration(160L).start()
                }
            }
        }
    }

    private fun sortPostsWithFavoritesFirst(
        posts: List<JobPost>,
        favoritePostIds: Set<Int>
    ): List<JobPost> {
        val byVacancy = JobRepository.sortPostsByVacancyDescending(posts)
        if (favoritePostIds.isEmpty()) return byVacancy
        return byVacancy.sortedByDescending { favoritePostIds.contains(it.id) }
    }

    private fun buildSectionText(
        posts: List<JobPost>,
        selector: (JobPost) -> String?
    ): CharSequence {
        val entries = posts.mapNotNull { post ->
            val content = selector(post)?.trim().orEmpty()
            if (content.isEmpty()) null else post.jobTitle to content
        }
        if (entries.isEmpty()) return "Not specified."

        val ssb = SpannableStringBuilder()
        entries.forEachIndexed { idx, (title, body) ->
            if (idx > 0) ssb.append("\n\n")
            if (entries.size > 1) {
                val start = ssb.length
                ssb.append(title).append("\n")
                ssb.setSpan(
                    StyleSpan(Typeface.BOLD),
                    start,
                    start + title.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            ssb.append(body)
        }
        return ssb
    }

    private fun styleTab(tab: TextView, selected: Boolean) {
        val ctx = context ?: return
        if (selected) {
            tab.setBackgroundResource(R.drawable.bg_cf_pill_neutral)
            tab.setTextColor(ContextCompat.getColor(ctx, R.color.cf_text_primary))
            tab.setTypeface(null, Typeface.BOLD)
        } else {
            tab.setBackgroundResource(R.drawable.bg_cf_button_outline)
            tab.setTextColor(ContextCompat.getColor(ctx, R.color.cf_text_secondary))
            tab.setTypeface(null, Typeface.NORMAL)
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(requireContext(), "Copied $label", Toast.LENGTH_SHORT).show()
    }

    private fun normalizeExternalUrl(url: String?): String? {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return null
        return if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) {
            clean
        } else {
            "https://$clean"
        }
    }

    private fun openPdfInApp(pdfUrl: String, title: String, orgShortName: String) {
        startActivity(PdfViewerActivity.createIntent(requireContext(), pdfUrl, title, orgShortName))
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(requireContext(), "Could not open link", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
