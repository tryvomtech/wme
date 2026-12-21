package com.wme.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.wme.player.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Home screen: Continue watching + folder grid. */
class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var resume: ResumeStore
    private var allVideos: List<VideoItem> = emptyList()

    private val folderAdapter = FolderAdapter { folder ->
        startActivity(
            Intent(this, VideoListActivity::class.java)
                .putExtra(VideoListActivity.EXTRA_BUCKET_ID, folder.bucketId)
                .putExtra(VideoListActivity.EXTRA_BUCKET_NAME, folder.name)
        )
    }
    private lateinit var continueAdapter: ContinueAdapter

    private val videoPermission =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private val requestPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    private val openDocument =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        resume = ResumeStore(this)

        // "wme." with a blue dot.
        val logo = SpannableString("wme.")
        logo.setSpan(ForegroundColorSpan(getColor(R.color.wme_blue)), 3, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        b.logo.text = logo

        continueAdapter = ContinueAdapter(lifecycleScope) { c ->
            // Same order as the folder screen, so auto-play goes on as the user expects.
            val playlist = AppSettings.sorted(
                allVideos.filter { it.bucketId == c.video.bucketId }, AppSettings.sortMode(this),
            )
            PlayerActivity.start(this, playlist, playlist.indexOf(c.video).coerceAtLeast(0))
        }
        b.continueList.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        b.continueList.adapter = continueAdapter

        val columns = if (resources.configuration.screenWidthDp >= 600) 4 else 2
        b.folderList.layoutManager = GridLayoutManager(this, columns)
        b.folderList.adapter = folderAdapter

        b.permissionButton.setOnClickListener { requestPermission.launch(videoPermission) }
        b.btnOpen.setOnClickListener { openDocument.launch(arrayOf("video/*")) }
        b.btnSettings.setOnClickListener { showSettings() }

        if (!hasPermission()) requestPermission.launch(videoPermission)
        // Quiet check for a newer version (at most once a day).
        lifecycleScope.launch { UpdateChecker.autoCheck(this@MainActivity) }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        // Back from "Allow from this source": continue a downloaded update.
        UpdateChecker.resumePendingInstall(this)
    }

    private fun hasPermission() =
        ContextCompat.checkSelfPermission(this, videoPermission) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        if (!hasPermission()) {
            showEmpty(getString(R.string.need_permission), showButton = true)
            return
        }
        lifecycleScope.launch {
            val videos = withContext(Dispatchers.IO) { MediaRepository.loadVideos(this@MainActivity) }
            allVideos = videos
            val folders = MediaRepository.folders(videos)
            folderAdapter.items = folders

            val byKey = videos.associateBy { it.uri.toString() }
            val recent = resume.recentKeys().mapNotNull { key ->
                byKey[key]?.let { ContinueItem(it, resume.position(key), resume.duration(key)) }
            }.take(12)
            continueAdapter.items = recent
            val showContinue = recent.isNotEmpty()
            b.continueTitle.visibility = if (showContinue) View.VISIBLE else View.GONE
            b.continueList.visibility = if (showContinue) View.VISIBLE else View.GONE

            if (folders.isEmpty()) showEmpty(getString(R.string.no_videos), showButton = false)
            else {
                b.emptyView.visibility = View.GONE
                b.foldersTitle.visibility = View.VISIBLE
            }
        }
    }

    private fun showEmpty(text: String, showButton: Boolean) {
        folderAdapter.items = emptyList()
        continueAdapter.items = emptyList()
        b.continueTitle.visibility = View.GONE
        b.continueList.visibility = View.GONE
        b.foldersTitle.visibility = View.GONE
        b.emptyView.visibility = View.VISIBLE
        b.emptyText.text = text
        b.permissionButton.visibility = if (showButton) View.VISIBLE else View.GONE
    }

    private fun showSettings() {
        val mode = AppSettings.resumeMode(this)
        OptionSheet.show(
            this, getString(R.string.settings),
            listOf(
                OptionSheet.Option("Resume videos", AppSettings.RESUME_NAMES[mode], R.drawable.ic_history),
                OptionSheet.Option("Theme", AppSettings.THEME_NAMES[AppSettings.themeIndex(this)], R.drawable.ic_theme),
                OptionSheet.Option("Clear watch history", "Forget all resume positions", R.drawable.ic_delete),
                OptionSheet.Option(
                    "Check for updates", "You have version ${UpdateChecker.currentVersion(this)}", R.drawable.ic_refresh,
                ),
            ),
        ) { which ->
            when (which) {
                0 -> showResumeModes()
                1 -> showThemes()
                2 -> {
                    resume.clearAll()
                    Toast.makeText(this, "Watch history cleared", Toast.LENGTH_SHORT).show()
                    refresh()
                }
                else -> lifecycleScope.launch { UpdateChecker.manualCheck(this@MainActivity) }
            }
        }
    }

    private fun showThemes() {
        val current = AppSettings.themeIndex(this)
        OptionSheet.show(
            this, "Theme",
            AppSettings.THEME_NAMES.mapIndexed { i, name ->
                OptionSheet.Option(name, AppSettings.THEME_SUBS[i], selected = i == current)
            },
        ) { AppSettings.setTheme(this, it) }
    }

    private fun showResumeModes() {
        val mode = AppSettings.resumeMode(this)
        OptionSheet.show(
            this, "Resume videos",
            AppSettings.RESUME_NAMES.mapIndexed { i, name ->
                OptionSheet.Option(name, AppSettings.RESUME_SUBS[i], selected = i == mode)
            },
        ) { AppSettings.setResumeMode(this, it) }
    }
}
