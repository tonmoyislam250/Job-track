package com.example.jobwidget.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.jobwidget.R
import com.example.jobwidget.data.JobPost
import com.example.jobwidget.databinding.ItemPostVacancyBinding

class PostVacancyAdapter(
    private val onPostClick: (JobPost) -> Unit,
    private val onPostLongClick: (JobPost) -> Unit = {},
    private val onFavoriteClick: (JobPost) -> Unit = {}
) : RecyclerView.Adapter<PostVacancyAdapter.PostViewHolder>() {

    companion object {
        private const val PAYLOAD_FAVORITE = "payload_favorite"
    }

    private var items: List<JobPost> = emptyList()
    private var favoritePostIds: Set<Int> = emptySet()

    fun submitPosts(posts: List<JobPost>, favIds: Set<Int>, animateDiff: Boolean = false) {
        val oldItems = items
        val oldFavs = favoritePostIds
        items = posts
        favoritePostIds = favIds

        if (!animateDiff || oldItems.isEmpty()) {
            notifyDataSetChanged()
            return
        }

        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldItems.size
            override fun getNewListSize(): Int = posts.size

            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldItems[oldPos].id == posts[newPos].id

            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                val oldItem = oldItems[oldPos]
                val newItem = posts[newPos]
                return oldItem == newItem &&
                    oldFavs.contains(oldItem.id) == favIds.contains(newItem.id)
            }

            override fun getChangePayload(oldPos: Int, newPos: Int): Any? {
                val oldItem = oldItems[oldPos]
                val newItem = posts[newPos]
                if (oldItem == newItem &&
                    oldFavs.contains(oldItem.id) != favIds.contains(newItem.id)
                ) {
                    return PAYLOAD_FAVORITE
                }
                return null
            }
        })
        diff.dispatchUpdatesTo(this)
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

    override fun onBindViewHolder(
        holder: PostViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_FAVORITE)) {
            holder.bindFavoriteState(items[position], animate = true)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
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

            bindFavoriteState(post, animate = false)
            binding.btnFavoritePost.setOnClickListener {
                onFavoriteClick(post)
            }

            binding.root.setOnClickListener { onPostClick(post) }
            binding.root.setOnLongClickListener {
                onPostLongClick(post)
                true
            }
        }

        fun bindFavoriteState(post: JobPost, animate: Boolean) {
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
            if (animate) {
                binding.btnFavoritePost.animate().cancel()
                if (isFav) {
                    binding.btnFavoritePost.scaleX = 0.6f
                    binding.btnFavoritePost.scaleY = 0.6f
                    binding.btnFavoritePost.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(280L)
                        .setInterpolator(OvershootInterpolator(2.6f))
                        .start()
                } else {
                    binding.btnFavoritePost.scaleX = 1.15f
                    binding.btnFavoritePost.scaleY = 1.15f
                    binding.btnFavoritePost.animate()
                        .scaleX(0.75f)
                        .scaleY(0.75f)
                        .setDuration(100L)
                        .setInterpolator(DecelerateInterpolator())
                        .withEndAction {
                            binding.btnFavoritePost.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(140L)
                                .setInterpolator(DecelerateInterpolator())
                                .start()
                        }
                        .start()
                }
            } else {
                binding.btnFavoritePost.animate().cancel()
                binding.btnFavoritePost.scaleX = 1f
                binding.btnFavoritePost.scaleY = 1f
            }
        }
    }
}
