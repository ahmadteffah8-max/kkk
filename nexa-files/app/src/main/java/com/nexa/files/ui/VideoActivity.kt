@file:OptIn(UnstableApi::class)

package com.nexa.files.ui

import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.nexa.files.R
import com.nexa.files.core.Opener
import com.nexa.files.databinding.ActivityVideoBinding
import java.io.File

/** Internal player for videos and audio files (ExoPlayer: play/pause, seek, fast forward/rewind, fullscreen). */
class VideoActivity : AppCompatActivity() {
    private lateinit var b: ActivityVideoBinding
    private var player: ExoPlayer? = null
    private var pos = 0L
    private var playWhenReady = true
    private var full = false
    private lateinit var uri: Uri

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        b = ActivityVideoBinding.inflate(layoutInflater)
        setContentView(b.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        uri = Uri.parse(intent.getStringExtra(EXTRA_URI) ?: run { finish(); return })
        b.title.text = intent.getStringExtra(EXTRA_TITLE) ?: ""
        b.btnBack.setOnClickListener { finish() }
        b.btnShare.setOnClickListener {
            val u = if (uri.scheme == "file") Opener.uriForFile(this, File(uri.path!!)) else uri
            if (u != null) Opener.shareUris(this, listOf(u), "video/*")
        }
        b.btnFull.setOnClickListener { setFull(!full) }
        b.player.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v -> b.topBar.visibility = if (v == View.VISIBLE) View.VISIBLE else View.GONE })
        if (s != null) { pos = s.getLong("pos"); playWhenReady = s.getBoolean("play", true) }
    }

    private fun setFull(on: Boolean) {
        full = on
        requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val c = WindowInsetsControllerCompat(window, window.decorView)
        if (on) { c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; c.hide(WindowInsetsCompat.Type.systemBars()) }
        else c.show(WindowInsetsCompat.Type.systemBars())
    }

    override fun onStart() {
        super.onStart()
        val p = ExoPlayer.Builder(this).build()
        player = p
        b.player.player = p
        p.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) { toast(R.string.err_cannot_play) }
        })
        p.setMediaItem(MediaItem.fromUri(uri))
        p.seekTo(pos)
        p.playWhenReady = playWhenReady
        p.prepare()
    }

    override fun onStop() {
        super.onStop()
        player?.let { pos = it.currentPosition; playWhenReady = it.playWhenReady; it.release() }
        player = null
        b.player.player = null
    }

    override fun onSaveInstanceState(o: Bundle) {
        super.onSaveInstanceState(o)
        o.putLong("pos", player?.currentPosition ?: pos); o.putBoolean("play", player?.playWhenReady ?: playWhenReady)
    }

    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_TITLE = "title"
    }
}
