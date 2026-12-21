package com.wme.player

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.wme.player.databinding.ItemContinueBinding
import com.wme.player.databinding.ItemFolderBinding
import com.wme.player.databinding.ItemVideoBinding
import com.wme.player.databinding.ItemVideoGridBinding
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Loads a video thumbnail into an ImageView, with cache and recycling check. */
fun bindThumb(scope: CoroutineScope, view: ImageView, video: VideoItem) {
    view.tag = video.id
    val cached = ThumbnailLoader.cached(video.id)
    if (cached != null) {
        view.setImageBitmap(cached)
        return
    }
    view.setImageDrawable(null)
    val ctx = view.context.applicationContext
    scope.launch {
        val bmp = withContext(Dispatchers.IO) { ThumbnailLoader.load(ctx, video) }
        if (bmp != null && view.tag == video.id) view.setImageBitmap(bmp)
    }
}

class FolderAdapter(private val onClick: (FolderItem) -> Unit) :
    RecyclerView.Adapter<FolderAdapter.VH>() {

    class VH(val b: ItemFolderBinding) : RecyclerView.ViewHolder(b.root)

    var items: List<FolderItem> = emptyList()
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            field = value; notifyDataSetChanged()
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemFolderBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val f = items[position]
        holder.b.name.text = f.name
        holder.b.count.text = if (f.count == 1) "1 video" else "${f.count} videos"
        holder.b.root.setOnClickListener { onClick(f) }
    }
}

class ContinueItem(val video: VideoItem, val position: Long, val duration: Long)

class ContinueAdapter(
    private val scope: CoroutineScope,
    private val onClick: (ContinueItem) -> Unit,
) : RecyclerView.Adapter<ContinueAdapter.VH>() {

    class VH(val b: ItemContinueBinding) : RecyclerView.ViewHolder(b.root)

    var items: List<ContinueItem> = emptyList()
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            field = value; notifyDataSetChanged()
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemContinueBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]
        val b = holder.b
        b.title.text = c.video.name
        val left = (c.duration - c.position).coerceAtLeast(0)
        b.info.text = "${formatTime(left)} left"
        b.progress.progress = if (c.duration > 0) (c.position * 1000 / c.duration).toInt() else 0
        bindThumb(scope, b.thumb, c.video)
        b.root.setOnClickListener { onClick(c) }
    }
}

/**
 * Videos in one folder, as a list or as a grid. Long press starts selecting;
 * while selecting, a tap adds or removes a video.
 */
class VideoAdapter(
    private val scope: CoroutineScope,
    private val resume: ResumeStore,
    private val onClick: (Int) -> Unit,
    private val onMore: (Int) -> Unit,
    private val onSelectionChanged: (Int) -> Unit,
) : RecyclerView.Adapter<VideoAdapter.VH>() {

    /** The views both layouts have. */
    class VH(
        root: View,
        val thumb: ImageView,
        val check: ImageView,
        val duration: TextView,
        val progress: LinearProgressIndicator,
        val title: TextView,
        val info: TextView,
        val watched: TextView?,
        val more: View,
    ) : RecyclerView.ViewHolder(root)

    var grid = false
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            field = value; notifyDataSetChanged()
        }

    var items: List<VideoItem> = emptyList()
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            field = value
            selected.retainAll(value.map { it.id }.toSet()) // forget deleted videos
            notifyDataSetChanged()
        }

    /** Ids of the selected videos. */
    val selected = linkedSetOf<Long>()
    var selecting = false
        private set

    val selectedItems get() = items.filter { it.id in selected }

    @SuppressLint("NotifyDataSetChanged")
    fun startSelecting(position: Int) {
        selecting = true
        items.getOrNull(position)?.let { selected += it.id }
        notifyDataSetChanged()
        onSelectionChanged(selected.size)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun stopSelecting() {
        selecting = false
        selected.clear()
        notifyDataSetChanged()
        onSelectionChanged(0)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun selectAll() {
        if (selected.size == items.size) selected.clear() else items.mapTo(selected) { it.id }
        notifyDataSetChanged()
        onSelectionChanged(selected.size)
    }

    private fun toggle(position: Int) {
        val v = items.getOrNull(position) ?: return
        if (!selected.remove(v.id)) selected += v.id
        notifyItemChanged(position)
        onSelectionChanged(selected.size)
    }

    override fun getItemViewType(position: Int) = if (grid) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 1) {
            val g = ItemVideoGridBinding.inflate(inflater, parent, false)
            VH(g.root, g.thumb, g.check, g.duration, g.progress, g.title, g.info, null, g.btnMore)
        } else {
            val l = ItemVideoBinding.inflate(inflater, parent, false)
            VH(l.root, l.thumb, l.check, l.duration, l.progress, l.title, l.info, l.watched, l.btnMore)
        }
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val v = items[position]
        holder.title.text = v.name
        holder.duration.text = formatTime(v.duration)
        holder.duration.visibility = if (v.duration > 0) View.VISIBLE else View.GONE

        val progress = resume.progress(v.uri.toString())
        val percent = ((progress ?: 0f) * 100).toInt()
        holder.progress.visibility = if (progress != null) View.VISIBLE else View.GONE
        holder.progress.progress = ((progress ?: 0f) * 1000).toInt()

        val ctx = holder.itemView.context
        if (v.size > 0) {
            // Grid has no separate "watched" line, so it goes after the size.
            holder.info.text = if (holder.watched == null && progress != null) {
                "${formatSize(v.size)} · $percent% watched"
            } else formatSize(v.size)
            holder.info.setTextColor(ctx.getColor(R.color.text_secondary))
        } else {
            // A broken copy (for example a share that did not finish). It cannot play.
            holder.info.text = "Empty file (0 bytes) · cannot play"
            holder.info.setTextColor(ctx.getColor(R.color.wme_error))
        }
        holder.watched?.let {
            it.visibility = if (progress != null) View.VISIBLE else View.GONE
            it.text = "$percent% watched"
        }

        val isSelected = v.id in selected
        holder.check.visibility = if (selecting) View.VISIBLE else View.GONE
        holder.check.setBackgroundResource(if (isSelected) R.drawable.bg_select_on else R.drawable.bg_select_off)
        holder.check.setImageResource(if (isSelected) R.drawable.ic_check else 0)
        if (isSelected) holder.itemView.setBackgroundResource(R.drawable.bg_item_selected)
        else holder.itemView.setBackgroundResource(selectableBackground(ctx))
        holder.more.visibility = if (selecting) View.INVISIBLE else View.VISIBLE

        bindThumb(scope, holder.thumb, v)
        holder.itemView.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (selecting) toggle(pos) else onClick(pos)
        }
        holder.itemView.setOnLongClickListener {
            val pos = holder.bindingAdapterPosition
            if (selecting) toggle(pos) else startSelecting(pos)
            true
        }
        holder.more.setOnClickListener { onMore(holder.bindingAdapterPosition) }
    }

    private fun selectableBackground(ctx: android.content.Context): Int {
        val out = android.util.TypedValue()
        ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
        return out.resourceId
    }
}
