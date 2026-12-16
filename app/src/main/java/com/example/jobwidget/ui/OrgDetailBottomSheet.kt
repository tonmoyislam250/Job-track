package com.example.jobwidget.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.JobRepository
import com.example.jobwidget.data.JobSector
import com.example.jobwidget.databinding.BottomSheetOrgDetailBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.launch

class OrgDetailBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetOrgDetailBinding? = null
    private val binding get() = _binding!!

    private val repository = JobRepository()
    private lateinit var postAdapter: PostVacancyAdapter
    private var currentOrg: GovtOrg? = null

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

        val baseBottom = binding.rvPosts.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rvPosts) { v, insets ->
            val bottomInset = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + bottomInset)
            insets
        }

        renderOrg(org)

        val needsVacancyFetch = org.posts.any { !it.detailsLoaded }
        if (needsVacancyFetch) {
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

        val bn = org.nameBn?.trim().orEmpty()
        if (bn.isNotEmpty()) {
            binding.tvDetailOrgNameBn.visibility = View.VISIBLE
            binding.tvDetailOrgNameBn.text = bn
            binding.tvDetailOrgNameBn.setOnLongClickListener {
                copyToClipboard("Org name (BN)", bn)
                true
            }
        } else {
            binding.tvDetailOrgNameBn.visibility = View.GONE
            binding.tvDetailOrgNameBn.setOnLongClickListener(null)
        }

        val fullDate = DeadlineUtils.formatFullDate(org.deadlineDateIso)
        val badge = DeadlineUtils.formatDaysLeftBadge(org.deadlineDateIso)
        binding.tvDetailDeadline.text = "Deadline: $fullDate • $badge"

        binding.tvPostsHeader.text = "POSTS & VACANCIES (${org.posts.size})"
        postAdapter.submitList(org.posts)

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
