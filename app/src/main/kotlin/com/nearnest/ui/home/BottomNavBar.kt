// FILE GUIDE: Draws the shared bottom navigation and dispatches navigation and selling actions.
package com.nearnest.ui.home

import com.nearnest.R
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Rounded navigation surface with a raised emerald selling action. */
class BottomNavBar(
    context: Context,
    private val onDestinationSelected: (Destination) -> Unit = {},
    private val onSellingClick: () -> Unit = {}
) : FrameLayout(context) {
    enum class Destination { HOME, CHAT, NOTIFICATIONS, PROFILE }

    val preferredHeightDp: Int = if (
        resources.configuration.screenHeightDp < 500 ||
        resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    ) 82 else 100

    private val compact = preferredHeightDp == 82
    private val activeColor get() = context.getColor(R.color.hb_nav_active_icon)
    private val inactiveColor get() = context.getColor(R.color.hb_nav_inactive_icon)
    private val buttonSizeDp = if (compact) 50 else 56
    private val destinations = mutableListOf<NavigationItem>()
    private var inboxAppearance = false
    private val barSurface = BarSurface(context)
    private lateinit var sellingButton: FrameLayout

    init {
        clipChildren = false
        clipToPadding = false
        addView(barSurface, LayoutParams(-1, -1))
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val items = listOf(
            Triple(Destination.HOME, ChatIcon.HOME, "Home"),
            Triple(Destination.CHAT, ChatIcon.CHAT, "Chat"),
            null,
            Triple(Destination.NOTIFICATIONS, ChatIcon.BELL, "Alerts"),
            Triple(Destination.PROFILE, ChatIcon.PROFILE, "Profile")
        )
        items.forEach { item ->
            val cell = FrameLayout(context)
            if (item != null) {
                val (destination, glyph, title) = item
                val icon = ImageView(context).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                val badge = TextView(context).apply {
                    gravity = Gravity.CENTER
                    textSize = 9f
                    includeFontPadding = false
                    setTextColor(context.getColor(R.color.hb_text_on_primary))
                    background = rounded(context.getColor(R.color.hb_error_text), 12)
                    visibility = View.GONE
                    contentDescription = if (destination == Destination.CHAT) "Unread messages" else "Unread alerts"
                }
                val iconHolder = FrameLayout(context).apply {
                    clipChildren = false
                    clipToPadding = false
                    addView(icon, LayoutParams(dp(23), dp(23), Gravity.CENTER))
                    addView(badge, LayoutParams(dp(16), dp(16), Gravity.TOP or Gravity.END).apply {
                        topMargin = -dp(4)
                        marginEnd = -dp(5)
                    })
                }
                val label = TextView(context).apply {
                    text = title
                    textSize = 10.5f
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    maxLines = 1
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                val slot = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(3), dp(6), dp(3), dp(6))
                    contentDescription = title
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { selectDestination(destination) }
                    addView(iconHolder, LinearLayout.LayoutParams(dp(28), dp(26)))
                    addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
                }
                val slotWidthDp = minOf(64, minOf(resources.configuration.screenWidthDp, 760) / 5 - 8)
                cell.addView(slot, LayoutParams(dp(slotWidthDp.coerceAtLeast(44)), -1, Gravity.CENTER))
                destinations.add(NavigationItem(destination, glyph, icon, label, badge, slot))
            }
            row.addView(cell, LinearLayout.LayoutParams(0, -1, 1f))
        }
        val rowWidth = if (resources.configuration.screenWidthDp > 760) dp(760) else -1
        addView(row, LayoutParams(rowWidth, dp(if (compact) 54 else 58), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(4)
        })
        val addButton = FrameLayout(context).apply {
            background = RippleDrawable(
                ColorStateList.valueOf(context.getColor(R.color.hb_primary_ripple)),
                GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(context.getColor(R.color.hb_deep_emerald), context.getColor(R.color.hb_deep_emerald))).apply {
                    shape = GradientDrawable.OVAL
                }, null
            )
            elevation = dp(6).toFloat()
            contentDescription = "Open selling hub"
            isClickable = true
            isFocusable = true
            setOnClickListener { onSellingClick() }
            addView(ImageView(context).apply {
                setImageDrawable(ChatIconDrawable(ChatIcon.PLUS, context.getColor(R.color.hb_text_on_primary)))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(dp(30), dp(30), Gravity.CENTER))
        }
        sellingButton = addButton
        addView(addButton, LayoutParams(dp(buttonSizeDp), dp(buttonSizeDp), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(3)
        })
        selectDestination(Destination.HOME)
    }

    fun selectDestination(destination: Destination) {
        inboxAppearance = destination == Destination.CHAT
        barSurface.invalidate()
        sellingButton.background = RippleDrawable(
                ColorStateList.valueOf(context.getColor(R.color.hb_primary_ripple)),
            GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(context.getColor(R.color.hb_deep_emerald), context.getColor(R.color.hb_deep_emerald))).apply {
                shape = GradientDrawable.OVAL
            }, null
        )
        destinations.forEach { item ->
            val selected = item.destination == destination
            val color = if (selected) activeColor else inactiveColor
            item.icon.setImageDrawable(ChatIconDrawable(item.glyph, color))
            item.label.setTextColor(if (selected) context.getColor(R.color.hb_nav_active_label) else color)
            item.slot.isSelected = selected
            item.slot.background = if (selected) rounded(
                context.getColor(R.color.hb_nav_selected), 20) else null
        }
        onDestinationSelected(destination)
    }

    fun setNotificationCount(count: Int) = setBadgeCount(Destination.NOTIFICATIONS, count)
    fun setChatCount(count: Int) = setBadgeCount(Destination.CHAT, count)

    private fun setBadgeCount(destination: Destination, count: Int) {
        val badge = destinations.firstOrNull { it.destination == destination }?.badge ?: return
        badge.text = if (count > 9) "9+" else count.toString()
        badge.visibility = if (count > 0) View.VISIBLE else View.GONE
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private data class NavigationItem(
        val destination: Destination,
        val glyph: ChatIcon,
        val icon: ImageView,
        val label: TextView,
        val badge: TextView,
        val slot: View
    )

    private inner class BarSurface(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.getColor(R.color.hb_nav_background)
            setShadowLayer(dp(9).toFloat(), 0f, -dp(2).toFloat(), context.getColor(R.color.hb_warm_shadow))
        }

        init { setLayerType(View.LAYER_TYPE_SOFTWARE, null) }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.setShadowLayer(dp(9).toFloat(), 0f, -dp(2).toFloat(), context.getColor(R.color.hb_warm_shadow))
            paint.color = context.getColor(R.color.hb_nav_background)
            val center = width / 2f
            val top = dp(if (compact) 20 else 26).toFloat()
            val notchBottom = dp(if (compact) 53 else 64).toFloat()
            val shoulder = dp(if (compact) 53 else 61).toFloat()
            val control = dp(if (compact) 30 else 36).toFloat()
            val radius = dp(22).toFloat()
            canvas.drawPath(Path().apply {
                moveTo(0f, height.toFloat())
                lineTo(0f, top + radius)
                quadTo(0f, top, radius, top)
                if (!inboxAppearance) {
                    lineTo(center - shoulder, top)
                    cubicTo(center - control, top, center - control, notchBottom, center, notchBottom)
                    cubicTo(center + control, notchBottom, center + control, top, center + shoulder, top)
                }
                lineTo(width - radius, top)
                quadTo(width.toFloat(), top, width.toFloat(), top + radius)
                lineTo(width.toFloat(), height.toFloat())
                close()
            }, paint)
        }
    }
}
