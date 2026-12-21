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
import com.example.jobwidget.R
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.GovtSource
import com.example.jobwidget.data.JobRepository
import com.example.jobwidget.data.JobSector
import com.example.jobwidget.databinding.BottomSheetOrgDetailBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.launch

class OrgDetailBottomSheet : BottomSheetDialogFragment() {

    private enum class DetailTab { POSTS, RESPONSIBILITIES, REQUIREMENTS }

    private var _binding: BottomSheetOrgDetailBinding? = null
    private val binding get() = _binding!!

    private val repository = JobRepository()
    private lateinit var postAdapter: PostVacancyAdapter
    private var currentOrg: GovtOrg? = null
    private var activeTab: DetailTab = DetailTab.POSTS

    var onOrgUpdated: ((GovtOrg) -> Unit)? = null

    companion object {
        private const val ARG_ORG_ID = "arg_org_id"
        private const val ARG_SECTOR = "arg_sector"

        fun newInstance(orgId: Int, sector: JobSector = JobSector.GOVT): OrgDetailBottomSheet {
            return OrgDetailBottomSheet().apply {
                arguments = Bundle().apply {
                    putInt(ARG_ORG_ID, orgId)
                    putString(ARG_SECTOR, sector.name)
                }
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetOrgDetailBinding.inflate(inflater, container, false)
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
        val org = AppPreferences.loadCachedOrgs(requireContext(), sector).firstOrNull { it.id == orgId }
        if (org == null) {
            dismissAllowingStateLoss()
            return
        }
        currentOrg = org

        postAdapter = PostVacancyAdapter(
            onPostClick = { post ->
                val postPdf = DeadlineUtils.formatMediaUrl(post.advertisementFile) ?: currentOrg?.circularPdfUrl
                if (postPdf != null) {
                    openPdfInApp(postPdf, post.jobTitle, currentOrg?.displayShortName ?: "GOVT")
                } else {
                    val site = post.applicationSite ?: currentOrg?.applicationSite
                    if (site != null) openUrl(site)
                }
            },
            onPostLongClick = { post ->
                copyToClipboard("Post name", post.jobTitle)
            }
        )

        binding.rvPosts.layoutManager = LinearLayoutManager(requireContext())
        binding.rvPosts.adapter = postAdapter
        binding.scrollDetailSection.setOnTouchListener { v, _ ->
            v.parent?.requestDisallowInterceptTouchEvent(true)
            false
        }

        val basePostsBottom = binding.rvPosts.paddingBottom
        val baseScrollBottom = binding.scrollDetailSection.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bottomInset = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            binding.rvPosts.setPadding(
                binding.rvPosts.paddingLeft,
                binding.rvPosts.paddingTop,
                binding.rvPosts.paddingRight,
                basePostsBottom + bottomInset
            )
            binding.scrollDetailSection.setPadding(
                binding.scrollDetailSection.paddingLeft,
                binding.scrollDetailSection.paddingTop,
                binding.scrollDetailSection.paddingRight,
                baseScrollBottom + bottomInset
            )
            insets
        }

        binding.tvPostsHeader.setOnClickListener { selectTab(DetailTab.POSTS) }
        binding.tabDetailResponsibilities.setOnClickListener { selectTab(DetailTab.RESPONSIBILITIES) }
        binding.tabDetailRequirements.setOnClickListener { selectTab(DetailTab.REQUIREMENTS) }

        renderOrg(org)

        val needsDetailsFetch = if (org.sector == JobSector.PRIVATE) {
            org.posts.any {
                !it.detailsLoaded ||
                    (it.responsibilitiesText.isNullOrBlank() && it.requirementsText.isNullOrBlank())
            }
        } else {
            org.posts.any { !it.detailsLoaded }
        }
        if (needsDetailsFetch) {
            binding.progressPosts.visibility = View.VISIBLE
            viewLifecycleOwner.lifecycleScope.launch {
                val updated = repository.loadAllPostVacanciesForOrg(requireContext(), org)
                currentOrg = updated
                if (_binding != null) {
                    binding.progressPosts.visibility = View.GONE
                    renderOrg(updated)
                }
                onOrgUpdated?.invoke(updated)
            }
        }
    }

    private fun renderOrg(org: GovtOrg) {
        binding.tvDetailShortName.text = org.displayShortName
        binding.tvDetailOrgName.text = org.name
        binding.tvDetailOrgName.setOnLongClickListener {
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
            binding.tvDetailOrgNameBn.visibility = View.VISIBLE
            binding.tvDetailOrgNameBn.text = subtitle
            binding.tvDetailOrgNameBn.setOnLongClickListener {
                val label = if (org.sector == JobSector.PRIVATE) "Job info" else "Org name (BN)"
                copyToClipboard(label, subtitle)
                true
            }
        } else {
            binding.tvDetailOrgNameBn.visibility = View.GONE
            binding.tvDetailOrgNameBn.setOnLongClickListener(null)
        }

        val showTime = org.sector == JobSector.GOVT && org.govtSource == GovtSource.TELETALK
        val fullDate = DeadlineUtils.formatFullDate(org.deadlineDateIso, includeTime = showTime)
        val badge = DeadlineUtils.formatDaysLeftBadge(org.deadlineDateIso)
        binding.tvDetailDeadline.text = "Deadline: $fullDate • $badge"

        val hasResponsibilities = org.posts.any { !it.responsibilitiesText.isNullOrBlank() }
        val hasRequirements = org.posts.any { !it.requirementsText.isNullOrBlank() }
        val hasExtraTabs = hasResponsibilities || hasRequirements

        binding.tvPostsHeader.text = if (hasExtraTabs) {
            "Posts & Vacancies (${org.posts.size})"
        } else {
            "POSTS & VACANCIES (${org.posts.size})"
        }
        postAdapter.submitList(JobRepository.sortPostsByVacancyDescending(org.posts))

        if (hasExtraTabs) {
            binding.tabDetailResponsibilities.visibility = if (hasResponsibilities) View.VISIBLE else View.GONE
            binding.tabDetailRequirements.visibility = if (hasRequirements) View.VISIBLE else View.GONE

            if (activeTab == DetailTab.RESPONSIBILITIES && !hasResponsibilities) {
                activeTab = DetailTab.POSTS
            } else if (activeTab == DetailTab.REQUIREMENTS && !hasRequirements) {
                activeTab = DetailTab.POSTS
            }
        } else {
            binding.tabDetailResponsibilities.visibility = View.GONE
            binding.tabDetailRequirements.visibility = View.GONE
            activeTab = DetailTab.POSTS
        }
        renderActiveTab(hasExtraTabs)

        val pdfUrl = org.circularPdfUrl
        if (org.sector == JobSector.PRIVATE && pdfUrl == null) {
            binding.btnOpenCircular.visibility = View.GONE
        } else {
            binding.btnOpenCircular.visibility = View.VISIBLE
            binding.btnOpenCircular.isEnabled = pdfUrl != null
            binding.btnOpenCircular.alpha = if (pdfUrl != null) 1f else 0.5f
            binding.btnOpenCircular.setOnClickListener {
                if (pdfUrl != null) {
                    openPdfInApp(pdfUrl, "Job Circular", org.displayShortName)
                } else {
                    Toast.makeText(requireContext(), "No circular PDF listed", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val portalUrl = normalizeExternalUrl(org.applicationSite ?: org.website)
        binding.btnApplyOnline.isEnabled = portalUrl != null
        binding.btnApplyOnline.alpha = if (portalUrl != null) 1f else 0.5f
        binding.btnApplyOnline.setOnClickListener {
            if (portalUrl != null) {
                openUrl(portalUrl)
            }
        }
        binding.btnApplyOnline.setOnLongClickListener {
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
    }

    private fun renderActiveTab(hasExtraTabs: Boolean, animate: Boolean = false) {
        val ctx = context ?: return
        if (hasExtraTabs) {
            styleTab(binding.tvPostsHeader, activeTab == DetailTab.POSTS)
            styleTab(binding.tabDetailResponsibilities, activeTab == DetailTab.RESPONSIBILITIES)
            styleTab(binding.tabDetailRequirements, activeTab == DetailTab.REQUIREMENTS)
        } else {
            binding.tvPostsHeader.background = null
            binding.tvPostsHeader.setTextColor(ContextCompat.getColor(ctx, R.color.cf_text_secondary))
            binding.tvPostsHeader.setTypeface(null, Typeface.BOLD)
        }

        val org = currentOrg ?: return
        val targetView: View = when (activeTab) {
            DetailTab.POSTS -> {
                binding.rvPosts.visibility = View.VISIBLE
                binding.scrollDetailSection.visibility = View.GONE
                binding.rvPosts
            }
            DetailTab.RESPONSIBILITIES -> {
                binding.rvPosts.visibility = View.GONE
                binding.scrollDetailSection.visibility = View.VISIBLE
                binding.tvDetailSectionBody.text = buildSectionText(org.posts) { it.responsibilitiesText }
                binding.scrollDetailSection.scrollTo(0, 0)
                binding.scrollDetailSection
            }
            DetailTab.REQUIREMENTS -> {
                binding.rvPosts.visibility = View.GONE
                binding.scrollDetailSection.visibility = View.VISIBLE
                binding.tvDetailSectionBody.text = buildSectionText(org.posts) { it.requirementsText }
                binding.scrollDetailSection.scrollTo(0, 0)
                binding.scrollDetailSection
            }
        }
        if (animate) {
            targetView.alpha = 0f
            targetView.animate().alpha(1f).setDuration(160L).start()
        }
    }

    private fun buildSectionText(
        posts: List<com.example.jobwidget.data.JobPost>,
        selector: (com.example.jobwidget.data.JobPost) -> String?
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
        startActivity(
            PdfViewerActivity.createIntent(
                context = requireContext(),
                pdfUrl = pdfUrl,
                title = title,
                orgShortName = orgShortName
            )
        )
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(requireContext(), "Cannot open: $url", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
