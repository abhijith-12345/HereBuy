package com.nearnest.ui.auth

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import com.nearnest.R
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal class WelcomeScreen(context: Context, onStart: () -> Unit, onSignIn: () -> Unit) :
    ScrollView(context) {
    private val emerald = context.getColor(R.color.hb_primary)
    private val forest = context.getColor(R.color.hb_primary_dark)
    private val muted = context.getColor(R.color.hb_text_secondary)
    private val white = context.getColor(R.color.hb_white)
    private val content = object : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = minOf(MeasureSpec.getSize(widthMeasureSpec), dimension(R.dimen.hb_welcome_max_width))
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
        }
    }.apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }

    init {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                context.getColor(R.color.hb_background),
                white,
                context.getColor(R.color.hb_surface_secondary)
            )
        )
        setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom
                )
            }
            insets
        }

        val shell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(12), 0, dp(20))
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        addView(shell, LayoutParams(-1, -2))

        addSpace(R.dimen.hb_welcome_top_gap)
        content.addView(brandArt(), LinearLayout.LayoutParams(-1, dimension(R.dimen.hb_welcome_brand_height)))
        content.addView(label(context.getString(R.string.hb_welcome_brand), 42f, forest, Typography.HEAVY).apply {
            val name = text.toString()
            val accentStart = name.indexOf("Buy").takeIf { it >= 0 } ?: name.length
            text = SpannableString(name).apply {
                if (accentStart < length) setSpan(ForegroundColorSpan(emerald), accentStart, length, 0)
            }
        })
        content.addView(label(context.getString(R.string.hb_welcome_subtitle), 16f, muted, Typography.MEDIUM),
            LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(5)
                marginStart = dp(20)
                marginEnd = dp(20)
            })

        addSpace(R.dimen.hb_welcome_hero_gap, 0.34f)
        content.addView(NeighbourhoodArt(context), LinearLayout.LayoutParams(-1, -2))
        addSpace(R.dimen.hb_welcome_features_gap, 0.14f)
        content.addView(featureRow(), LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = dp(13)
            marginEnd = dp(13)
        })

        addSpace(R.dimen.hb_welcome_actions_top_gap, 0.21f)
        content.addView(action(R.string.hb_welcome_start, true, onStart), actionLayout())
        content.addView(action(R.string.hb_welcome_sign_in, false, onSignIn), actionLayout().apply {
            topMargin = dimension(R.dimen.hb_welcome_action_gap)
        })
        addSpace(R.dimen.hb_welcome_bottom_gap, 0.31f)
    }

    private fun addSpace(minimum: Int, weight: Float = 0f) {
        content.addView(Space(context), LinearLayout.LayoutParams(1, dimension(minimum), weight))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestApplyInsets()
    }

    fun reveal() {
        if (!welcomeMotionEnabled(context)) return
        content.alpha = 0.82f
        content.translationY = dp(6).toFloat()
        content.animate().alpha(1f).translationY(0f).setDuration(230).start()
    }

    private fun brandArt() = FrameLayout(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(ImageView(context).apply {
            setImageResource(R.drawable.herebuy_crystal_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, FrameLayout.LayoutParams(dp(124), -1, Gravity.CENTER))
    }

    private fun featureRow() = LinearLayout(context).apply {
        val iconSize = dimension(R.dimen.hb_welcome_feature_icon)
        val textColor = 0xff101514.toInt()
        val shadowColor = 0xff25b96b.toInt()
        gravity = Gravity.TOP
        clipChildren = false
        clipToPadding = false
        setPadding(0, dp(2), 0, dp(8))
        listOf(
            Feature(R.string.hb_welcome_buy, R.string.hb_welcome_buy_description, R.drawable.ic_welcome_cart),
            Feature(R.string.hb_welcome_sell, R.string.hb_welcome_sell_description, R.drawable.ic_welcome_sell),
            Feature(R.string.hb_welcome_connect, R.string.hb_welcome_connect_description, R.drawable.ic_welcome_connect)
        ).forEachIndexed { index, feature ->
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                setPadding(dp(4), dp(10), dp(4), dp(26))
                minimumHeight = dp(122)
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(0xfffcfefc.toInt(), 0xffe8fbef.toInt())
                ).apply {
                    cornerRadius = dp(20).toFloat()
                    setStroke(dp(1), white)
                }
                foreground = context.getDrawable(R.drawable.welcome_feature_corner)
                foregroundGravity = Gravity.BOTTOM or Gravity.RIGHT
                clipToOutline = true
                elevation = dp(5).toFloat()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    outlineAmbientShadowColor = shadowColor
                    outlineSpotShadowColor = shadowColor
                }
                addView(ImageView(context).apply {
                    setImageResource(feature.icon)
                    setColorFilter(white)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    setBackgroundResource(R.drawable.welcome_feature_icon_tile)
                    elevation = dp(3).toFloat()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        outlineAmbientShadowColor = shadowColor
                        outlineSpotShadowColor = shadowColor
                    }
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(iconSize, iconSize))
                addView(label(context.getString(feature.title), 19f, textColor, Typography.HEAVY).apply {
                    includeFontPadding = false
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
                addView(label(context.getString(feature.description), 11.5f, textColor, Typography.MEDIUM).apply {
                    includeFontPadding = false
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            }, LinearLayout.LayoutParams(0, -1, 1f).apply {
                if (index > 0) marginStart = dp(8)
            })
        }
    }

    private fun label(value: String, size: Float, color: Int, typography: Typography) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            typeface = Typeface.create(Typeface.SANS_SERIF, typography.weight, false)
        } else {
            setTypeface(
                if (typography == Typography.MEDIUM) Typeface.create("sans-serif-medium", Typeface.NORMAL)
                else Typeface.SANS_SERIF,
                if (typography.weight >= 700) Typeface.BOLD else Typeface.NORMAL
            )
        }
    }

    private fun actionLayout() = LinearLayout.LayoutParams(-1, -2).apply {
        marginStart = dimension(R.dimen.hb_welcome_action_margin)
        marginEnd = dimension(R.dimen.hb_welcome_action_margin)
    }

    private fun action(title: Int, primary: Boolean, callback: () -> Unit) = Button(context).apply {
        setText(title)
        isAllCaps = false
        textSize = 18f
        typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(Typeface.DEFAULT, 600, false)
        } else {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        minimumHeight = dimension(R.dimen.hb_welcome_action_height)
        setTextColor(if (primary) white else forest)
        stateListAnimator = null
        setPaddingRelative(dp(22), dp(8), dp(22), dp(8))
        if (primary) {
            val arrow = context.getDrawable(R.drawable.ic_welcome_arrow)?.apply {
                setBounds(0, 0, dp(22), dp(22))
            }
            val spacer = ColorDrawable(android.graphics.Color.TRANSPARENT).apply {
                setBounds(0, 0, dp(22), dp(22))
            }
            setCompoundDrawablesRelative(spacer, null, arrow, null)
            elevation = dp(3).toFloat()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                outlineAmbientShadowColor = forest
                outlineSpotShadowColor = forest
            }
        }

        val pill = GradientDrawable().apply {
            cornerRadius = dimension(R.dimen.hb_welcome_action_radius).toFloat()
            if (primary) {
                orientation = GradientDrawable.Orientation.TL_BR
                colors = intArrayOf(emerald, forest)
            } else {
                setColor(context.getColor(R.color.hb_background))
                setStroke(dp(1), emerald)
            }
        }
        val mask = GradientDrawable().apply {
            cornerRadius = dimension(R.dimen.hb_welcome_action_radius).toFloat()
            setColor(white)
        }
        background = RippleDrawable(ColorStateList.valueOf(if (primary) 0x28ffffff else 0x20008f50), pill, mask)
        setOnClickListener { callback() }
    }

    private fun dimension(resource: Int) = resources.getDimensionPixelSize(resource)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private data class Feature(val title: Int, val description: Int, val icon: Int)

    private enum class Typography(val weight: Int) {
        REGULAR(400),
        MEDIUM(500),
        BOLD(700),
        HEAVY(800)
    }
}

