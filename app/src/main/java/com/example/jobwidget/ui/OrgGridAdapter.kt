package com.example.jobwidget.ui

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.jobwidget.R
import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.GovtSource
import com.example.jobwidget.data.JobSector
import com.example.jobwidget.databinding.ItemOrgBoxBinding

class OrgGridAdapter(
    private val onOrgClick: (GovtOrg) -> Unit,
    private val onPdfClick: (GovtOrg) -> Unit,
    private val onOrgLongClick: (GovtOrg) -> Unit = {}
) : ListAdapter<GovtOrg, OrgGridAdapter.OrgViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): OrgViewHolder {
        val binding = ItemOrgBoxBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return OrgViewHolder(binding)
    }

    override fun onBindViewHolder(holder: OrgViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class OrgViewHolder(
        private val binding: ItemOrgBoxBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(org: GovtOrg) {
            val ctx = binding.root.context
            binding.tvShortName.text = org.displayShortName

            if (org.sector == JobSector.PRIVATE) {
                val metaParts = listOfNotNull(
                    org.ageText?.let { if (it.contains("age", true)) it else "Age $it" },
                    org.locationText,
                    org.experienceText
                )
                if (metaParts.isNotEmpty()) {
                    val ssb = SpannableStringBuilder(org.name)
                    val start = ssb.length
                    ssb.append("  •  ").append(metaParts.joinToString(" • "))
                    ssb.setSpan(
                        ForegroundColorSpan(ContextCompat.getColor(ctx, R.color.cf_text_muted)),
                        start,
                        ssb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    ssb.setSpan(
                        RelativeSizeSpan(0.84f),
                        start,
                        ssb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    binding.tvOrgName.maxLines = 3
                    binding.tvOrgName.text = ssb
                } else {
                    binding.tvOrgName.maxLines = 2
                    binding.tvOrgName.text = org.name
                }
            } else {
                binding.tvOrgName.maxLines = 2
                binding.tvOrgName.text = org.name
            }

            val postCount = org.posts.size
            binding.tvPostCount.text = if (postCount == 1) "1 post" else "$postCount posts"

            val isPublishedNoticeOnly = org.sector == JobSector.GOVT && org.deadlineDateIso == null
            if (isPublishedNoticeOnly) {
                binding.tvDeadlineDate.text = DeadlineUtils.formatShortDate(org.jobCreatedAt)
                binding.tvDaysBadge.text = if (org.jobCreatedAt.isNullOrBlank()) "Circular" else "Notice"
                binding.ivStatusCloud.visibility = View.GONE
                binding.tvDaysBadge.setTextColor(ContextCompat.getColor(ctx, R.color.cf_blue))
            } else {
                val showTime = org.sector == JobSector.GOVT && org.govtSource == GovtSource.TELETALK
                binding.tvDeadlineDate.text = DeadlineUtils.formatShortDate(
                    org.deadlineDateIso,
                    includeTime = showTime
                )

                val daysLeft = DeadlineUtils.daysRemaining(org.deadlineDateIso)
                val badgeText = DeadlineUtils.formatDaysLeftBadge(org.deadlineDateIso)
                binding.tvDaysBadge.text = badgeText

                val inCurrentMonth = DeadlineUtils.isInCurrentMonth(org.deadlineDateIso)
                when {
                    daysLeft != null && daysLeft < 0 -> {
                        binding.ivStatusCloud.visibility = View.GONE
                        binding.tvDaysBadge.setTextColor(ContextCompat.getColor(ctx, R.color.cf_text_muted))
                    }
                    daysLeft != null && daysLeft <= 3 -> {
                        binding.ivStatusCloud.visibility = View.VISIBLE
                        binding.tvDaysBadge.setTextColor(ContextCompat.getColor(ctx, R.color.cf_red))
                    }
                    inCurrentMonth -> {
                        binding.ivStatusCloud.visibility = View.VISIBLE
                        binding.tvDaysBadge.setTextColor(ContextCompat.getColor(ctx, R.color.cf_text_primary))
                    }
                    daysLeft != null -> {
                        binding.ivStatusCloud.visibility = View.GONE
                        binding.tvDaysBadge.setTextColor(ContextCompat.getColor(ctx, R.color.cf_text_secondary))
                    }
                    else -> {
                        binding.ivStatusCloud.visibility = View.GONE
                        binding.tvDaysBadge.setTextColor(ContextCompat.getColor(ctx, R.color.cf_text_muted))
                    }
                }
            }

            val hasPdf = org.circularPdfUrl != null
            binding.tvPdfBadge.visibility = if (hasPdf) View.VISIBLE else View.GONE
            binding.tvPdfBadge.setOnClickListener { onPdfClick(org) }

            binding.root.setOnClickListener { onOrgClick(org) }
            binding.root.setOnLongClickListener {
                onOrgLongClick(org)
                true
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<GovtOrg>() {
        override fun areItemsTheSame(oldItem: GovtOrg, newItem: GovtOrg): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: GovtOrg, newItem: GovtOrg): Boolean = oldItem == newItem
    }
}
