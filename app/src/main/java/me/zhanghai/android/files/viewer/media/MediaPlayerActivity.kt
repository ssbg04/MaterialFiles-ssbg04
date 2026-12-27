/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.viewer.media

import android.content.Intent
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.isAudio
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.showToast
import java.util.Locale

class MediaPlayerActivity : AppActivity() {
    private lateinit var videoView: VideoView
    private lateinit var controlsPanel: LinearLayout
    private lateinit var playPauseBtn: MaterialButton
    private lateinit var speedBtn: MaterialButton
    private lateinit var seekBar: SeekBar
    private lateinit var currentTimeText: TextView
    private lateinit var durationTimeText: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var mediaPlayerRef: android.media.MediaPlayer? = null
    private var isUserSeeking = false
    private var speedIndex = 1
    private val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    private val ticker = object : Runnable {
        override fun run() {
            if (!isFinishing && !isDestroyed && !isUserSeeking) {
                try {
                    val pos = videoView.currentPosition
                    val dur = videoView.duration
                    if (dur > 0) {
                        seekBar.max = dur
                        seekBar.progress = pos
                        currentTimeText.text = formatTime(pos)
                        durationTimeText.text = formatTime(dur)
                    }
                } catch (_: Exception) {
                }
            }
            handler.postDelayed(this, 350L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val path = intent.extraPath
        val uri: Uri? = when {
            path != null && path.isLinuxPath -> Uri.fromFile(path.toFile())
            path != null -> path.fileProviderUri
            else -> intent.data
        }
        if (uri == null) {
            finish()
            return
        }

        val fileName = path?.fileName?.toString() ?: uri.lastPathSegment ?: getString(R.string.app_name)
        val isAudioOnly = intent.getBooleanExtra(EXTRA_IS_AUDIO, false) ||
            fileName.substringAfterLast('.', "").lowercase(Locale.ROOT) in AUDIO_EXTS

        val root = FrameLayout(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(0xFF0A0D14.toInt())
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        videoView = VideoView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                if (isAudioOnly) 1 else ViewGroup.LayoutParams.MATCH_PARENT,
                if (isAudioOnly) 1 else ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            alpha = if (isAudioOnly) 0f else 1f
        }
        root.addView(videoView)

        if (isAudioOnly) {
            val audioCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val pad = dpToDimensionPixelSize(28)
                setPadding(pad, pad, pad, pad)
                background = FrostedGlassHelper.createFrostedGlassDrawable(
                    this@MediaPlayerActivity,
                    cornerRadiusDp = 28f,
                    fillAlpha = 210,
                    strokeAlpha = 40
                )
                layoutParams = FrameLayout.LayoutParams(
                    dpToDimensionPixelSize(280),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )

                val icon = ImageView(this@MediaPlayerActivity).apply {
                    setImageResource(R.drawable.audio_icon_white_24dp)
                    setColorFilter(getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
                    layoutParams = LinearLayout.LayoutParams(
                        dpToDimensionPixelSize(68),
                        dpToDimensionPixelSize(68)
                    )
                }
                addView(icon)

                val title = TextView(this@MediaPlayerActivity).apply {
                    text = fileName
                    textSize = 16f
                    gravity = Gravity.CENTER
                    setTextColor(0xFFE5E7EB.toInt())
                    setPadding(0, dpToDimensionPixelSize(14), 0, 0)
                }
                addView(title)
            }
            root.addView(audioCard)
        }

        val toolbar = MaterialToolbar(this).apply {
            title = fileName
            setTitleTextColor(0xFFE5E7EB.toInt())
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@MediaPlayerActivity,
                cornerRadiusDp = 0f,
                fillAlpha = 180,
                strokeAlpha = 24
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }
        root.addView(toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        controlsPanel = buildControlsPanel()
        root.addView(controlsPanel)

        if (!isAudioOnly) {
            root.setOnClickListener {
                val nextVisible = controlsPanel.visibility != View.VISIBLE
                controlsPanel.visibility = if (nextVisible) View.VISIBLE else View.GONE
                toolbar.visibility = if (nextVisible) View.VISIBLE else View.GONE
            }
        }

        setContentView(root)

        videoView.setOnPreparedListener { mp ->
            mediaPlayerRef = mp
            mp.isLooping = false
            seekBar.max = videoView.duration.coerceAtLeast(1)
            durationTimeText.text = formatTime(videoView.duration)
            videoView.start()
            updatePlayPauseLabel()
        }
        videoView.setOnCompletionListener {
            updatePlayPauseLabel()
        }
        videoView.setOnErrorListener { _, what, extra ->
            showToast("Playback error ($what/$extra)")
            true
        }

        try {
            videoView.setVideoURI(uri)
        } catch (e: Exception) {
            showToast(e.message ?: "Unable to play media")
            finish()
        }
    }

    private fun buildControlsPanel(): LinearLayout {
        val margin = dpToDimensionPixelSize(16)
        val pad = dpToDimensionPixelSize(16)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@MediaPlayerActivity,
                cornerRadiusDp = 24f,
                fillAlpha = 215,
                strokeAlpha = 42
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                setMargins(margin, margin, margin, margin)
            }

            val seekRow = LinearLayout(this@MediaPlayerActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            currentTimeText = TextView(this@MediaPlayerActivity).apply {
                text = "0:00"
                textSize = 12f
                setTextColor(0xFFCBD5E1.toInt())
            }
            durationTimeText = TextView(this@MediaPlayerActivity).apply {
                text = "0:00"
                textSize = 12f
                setTextColor(0xFFCBD5E1.toInt())
            }
            seekBar = SeekBar(this@MediaPlayerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser) {
                            currentTimeText.text = formatTime(progress)
                        }
                    }

                    override fun onStartTrackingTouch(sb: SeekBar?) {
                        isUserSeeking = true
                    }

                    override fun onStopTrackingTouch(sb: SeekBar?) {
                        val target = sb?.progress ?: 0
                        try {
                            videoView.seekTo(target)
                        } catch (_: Exception) {
                        }
                        isUserSeeking = false
                    }
                })
            }
            seekRow.addView(currentTimeText)
            seekRow.addView(seekBar)
            seekRow.addView(durationTimeText)
            addView(seekRow)

