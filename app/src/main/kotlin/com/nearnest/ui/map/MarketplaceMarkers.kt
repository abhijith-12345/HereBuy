package com.nearnest.ui.map

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.os.Build
import android.os.SystemClock
import android.view.View
import com.nearnest.R
import com.nearnest.data.remote.NearbyListing
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Projection

private const val PIN_SCALE = 0.8f
private const val RADAR_MIN_ZOOM = 12.5

internal fun NearbyListing.canShowMarketplaceMarker(): Boolean =
    status.equals("available", ignoreCase = true) && (availableQuantity.toBigDecimalOrNull()?.signum() ?: 0) > 0

internal fun marketplaceCategoryIcon(category: String): Int = when (category.trim().lowercase()) {
    "produce" -> R.drawable.ic_map_produce
    "food" -> R.drawable.ic_map_food
    "electronics" -> R.drawable.ic_map_electronics
    "clothing" -> R.drawable.ic_map_clothing
    "home", "home & garden", "household" -> R.drawable.ic_nav_home
    else -> R.drawable.ic_map_package
}

internal fun Context.mapAnimationsEnabled(): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ValueAnimator.areAnimatorsEnabled()
    else android.provider.Settings.Global.getFloat(
        contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
    ) > 0f

/** One non-interactive canvas above MapLibre. All points come from its current screen projection. */
internal class MarketplaceMarkers(context: Context) : View(context) {
    private class Pin(var listing: NearbyListing, var coordinate: LatLng, var artwork: PinArtwork) {
        var point = PointF()
        var fromAmount = 0f
        var selectionStart = 0L
        var selected = false

        fun selectionAmount(now: Long, animate: Boolean): Float {
            val target = if (selected) 1f else 0f
            if (!animate) return target
            val progress = ((now - selectionStart) / 200f).coerceIn(0f, 1f)
            return fromAmount + (target - fromAmount) * progress * (2 - progress)
        }
    }

    private data class PinArtwork(val default: Bitmap, val selected: Bitmap)

    private val density = resources.displayMetrics.density
    private val pulseColor = context.getColor(R.color.hb_vibrant_accent)
    private val pinColor = context.getColor(R.color.hb_primary)
    private val selectedColor = context.getColor(R.color.hb_primary_dark)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val artwork = mutableMapOf<Int, PinArtwork>()
    private val visiblePins = ArrayList<Pin>()
    private var pins = emptyMap<String, Pin>()
    private var selectedId: String? = null
    private var zoom = 0.0
    private var resumed = false
    private var animate = false

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setListings(listings: List<NearbyListing>) {
        val next = LinkedHashMap<String, Pin>()
        for (listing in listings) {
            if (!listing.canShowMarketplaceMarker()) continue
            val point = LatLng(listing.latitude, listing.longitude)
            val icon = marketplaceCategoryIcon(listing.category)
            val sprites = artwork.getOrPut(icon) {
                PinArtwork(makeArtwork(icon, pinColor), makeArtwork(icon, selectedColor))
            }
            val pin = pins[listing.id] ?: Pin(listing, point, sprites).apply {
                selected = listing.id == selectedId
                fromAmount = if (selected) 1f else 0f
            }
            pin.listing = listing
            pin.coordinate = point
            pin.artwork = sprites
            next[listing.id] = pin
        }
        pins = next
    }

    fun project(projection: Projection, zoom: Double) {
        this.zoom = zoom
        visiblePins.clear()
        for (pin in pins.values) {
            val point = projection.toScreenLocation(pin.coordinate)
            pin.point = point
            val margin = 65 * density
            if (point.x >= -margin && point.x <= width + margin &&
                point.y >= -margin && point.y <= height + margin
            ) visiblePins.add(pin)
        }
        invalidate()
    }

    fun select(id: String?) {
        if (selectedId == id) return
        val now = SystemClock.uptimeMillis()
        pins[selectedId]?.let { updateSelection(it, false, now) }
        pins[id]?.let { updateSelection(it, true, now) }
        selectedId = id
        invalidate()
    }

    private fun updateSelection(pin: Pin, selected: Boolean, now: Long) {
        pin.fromAmount = pin.selectionAmount(now, animate)
        pin.selected = selected
        pin.selectionStart = now
    }

