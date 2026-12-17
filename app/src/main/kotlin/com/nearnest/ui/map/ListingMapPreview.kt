package com.nearnest.ui.map

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nearnest.R
import com.nearnest.data.remote.NearbyListing

internal class ListingMapPreview(
    context: Context,
    listing: NearbyListing,
    price: String,
    availability: String,
    distance: String?,
    canEnquire: Boolean,
    onClose: () -> Unit,
    onView: () -> Unit,
    onEnquire: () -> Unit
) : FrameLayout(context) {
    val thumbnail = ImageView(context)
    var heightLimit = Int.MAX_VALUE
    private val surface = context.getColor(R.color.hb_card_background)
    private val emerald = context.getColor(R.color.hb_primary)
    private val deep = context.getColor(R.color.hb_primary_dark)
    private val border = context.getColor(R.color.hb_border)
    private val secondary = context.getColor(R.color.hb_text_secondary)
    private val pointer = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var placedTop = 0
    private var openingOffset = 0f
    private var opening: ValueAnimator? = null

    init {
        clipChildren = false
        clipToPadding = false
        elevation = dp(6).toFloat()
        setPadding(0, dp(10), 0, dp(10))
        setWillNotDraw(false)
        val info = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        thumbnail.apply {
            background = surfaceShape(context.getColor(R.color.hb_surface_selected), 12)
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(24), dp(24), dp(24), dp(24))
            setImageDrawable(icon(marketplaceCategoryIcon(listing.category), deep, 32))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        info.addView(thumbnail, LinearLayout.LayoutParams(dp(80), dp(80)))
        info.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(listing.title, 18f, context.getColor(R.color.hb_text_primary), bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(label(price, 18f, emerald, bold = true))
            addView(metadata(availability, R.drawable.ic_map_package))
            addView(metadata(distance ?: "Distance unavailable", R.drawable.ic_map_location))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = dp(12)
            marginEnd = dp(16)
        })
        val actions = LinearLayout(context)
        if (canEnquire) {
            actions.addView(action("Enquire", false, onEnquire).apply {
                setCompoundDrawablesRelative(icon(R.drawable.ic_nav_chat, deep, 18), null, null, null)
                compoundDrawablePadding = dp(6)
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        }
        actions.addView(action("View", true, onView), LinearLayout.LayoutParams(0, -2, 1f))
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(info, LinearLayout.LayoutParams(-1, -2))
            addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        addView(ScrollView(context).apply {
            background = surfaceShape(surface, 18, border)
            elevation = dp(4).toFloat()
            clipToOutline = true
            isClickable = true
            isVerticalScrollBarEnabled = false
            addView(content)
        }, LayoutParams(-1, -2))
        addView(ImageButton(context).apply {
            contentDescription = "Close product preview"
            background = ripple(surfaceShape(surface, 24, border))
            elevation = dp(5).toFloat()
            setImageDrawable(icon(R.drawable.ic_map_close, deep, 20))
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener { onClose() }
        }, LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END).apply {
            topMargin = -dp(10)
            marginEnd = dp(4)
        })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val limit = if (mode == MeasureSpec.UNSPECIFIED) heightLimit
        else minOf(heightLimit, MeasureSpec.getSize(heightMeasureSpec))
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
    }

    fun moveTo(placement: ListingPreviewPlacement) {
        x = placement.left.toFloat()
        placedTop = placement.top
        y = placedTop + openingOffset
        pointAt(placement.pointerX, placement.above)
    }

    fun open() {
        if (!context.mapAnimationsEnabled()) return
        opening = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val progress = it.animatedFraction
                openingOffset = dp(8) * (1 - progress)
                y = placedTop + openingOffset
                alpha = progress
                scaleX = 0.95f + 0.05f * progress
                scaleY = scaleX
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        opening?.cancel()
        super.onDetachedFromWindow()
    }

    fun finishOpening() {
        opening?.end()
        opening = null
    }

    private fun pointAt(x: Int, above: Boolean) {
        val edge = if (above) measuredHeight - paddingBottom else paddingTop
        val tip = if (above) measuredHeight else 0
        val center = x.coerceIn(dp(20), measuredWidth - dp(20))
        pointer.reset()
        pointer.moveTo((center - dp(9)).toFloat(), edge.toFloat())
        pointer.lineTo(x.toFloat(), tip.toFloat())
        pointer.lineTo((center + dp(9)).toFloat(), edge.toFloat())
        pointer.close()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = border
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1).toFloat()
        canvas.drawPath(pointer, paint)
        paint.color = surface
        paint.style = Paint.Style.FILL
        canvas.drawPath(pointer, paint)
    }

    private fun metadata(value: String, resource: Int) = label(value, 12.5f, secondary).apply {
        setCompoundDrawablesRelative(icon(resource, secondary, 15), null, null, null)
        compoundDrawablePadding = dp(5)
        setPadding(0, dp(2), 0, 0)
    }

    private fun action(value: String, filled: Boolean, onClick: () -> Unit) = android.widget.Button(context).apply {
        text = value
        isAllCaps = false
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        minHeight = dp(48)
        minimumHeight = dp(48)
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(10), 0, dp(10), 0)
        gravity = Gravity.CENTER
        setTextColor(if (filled) context.getColor(R.color.hb_text_on_primary) else deep)
        backgroundTintList = null
        background = ripple(surfaceShape(if (filled) emerald else Color.TRANSPARENT, 24, if (filled) null else emerald))
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        includeFontPadding = false
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun icon(resource: Int, tint: Int, size: Int) = context.getDrawable(resource)?.mutate()?.apply {
        setTint(tint)
        setBounds(0, 0, dp(size), dp(size))
    }

    private fun surfaceShape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun ripple(content: GradientDrawable) = RippleDrawable(
        ColorStateList.valueOf(context.getColor(R.color.hb_icon_ripple)), content, null
    )

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
