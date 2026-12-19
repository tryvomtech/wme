package com.wme.player

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.wme.player.databinding.ActivityVideoListBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Videos inside one folder. */
class VideoListActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BUCKET_ID = "bucket_id"
        const val EXTRA_BUCKET_NAME = "bucket_name"
    }

    private lateinit var b: ActivityVideoListBinding
    private lateinit var adapter: VideoAdapter
    private var loaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityVideoListBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.folderName.text = intent.getStringExtra(EXTRA_BUCKET_NAME) ?: getString(R.string.app_name)
        b.btnBack.setOnClickListener { finish() }

        adapter = VideoAdapter(lifecycleScope, ResumeStore(this)) { index ->
            if (index >= 0) PlayerActivity.start(this, adapter.items, index)
        }
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter
        load()
    }

    override fun onResume() {
        super.onResume()
        // Refresh resume progress after coming back from the player.
        if (loaded) adapter.notifyItemRangeChanged(0, adapter.itemCount)
    }

    private fun load() {
        val bucketId = intent.getStringExtra(EXTRA_BUCKET_ID) ?: return finish()
        lifecycleScope.launch {
            val videos = withContext(Dispatchers.IO) {
                MediaRepository.loadVideos(this@VideoListActivity, bucketId)
            }
            adapter.items = videos
            b.folderCount.text = if (videos.size == 1) "1 video" else "${videos.size} videos"
            loaded = true
        }
    }
}
