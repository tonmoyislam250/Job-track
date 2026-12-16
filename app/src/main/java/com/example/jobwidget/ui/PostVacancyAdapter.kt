package com.example.jobwidget.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.jobwidget.data.JobPost
import com.example.jobwidget.databinding.ItemPostVacancyBinding

class PostVacancyAdapter(
    private val onPostClick: (JobPost) -> Unit,
    private val onPostLongClick: (JobPost) -> Unit = {}
) : ListAdapter<JobPost, PostVacancyAdapter.PostViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PostViewHolder {
        val binding = ItemPostVacancyBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return PostViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PostViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class PostViewHolder(
        private val binding: ItemPostVacancyBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(post: JobPost) {
            binding.tvPostTitle.text = post.jobTitle

            val bn = post.jobTitleBn?.trim().orEmpty()
            if (bn.isNotEmpty()) {
                binding.tvPostTitleBn.visibility = View.VISIBLE
                binding.tvPostTitleBn.text = bn
            } else {
                binding.tvPostTitleBn.visibility = View.GONE
            }

            val meta = post.metaSubtitle?.trim().orEmpty()
            if (meta.isNotEmpty()) {
                binding.tvPostMeta.text = meta
            } else {
                val ageText = if (post.minAge != null && post.maxAge != null) {
                    " • Age ${post.minAge}–${post.maxAge}"
                } else {
                    ""
                }
                binding.tvPostMeta.text = "ID #${post.id}$ageText"
            }

            binding.tvVacancyCount.text = if (!post.detailsLoaded) {
                "…"
            } else {
                post.displayVacancy()
            }

            binding.root.setOnClickListener { onPostClick(post) }
            binding.root.setOnLongClickListener {
                onPostLongClick(post)
                true
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<JobPost>() {
        override fun areItemsTheSame(oldItem: JobPost, newItem: JobPost): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: JobPost, newItem: JobPost): Boolean = oldItem == newItem
    }
}
