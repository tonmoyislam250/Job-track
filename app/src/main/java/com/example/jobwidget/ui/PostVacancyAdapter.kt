package com.example.jobwidget.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.jobwidget.R
import com.example.jobwidget.data.JobPost
import com.example.jobwidget.databinding.ItemPostVacancyBinding

class PostVacancyAdapter(
    private val onPostClick: (JobPost) -> Unit,
    private val onPostLongClick: (JobPost) -> Unit = {},
    private val onFavoriteClick: (JobPost) -> Unit = {}
) : RecyclerView.Adapter<PostVacancyAdapter.PostViewHolder>() {

    private var items: List<JobPost> = emptyList()
    private var favoritePostIds: Set<Int> = emptySet()

    fun submitPosts(posts: List<JobPost>, favIds: Set<Int>) {
        items = posts
        favoritePostIds = favIds
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PostViewHolder {
        val binding = ItemPostVacancyBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return PostViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PostViewHolder, position: Int) {
        holder.bind(items[position])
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

            val isFav = favoritePostIds.contains(post.id)
            binding.btnFavoritePost.setImageResource(
                if (isFav) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_border
            )
            binding.btnFavoritePost.setColorFilter(
                ContextCompat.getColor(
                    binding.root.context,
                    if (isFav) R.color.cf_red else R.color.cf_text_muted
                )
            )
            binding.btnFavoritePost.setOnClickListener {
                binding.btnFavoritePost.animate().cancel()
                binding.btnFavoritePost.scaleX = 0.75f
                binding.btnFavoritePost.scaleY = 0.75f
                binding.btnFavoritePost.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(240L)
                    .setInterpolator(OvershootInterpolator(2.2f))
                    .start()
                onFavoriteClick(post)
            }

            binding.root.setOnClickListener { onPostClick(post) }
            binding.root.setOnLongClickListener {
                onPostLongClick(post)
                true
            }
        }
    }
}