internal fun welcomeMotionEnabled(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        ValueAnimator.areAnimatorsEnabled()
    } else {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }

private class NeighbourhoodArt(context: Context) : View(context) {
    private val landscape = checkNotNull(context.getDrawable(R.drawable.herebuy_neighbourhood_base))
    private val products = listOf(
        R.drawable.herebuy_welcome_tomatoes,
        R.drawable.herebuy_welcome_pot,
        R.drawable.herebuy_welcome_bananas
    ).map { checkNotNull(context.getDrawable(it)) }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloColor = context.getColor(R.color.hb_success_bg)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.hb_primary)
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 0.8f
    }
    private val ringBounds = RectF()
    private var elapsed = 0L
    private var startedAt: Long? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        val maxArtworkWidth = resources.getDimensionPixelSize(R.dimen.hb_welcome_max_width)
        val artWidth = minOf(available, maxArtworkWidth)
        setMeasuredDimension(available, (artWidth * landscape.intrinsicHeight.toFloat() / landscape.intrinsicWidth).roundToInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val artWidth = (h * landscape.intrinsicWidth.toFloat() / landscape.intrinsicHeight).roundToInt()
        val left = (w - artWidth) / 2
        listOf(landscape, *products.toTypedArray()).forEach { it.setBounds(left, 0, left + artWidth, h) }
        if (artWidth > 0 && h > 0) {
            haloPaint.shader = RadialGradient(
                0f, 0f, 1f,
                intArrayOf(haloColor, haloColor and 0x00ffffff),
                null,
                Shader.TileMode.CLAMP
            ).apply {
                setLocalMatrix(Matrix().apply {
                    setScale(artWidth * 0.51f, h * 0.49f)
                    postTranslate(w * 0.5f, h * 0.51f)
                })
            }
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            invalidate()
        } else {
            startedAt?.let { elapsed += SystemClock.uptimeMillis() - it }
            startedAt = null
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (haloPaint.shader != null) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), haloPaint)
        landscape.draw(canvas)
        val motion = isShown && windowVisibility == VISIBLE && welcomeMotionEnabled(context)
        val now = SystemClock.uptimeMillis()
        val start = startedAt ?: now.also { if (motion) startedAt = it }
        val time = if (motion) elapsed + now - start else 0L
        if (motion) drawRadar(canvas, time)
        products.forEachIndexed { index, product ->
            val bob = if (motion) {
                val phase = 2 * PI * time / (3400 + 220 * index) + index * 2 * PI / 3
                (sin(phase) * 2 * resources.displayMetrics.density).toFloat()
            } else 0f
            canvas.save()
            canvas.translate(0f, bob)
            product.draw(canvas)
            canvas.restore()
        }
        if (motion) postInvalidateOnAnimation()
    }

    private fun drawRadar(canvas: Canvas, millis: Long) {
        val bounds = landscape.bounds
        val x = bounds.left + bounds.width() * 0.5146f
        val y = bounds.height() * 0.719f
        repeat(3) { index ->
            val phase = ((millis + index * 800) % 2400) / 2400f
            val rx = bounds.width() * (0.037f + phase * 0.049f)
            val ry = rx * 0.44f
            ringPaint.alpha = (66 * sin(PI * phase)).roundToInt()
            ringBounds.set(x - rx, y - ry, x + rx, y + ry)
            // The upper arc sits behind the glass pin.
            canvas.drawArc(ringBounds, 0f, 180f, false, ringPaint)
        }
    }
}
