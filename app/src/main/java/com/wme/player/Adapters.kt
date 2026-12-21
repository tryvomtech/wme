package com.wme.player

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import com.wme.player.databinding.ItemContinueBinding
import com.wme.player.databinding.ItemFolderBinding
import com.wme.player.databinding.ItemVideoBinding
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

class VideoAdapter(
    private val scope: CoroutineScope,
    private val resume: ResumeStore,
    private val onClick: (Int) -> Unit,
    private val onMore: (Int) -> Unit,
) : RecyclerView.Adapter<VideoAdapter.VH>() {

    class VH(val b: ItemVideoBinding) : RecyclerView.ViewHolder(b.root)

    var items: List<VideoItem> = emptyList()
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            field = value; notifyDataSetChanged()
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemVideoBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val v = items[position]
        val b = holder.b
        b.title.text = v.name
        if (v.size > 0) {
            b.info.text = formatSize(v.size)
            b.info.setTextColor(b.root.context.getColor(R.color.text_secondary))
        } else {
            // A broken copy (for example a share that did not finish). It cannot play.
            b.info.text = "Empty file (0 bytes) · cannot play"
            b.info.setTextColor(b.root.context.getColor(R.color.wme_error))
        }
        b.duration.text = formatTime(v.duration)
        b.duration.visibility = if (v.duration > 0) View.VISIBLE else View.GONE

        val progress = resume.progress(v.uri.toString())
        val started = progress != null
        b.progress.visibility = if (started) View.VISIBLE else View.GONE
        b.progress.progress = ((progress ?: 0f) * 1000).toInt()
        b.watched.visibility = if (started) View.VISIBLE else View.GONE
        b.watched.text = "${((progress ?: 0f) * 100).toInt()}% watched"

        bindThumb(scope, b.thumb, v)
        b.root.setOnClickListener { onClick(holder.bindingAdapterPosition) }
        b.root.setOnLongClickListener { onMore(holder.bindingAdapterPosition); true }
        b.btnMore.setOnClickListener { onMore(holder.bindingAdapterPosition) }
    }
}
