package com.nearnest

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.roundToInt

/** Plays the bundled portrait reveal once and holds the finished brand frame during startup. */
internal class StartupVideoView(
    context: Context,
    private val onFinished: () -> Unit
) : FrameLayout(context), TextureView.SurfaceTextureListener {
    private val video = TextureView(context).apply {
        isOpaque = false
        alpha = 0f
    }
    private val poster = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        visibility = View.GONE
    }
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var finished = false
    private val watchdog = Runnable { showFallback("Timed out waiting for the startup video") }

    init {
        setBackgroundColor(context.getColor(R.color.hb_background))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(video, LayoutParams(0, 0, Gravity.CENTER))
        addView(poster, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        video.surfaceTextureListener = this
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!finished) postDelayed(watchdog, PLAYBACK_TIMEOUT_MS)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val scale = minOf(width / 1080f, height / 1920f)
        video.layoutParams.width = (1080 * scale).roundToInt()
        video.layoutParams.height = (1920 * scale).roundToInt()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (finished) {
            if (poster.visibility != View.VISIBLE) showFallback()
            return
        }
        try {
            val target = Surface(texture).also { surface = it }
            val decoder = MediaPlayer().also { player = it }
            checkNotNull(resources.openRawResourceFd(R.raw.startup_emerald_liquid)).use { asset ->
                decoder.setDataSource(asset.fileDescriptor, asset.startOffset, asset.length)
            }
            decoder.setSurface(target)
            decoder.setOnPreparedListener { it.start() }
            decoder.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) video.alpha = 1f
                false
            }
            decoder.setOnCompletionListener {
                if (video.alpha == 0f) showFallback() else notifyFinished()
            }
            decoder.setOnErrorListener { _, what, extra ->
                showFallback("Startup video playback failed ($what/$extra)")
                true
            }
            decoder.prepareAsync()
        } catch (error: Exception) {
            showFallback("Could not open the startup video", error)
        }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        releaseDecoder()
        if (!finished && isAttachedToWindow) showFallback()
        return true
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onDetachedFromWindow() {
        removeCallbacks(watchdog)
        releaseDecoder()
        super.onDetachedFromWindow()
    }

    private fun releaseDecoder() {
        player?.release()
        player = null
        surface?.release()
        surface = null
    }

    private fun showFallback(message: String? = null, error: Throwable? = null) {
        if (message != null) Log.w("HereBuy", message, error)
        releaseDecoder()
        video.alpha = 0f
        poster.setImageResource(R.drawable.startup_emerald_liquid_final)
        poster.visibility = View.VISIBLE
        notifyFinished()
    }

    private fun notifyFinished() {
        if (finished) return
        finished = true
        removeCallbacks(watchdog)
        onFinished()
    }

    private companion object {
        const val PLAYBACK_TIMEOUT_MS = 5_000L
    }
}