            val btnRow = LinearLayout(this@MediaPlayerActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dpToDimensionPixelSize(8), 0, 0)
            }

            val rewBtn = MaterialButton(
                this@MediaPlayerActivity,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "-10s"
                setOnClickListener {
                    videoView.seekTo((videoView.currentPosition - 10_000).coerceAtLeast(0))
                }
            }

            playPauseBtn = MaterialButton(this@MediaPlayerActivity).apply {
                text = "Pause"
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dpToDimensionPixelSize(12)
                    marginEnd = dpToDimensionPixelSize(12)
                }
                setOnClickListener {
                    if (videoView.isPlaying) {
                        videoView.pause()
                    } else {
                        videoView.start()
                    }
                    updatePlayPauseLabel()
                }
            }

            val fwdBtn = MaterialButton(
                this@MediaPlayerActivity,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "+10s"
                setOnClickListener {
                    val dur = videoView.duration.coerceAtLeast(0)
                    videoView.seekTo((videoView.currentPosition + 10_000).coerceAtMost(dur))
                }
            }

            speedBtn = MaterialButton(
                this@MediaPlayerActivity,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "1.0x"
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dpToDimensionPixelSize(12) }
                setOnClickListener { cycleSpeed() }
            }

            btnRow.addView(rewBtn)
            btnRow.addView(playPauseBtn)
            btnRow.addView(fwdBtn)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                btnRow.addView(speedBtn)
            }
            addView(btnRow)
        }
    }

    private fun cycleSpeed() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        speedIndex = (speedIndex + 1) % speeds.size
        val spd = speeds[speedIndex]
        speedBtn.text = "${spd}x"
        try {
            mediaPlayerRef?.playbackParams = PlaybackParams().setSpeed(spd)
        } catch (_: Exception) {
        }
    }

    private fun updatePlayPauseLabel() {
        playPauseBtn.text = if (videoView.isPlaying) "Pause" else "Play"
    }

    private fun formatTime(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val hrs = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        return if (hrs > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%d:%02d", mins, secs)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        try {
            videoView.stopPlayback()
        } catch (_: Exception) {
        }
        mediaPlayerRef = null
        super.onDestroy()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    companion object {
        private const val EXTRA_IS_AUDIO = "extra_is_audio"
        private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "amr", "mid")

        fun createIntent(path: Path, mimeType: MimeType): Intent =
            MediaPlayerActivity::class.createIntent()
                .setAction(Intent.ACTION_VIEW)
                .setDataAndType(path.fileProviderUri, mimeType.value)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(EXTRA_IS_AUDIO, mimeType.isAudio)
                .apply { extraPath = path }
    }
}