    fun setResumed(resumed: Boolean) {
        this.resumed = resumed
        if (resumed) animate = context.mapAnimationsEnabled()
        invalidate()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            animate = context.mapAnimationsEnabled()
            invalidate()
        }
    }

    fun listingAt(point: PointF): NearbyListing? {
        // Test the same order as the artwork: selected first, then nearest to viewport center.
        pins[selectedId]?.let { if (hits(it, point)) return it.listing }
        return visiblePins.firstOrNull { hits(it, point) }?.listing
    }

    private fun hits(pin: Pin, touch: PointF): Boolean {
        val scale = PIN_SCALE * (if (pin.selected) 1.12f else 1f)
        val dx = (touch.x - pin.point.x) / (density * scale)
        val dy = (touch.y - pin.point.y) / (density * scale)
        return dx * dx + (dy + 28) * (dy + 28) <= 23 * 23 ||
            (dy in -22f..5f && kotlin.math.abs(dx) <= 6 - dy * 0.6f)
    }

    override fun onDraw(canvas: Canvas) {
        if (visiblePins.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        val motion = resumed && animate && isShown && windowVisibility == VISIBLE
        val selected = pins[selectedId]
        var pulsing = false
        if (motion && zoom >= RADAR_MIN_ZOOM) {
            var remaining = 24
            for (pin in visiblePins) {
                if (pin === selected || !anchorOnScreen(pin)) continue
                drawPulse(canvas, pin, now, 0.32f)
                pulsing = true
                if (--remaining == 0) break
            }
            if (selected != null && anchorOnScreen(selected)) {
                drawPulse(canvas, selected, now, 0.40f)
                pulsing = true
            }
        }
        var transitioning = false
        for (index in visiblePins.lastIndex downTo 0) {
            val pin = visiblePins[index]
            if (pin !== selected && drawPin(canvas, pin, now, motion)) transitioning = true
        }
        if (selected != null && visiblePins.contains(selected) &&
            drawPin(canvas, selected, now, motion)
        ) transitioning = true
        if (motion && (pulsing || transitioning)) postInvalidateOnAnimation()
    }

    private fun anchorOnScreen(pin: Pin): Boolean =
        pin.point.x in 0f..width.toFloat() && pin.point.y in 0f..height.toFloat()

    private fun drawPulse(canvas: Canvas, pin: Pin, now: Long, opacity: Float) {
        ink.color = pulseColor
        // Offset each pin on the shared clock so nearby markers don't flash in sync.
        val offset = (pin.listing.id.hashCode().toLong() and 0xffff) % 2400
        for (ring in 0..2) {
            val phase = ((now + offset + ring * 800) % 2400) / 2400f
            val expansion = phase * (2 - phase)
            ink.alpha = (255 * opacity * (1 - phase) * (1 - phase)).toInt()
            canvas.drawCircle(pin.point.x, pin.point.y, (16 + 44 * expansion) * density, ink)
        }
    }

    private fun drawPin(canvas: Canvas, pin: Pin, now: Long, motion: Boolean): Boolean {
        val amount = pin.selectionAmount(now, motion)
        val scale = PIN_SCALE * (1f + 0.12f * amount)
        val checkpoint = canvas.save()
        canvas.translate(pin.point.x, pin.point.y)
        canvas.scale(scale, scale)
        ink.alpha = 255
        if (amount < 1f) canvas.drawBitmap(pin.artwork.default, -24 * density, -50 * density, ink)
        if (amount > 0f) {
            ink.alpha = (255 * amount).toInt()
            canvas.drawBitmap(pin.artwork.selected, -24 * density, -50 * density, ink)
        }
        canvas.restoreToCount(checkpoint)
        return motion && now - pin.selectionStart < 200
    }

    private fun makeArtwork(icon: Int, color: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(
            kotlin.math.ceil(48 * density).toInt(), kotlin.math.ceil(55 * density).toInt(), Bitmap.Config.ARGB_8888
        ).apply { this.density = Bitmap.DENSITY_NONE }
        val canvas = Canvas(bitmap)
        canvas.scale(density, density)
        val shape = Path().apply {
            // (24, 50) is the geographic anchor. The surrounding pixels are shadow clearance.
            moveTo(24f, 50f)
            cubicTo(22f, 50f, 4f, 32f, 4f, 22f)
            cubicTo(4f, 11f, 13f, 2f, 24f, 2f)
            cubicTo(35f, 2f, 44f, 11f, 44f, 22f)
            cubicTo(44f, 32f, 26f, 50f, 24f, 50f)
            close()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            setShadowLayer(2f, 0f, 1.5f, 0x42102C20)
        }
        canvas.drawPath(shape, paint)
        context.getDrawable(icon)?.mutate()?.apply {
            setTint(context.getColor(R.color.hb_text_on_primary))
            setBounds(13, 11, 35, 33)
            draw(canvas)
        }
        return bitmap
    }
}
