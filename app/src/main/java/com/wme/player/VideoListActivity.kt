package com.wme.player

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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
    private lateinit var resume: ResumeStore
    private var loaded = false
    private var allVideos: List<VideoItem> = emptyList() // unsorted, as loaded

    /** Back while selecting stops selecting instead of closing the screen. */
    private val stopSelectingOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = adapter.stopSelecting()
    }

    /** Work to run after the user allows a change in the system dialog. */
    private var afterGrant: (() -> Unit)? = null

    private val askWrite =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val action = afterGrant
            afterGrant = null
            if (result.resultCode == Activity.RESULT_OK) action?.invoke()
        }

    private val askLegacyWrite =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val action = afterGrant
            afterGrant = null
            if (granted) action?.invoke() else toast("Permission needed to change files")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityVideoListBinding.inflate(layoutInflater)
        setContentView(b.root)
        resume = ResumeStore(this)
        b.folderName.text = intent.getStringExtra(EXTRA_BUCKET_NAME) ?: getString(R.string.app_name)
        b.btnBack.setOnClickListener { finish() }

        adapter = VideoAdapter(
            lifecycleScope,
            resume,
            onClick = { index -> if (index >= 0) PlayerActivity.start(this, adapter.items, index) },
            onMore = { index -> adapter.items.getOrNull(index)?.let { showVideoMenu(it) } },
            onSelectionChanged = { count -> updateHeader(count) },
        )
        b.list.adapter = adapter
        applyViewMode()
        onBackPressedDispatcher.addCallback(this, stopSelectingOnBack)

        b.btnSort.setOnClickListener { showSortSheet() }
        b.btnView.setOnClickListener {
            AppSettings.setGridView(this, !AppSettings.gridView(this))
            applyViewMode()
        }
        b.btnSelect.setOnClickListener { adapter.startSelecting(-1) } // start with nothing selected
        b.btnCloseSelect.setOnClickListener { adapter.stopSelecting() }
        b.btnSelectAll.setOnClickListener { adapter.selectAll() }
        b.btnDeleteSelected.setOnClickListener {
            val chosen = adapter.selectedItems
            if (chosen.isEmpty()) toast("Tap videos to select them") else confirmDelete(chosen)
        }
        load()
    }

    // ---------------------------------------------------------------- list / grid, sort, selection

    private fun applyViewMode() {
        val grid = AppSettings.gridView(this)
        val columns = if (resources.configuration.screenWidthDp >= 600) 3 else 2
        b.list.layoutManager = if (grid) GridLayoutManager(this, columns) else LinearLayoutManager(this)
        val pad = if (grid) (10 * resources.displayMetrics.density).toInt() else 0
        b.list.setPadding(pad, b.list.paddingTop, pad, b.list.paddingBottom)
        adapter.grid = grid
        // The button shows what a tap switches to.
        b.btnView.setImageResource(if (grid) R.drawable.ic_view_list else R.drawable.ic_view_grid)
        b.btnView.contentDescription = getString(if (grid) R.string.list_view else R.string.grid_view)
    }

    private fun showSortSheet() {
        val current = AppSettings.sortMode(this)
        OptionSheet.show(
            this, getString(R.string.sort_by),
            AppSettings.SORT_NAMES.mapIndexed { i, n -> OptionSheet.Option(n, selected = i == current) },
        ) { which ->
            AppSettings.setSortMode(this, which)
            showVideos()
            b.list.scrollToPosition(0)
        }
    }

    private fun showVideos() {
        adapter.items = AppSettings.sorted(allVideos, AppSettings.sortMode(this))
        val count = if (allVideos.size == 1) "1 video" else "${allVideos.size} videos"
        b.folderCount.text = "$count · ${AppSettings.SORT_NAMES[AppSettings.sortMode(this)]}"
    }

    private fun updateHeader(selectedCount: Int) {
        val selecting = adapter.selecting
        b.headerNormal.visibility = if (selecting) View.GONE else View.VISIBLE
        b.headerSelect.visibility = if (selecting) View.VISIBLE else View.GONE
        b.selectCount.text = "$selectedCount selected"
        stopSelectingOnBack.isEnabled = selecting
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
            allVideos = videos
            showVideos()
            loaded = true
            if (videos.isEmpty()) finish() // the last video was deleted
        }
    }

    // ---------------------------------------------------------------- rename / delete

    private fun showVideoMenu(video: VideoItem) {
        OptionSheet.show(
            this,
            video.name,
            listOf(
                OptionSheet.Option("Rename", icon = R.drawable.ic_edit),
                OptionSheet.Option("Delete", "Remove this file from the phone", icon = R.drawable.ic_delete),
            ),
        ) { which ->
            when (which) {
                0 -> showRenameDialog(video)
                1 -> confirmDelete(listOf(video))
            }
        }
    }

    private fun showRenameDialog(video: VideoItem) {
        val ext = video.name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        val base = video.name.removeSuffix(ext)
        val input = EditText(this).apply {
            setText(base)
            setSelection(base.length)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Rename video")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Rename") { _, _ ->
                val newBase = input.text.toString().trim()
                when {
                    newBase.isEmpty() -> toast("Name cannot be empty")
                    newBase.any { it in "/\\:*?\"<>|" } -> toast("Name cannot have / \\ : * ? \" < > |")
                    newBase == base -> Unit
                    adapter.items.any { it.name.equals(newBase + ext, ignoreCase = true) } ->
                        toast("A video with this name already exists")
                    else -> rename(video, newBase + ext)
                }
            }
            .create()
        // Open the keyboard straight away.
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun confirmDelete(videos: List<VideoItem>) {
        // On Android 11+ the system shows its own confirm dialog, so we skip ours.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            delete(videos)
            return
        }
        val what = if (videos.size == 1) "\"${videos[0].name}\"" else "${videos.size} videos"
        MaterialAlertDialogBuilder(this)
            .setTitle(if (videos.size == 1) "Delete video?" else "Delete ${videos.size} videos?")
            .setMessage("$what will be removed from the phone. This cannot be undone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ -> delete(videos) }
            .show()
    }

    private fun rename(video: VideoItem, newName: String) {
        val work = {
            runFileJob("Renamed", "Could not rename") {
                MediaRepository.rename(this, video, newName)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            afterGrant = work
            val sender = MediaStore.createWriteRequest(contentResolver, listOf(video.uri)).intentSender
            askWrite.launch(IntentSenderRequest.Builder(sender).build())
        } else {
            withLegacyAccess { work() }
        }
    }

    private fun delete(videos: List<VideoItem>) {
        val forget = {
            videos.forEach {
                resume.clear(it.uri.toString())
                ThumbnailLoader.forget(it.id)
            }
        }
        val doneText = if (videos.size == 1) "Deleted" else "Deleted ${videos.size} videos"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // One system dialog for all files; the system deletes them after the user says yes.
            afterGrant = {
                forget()
                adapter.stopSelecting()
                toast(doneText)
                load()
            }
            val sender = MediaStore.createDeleteRequest(contentResolver, videos.map { it.uri }).intentSender
            askWrite.launch(IntentSenderRequest.Builder(sender).build())
        } else {
            withLegacyAccess {
                adapter.stopSelecting()
                runFileJob(doneText, "Could not delete") {
                    videos.forEach { MediaRepository.delete(this, it) }
                    forget()
                }
            }
        }
    }

    /** Android 8-9 need the old storage permission. Android 10 asks per file (see runFileJob). */
    private fun withLegacyAccess(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            action()
            return
        }
        val perm = Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else {
            afterGrant = action
            askLegacyWrite.launch(perm)
        }
    }

    /** Runs a file change off the main thread, then reloads the list. */
    private fun runFileJob(okText: String?, failText: String, job: () -> Unit) {
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) { runCatching { job() }.exceptionOrNull() }
            if (error == null) {
                okText?.let { toast(it) }
                load()
            } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && error is RecoverableSecurityException) {
                // Android 10: ask the user once for this file, then try again.
                afterGrant = { runFileJob(okText, failText, job) }
                askWrite.launch(IntentSenderRequest.Builder(error.userAction.actionIntent.intentSender).build())
            } else {
                toast("$failText: ${error.message ?: "unknown error"}")
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}
