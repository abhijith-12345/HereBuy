package com.nearnest.ui.home

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/** Consistent, density-independent line icons for the conversation and navigation controls. */
internal enum class ChatIcon { SEARCH, BACK, PHONE, VIDEO, MORE, LOCK, PHOTO, CAMERA, SEND, PLUS, CHECK, DOUBLE_CHECK, CLOCK, HOME, CHAT, BELL, PROFILE }

internal class ChatIconDrawable(private val icon: ChatIcon, private val tint: Int) : Drawable() {
    private var drawableAlpha = 255
    override fun getIntrinsicWidth() = 24
    override fun getIntrinsicHeight() = 24

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(canvas: Canvas) {
        val save = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        paint.color = tint
        paint.alpha = android.graphics.Color.alpha(tint) * drawableAlpha / 255
        paint.style = Paint.Style.STROKE
        fun line(vararg points: Float) {
            val path = Path().apply {
                moveTo(points[0], points[1])
                for (index in 2 until points.size step 2) lineTo(points[index], points[index + 1])
            }
            canvas.drawPath(path, paint)
        }
        when (icon) {
            ChatIcon.SEARCH -> {
                canvas.drawCircle(13f, 10f, 7f, paint)
                line(8f, 15f, 3f, 21f)
            }
            ChatIcon.BACK -> { line(12f, 4f, 4f, 12f, 12f, 20f); line(4f, 12f, 21f, 12f) }
            ChatIcon.PHONE -> canvas.drawPath(Path().apply {
                moveTo(5f, 3f); lineTo(9f, 3f); lineTo(10.5f, 8f); lineTo(8f, 10f)
                cubicTo(9.2f, 12.9f, 11.1f, 14.8f, 14f, 16f)
                lineTo(16f, 13.5f); lineTo(21f, 15f); lineTo(21f, 19f)
                quadTo(21f, 21f, 19f, 21f); cubicTo(10f, 20.6f, 3.4f, 14f, 3f, 5f)
                quadTo(3f, 3f, 5f, 3f); close()
            }, paint)
            ChatIcon.VIDEO -> {
                canvas.drawRoundRect(RectF(2f, 5f, 16f, 19f), 2.5f, 2.5f, paint)
                line(16f, 9f, 22f, 6f, 22f, 18f, 16f, 15f)
            }
            ChatIcon.MORE -> {
                paint.style = Paint.Style.FILL
                for (y in listOf(5f, 12f, 19f)) canvas.drawCircle(12f, y, 1.65f, paint)
            }
            ChatIcon.LOCK -> {
                canvas.drawRoundRect(RectF(7f, 2f, 17f, 15f), 5f, 5f, paint)
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(RectF(4f, 10f, 20f, 23f), 2.5f, 2.5f, paint)
                paint.color = android.graphics.Color.WHITE
                paint.alpha = drawableAlpha
                canvas.drawCircle(12f, 15f, 1.5f, paint)
                canvas.drawRect(11.4f, 15f, 12.6f, 19f, paint)
            }
            ChatIcon.PHOTO -> {
                canvas.drawRoundRect(RectF(3f, 3f, 21f, 21f), 2f, 2f, paint)
                canvas.drawCircle(8f, 8f, 1.5f, paint)
                line(3f, 17f, 8f, 12f, 12f, 16f, 16f, 11f, 21f, 16f)
            }
            ChatIcon.CAMERA -> {
                canvas.drawPath(Path().apply {
                    moveTo(4f, 6f); lineTo(8f, 6f); lineTo(10f, 3f); lineTo(15f, 3f)
                    lineTo(17f, 6f); lineTo(20f, 6f); quadTo(22f, 6f, 22f, 8f)
                    lineTo(22f, 19f); quadTo(22f, 21f, 20f, 21f)
                    lineTo(4f, 21f); quadTo(2f, 21f, 2f, 19f); lineTo(2f, 8f)
                    quadTo(2f, 6f, 4f, 6f); close()
                }, paint)
                canvas.drawCircle(12f, 13f, 4f, paint)
            }
            ChatIcon.SEND -> {
                paint.style = Paint.Style.FILL
                canvas.drawPath(Path().apply {
                    moveTo(3f, 2f); lineTo(23f, 12f); lineTo(3f, 22f)
                    lineTo(6f, 13.5f); lineTo(15f, 12f); lineTo(6f, 10.5f); close()
                }, paint)
            }
            ChatIcon.PLUS -> { line(12f, 4f, 12f, 20f); line(4f, 12f, 20f, 12f) }
            ChatIcon.CHECK -> line(4f, 12f, 9f, 17f, 20f, 6f)
            ChatIcon.DOUBLE_CHECK -> { line(1f, 12f, 6f, 17f, 17f, 6f); line(11f, 15f, 13f, 17f, 23f, 6f) }
            ChatIcon.CLOCK -> { canvas.drawCircle(12f, 12f, 9f, paint); line(12f, 6f, 12f, 12f, 16f, 14f) }
            ChatIcon.HOME -> {
                line(2f, 10f, 12f, 2f, 22f, 10f)
                line(5f, 9f, 5f, 22f, 10f, 22f, 10f, 15f, 15f, 15f, 15f, 22f, 20f, 22f, 20f, 9f)
            }
            ChatIcon.CHAT -> {
                paint.style = Paint.Style.FILL
                canvas.drawPath(Path().apply {
                    moveTo(4f, 2f); lineTo(20f, 2f); quadTo(22f, 2f, 22f, 4f)
                    lineTo(22f, 17f); quadTo(22f, 19f, 20f, 19f)
                    lineTo(8f, 19f); lineTo(2f, 24f); lineTo(2f, 4f)
                    quadTo(2f, 2f, 4f, 2f); close()
                }, paint)
                paint.style = Paint.Style.STROKE
                paint.color = android.graphics.Color.WHITE
                paint.alpha = drawableAlpha
                line(7f, 7f, 17f, 7f); line(7f, 11f, 17f, 11f)
            }
            ChatIcon.BELL -> {
                canvas.drawPath(Path().apply {
                    moveTo(4f, 18f); quadTo(7f, 15f, 7f, 10f)
                    cubicTo(7f, 3f, 17f, 3f, 17f, 10f)
                    quadTo(17f, 15f, 20f, 18f); close()
                }, paint)
                canvas.drawArc(RectF(9f, 17f, 15f, 23f), 0f, 180f, false, paint)
                line(12f, 2f, 12f, 4f)
            }
            ChatIcon.PROFILE -> {
                canvas.drawCircle(12f, 6f, 4f, paint)
                canvas.drawPath(Path().apply {
                    moveTo(3f, 22f); cubicTo(3f, 11f, 21f, 11f, 21f, 22f); close()
                }, paint)
                line(3f, 19f, 21f, 19f)
            }
        }
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) { drawableAlpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
