package com.nearnest.ui.auth

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.method.PasswordTransformationMethod
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import com.nearnest.R
import kotlin.math.roundToInt

/** Builds the sign-in form and validates credentials before calling the authentication callback. */
class AuthScreen(
    private val activity: Activity,
    private val onCreateAccount: () -> Unit,
    private val onSignIn: (
        identifier: String,
        password: String,
        onResult: (message: String, isError: Boolean) -> Unit
    ) -> Unit
) {
    private val forest = 0xff00543b.toInt()
    private val emerald = 0xff008d3b.toInt()
    private val muted = 0xff536361.toInt()
    private val mintShadow = 0xff20875a.toInt()
    private val paleMint = 0xffe3f5ec.toInt()
    private lateinit var identifierInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var signInButton: Button
    private lateinit var statusText: TextView

    fun createView(): View {
        val content = object : LinearLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = minOf(MeasureSpec.getSize(widthMeasureSpec), dp(480))
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            isFocusableInTouchMode = true
            addView(header(), row())
            addView(form(), row().apply {
                marginStart = dp(14)
                marginEnd = dp(14)
            })
        }

        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            addView(content, row())
            addView(Space(activity), LinearLayout.LayoutParams(1, dp(20), 1f))
            addView(art(R.drawable.auth_footer_waves, ImageView.ScaleType.FIT_XY),
                LinearLayout.LayoutParams(-1, dp(68)))
        }

        return ScrollView(activity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            background = gradient(0, 0xffe2f5eb.toInt(), 0xfff5fbf8.toInt(), 0xffe7f9f0.toInt())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setOnApplyWindowInsetsListener { _, insets ->
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    val ime = insets.getInsets(WindowInsets.Type.ime())
                    setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
                    insets
                }
            }
            addView(page, FrameLayout.LayoutParams(-1, -2))
            content.requestFocus()
        }
    }

    private fun header() = FrameLayout(activity).apply {
        val brand = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(22), 0, 0)
            addView(art(R.drawable.herebuy_crystal_logo), LinearLayout.LayoutParams(dp(90), dp(80)))
            addView(label(R.string.hb_welcome_brand, 32f, forest, 800).apply {
                val name = text.toString()
                text = SpannableString(name).apply {
                    val accent = name.indexOf("Buy")
                    if (accent >= 0) setSpan(ForegroundColorSpan(0xff00a83e.toInt()), accent, length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }, row(3))
            addView(label(R.string.hb_welcome_subtitle, 14f, 0xff496f64.toInt(), 500), row(4).apply {
                marginStart = dp(18)
                marginEnd = dp(18)
            })
            addView(object : FrameLayout(activity) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val height = (MeasureSpec.getSize(widthMeasureSpec) * 0.292f).roundToInt()
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
                }
            }.apply {
                addView(art(R.drawable.auth_landscape_halo, ImageView.ScaleType.FIT_XY),
                    FrameLayout.LayoutParams(-1, -1))
                addView(art(R.drawable.herebuy_sign_in_landscape),
                    FrameLayout.LayoutParams(-1, -1, Gravity.BOTTOM))
            }, row(3))
        }
        addView(brand, FrameLayout.LayoutParams(-1, -2))
        listOf(Gravity.LEFT, Gravity.RIGHT).forEach { edge ->
            addView(art(R.drawable.auth_corner_leaves, ImageView.ScaleType.FIT_XY).apply {
                if (edge == Gravity.RIGHT) scaleX = -1f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRenderEffect(RenderEffect.createBlurEffect(dp(2).toFloat(), dp(2).toFloat(), Shader.TileMode.DECAL))
                }
            }, FrameLayout.LayoutParams(dp(46), dp(82), Gravity.TOP or edge).apply { topMargin = dp(12) })
        }
    }

    private fun form() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false
        clipToPadding = false
        setPadding(dp(17), dp(25), dp(17), dp(20))
        background = gradient(25, 0xfffcfdfd.toInt(), 0xfff2faf7.toInt(), stroke = Color.WHITE)
        tintShadow(this, 8)

        addView(label(R.string.hb_auth_welcome_back, 28f, forest, 800).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        }, row())
        addView(label(R.string.hb_auth_description, 14f, muted), row(6))

        identifierInput = inputField(
            R.string.hb_auth_identifier,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            EditorInfo.IME_ACTION_NEXT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setAutofillHints(View.AUTOFILL_HINT_USERNAME)
        }
        passwordInput = inputField(
            R.string.hb_auth_password,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            EditorInfo.IME_ACTION_DONE
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_DONE || !signInButton.isEnabled) return@setOnEditorActionListener false
                submit()
                true
            }
        }
        addView(field(identifierInput, R.drawable.ic_auth_mail), row(28))
        addView(field(passwordInput, R.drawable.ic_auth_lock, passwordToggle()), row(10))

        addView(label(R.string.hb_auth_forgot_password, 14f, emerald, 500).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            minimumHeight = dp(44)
            isFocusable = true
            setOnClickListener { Toast.makeText(activity, R.string.hb_auth_reset_unavailable, Toast.LENGTH_SHORT).show() }
        }, row(2))

        statusText = label(null, 13f, muted).apply {
            visibility = View.GONE
        }
        addView(statusText, row(6))

        signInButton = Button(activity).apply {
            setText(R.string.hb_welcome_sign_in)
            isAllCaps = false
            textSize = 18f
            typeface = font(700)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            stateListAnimator = null
            setPaddingRelative(dp(17), dp(9), dp(17), dp(9))
            val balance = ColorDrawable(Color.TRANSPARENT).apply { setBounds(0, 0, dp(21), dp(21)) }
            setCompoundDrawablesRelative(balance, null, arrow(Color.WHITE), null)
            background = interactive(gradient(28, 0xff1abc52.toInt(), 0xff00543a.toInt(),
                stroke = 0xff37c776.toInt(), orientation = GradientDrawable.Orientation.TL_BR), 0x30ffffff)
            tintShadow(this, 5)
            setOnClickListener { submit() }
        }
        addView(signInButton, row(3))

        addView(divider(), row(14))
        addView(socialProviders(), row(12))
        addView(Button(activity).apply {
            val prompt = activity.getString(R.string.hb_auth_create_account_prompt)
            val action = activity.getString(R.string.hb_auth_create_account)
            text = SpannableString("$prompt   $action").apply {
                val start = length - action.length
                setSpan(ForegroundColorSpan(emerald), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(StyleSpan(Typeface.BOLD), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            isAllCaps = false
            textSize = 14f
            typeface = font(500)
            setTextColor(forest)
            gravity = Gravity.CENTER
            minHeight = dp(44)
            stateListAnimator = null
            setPaddingRelative(dp(12), dp(8), dp(12), dp(8))
            val balance = ColorDrawable(Color.TRANSPARENT).apply { setBounds(0, 0, dp(21), dp(21)) }
            setCompoundDrawablesRelative(balance, null, arrow(emerald), null)
            background = interactive(gradient(24, 0xffe9f8f0.toInt(), 0xffddf3e8.toInt()))
            setOnClickListener { onCreateAccount() }
        }, row(21))
    }

    private fun inputField(hintText: Int, inputTypeValue: Int, action: Int) = EditText(activity).apply {
        setHint(hintText)
        textSize = 14f
        setTextColor(forest)
        setHintTextColor(muted)
        inputType = inputTypeValue
        imeOptions = action
        typeface = font(400)
        setSingleLine(true)
        setPaddingRelative(0, dp(9), dp(8), dp(9))
        background = null
    }

    private fun field(input: EditText, icon: Int, end: View? = null) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPaddingRelative(dp(17), 0, if (end == null) dp(7) else dp(2), 0)
        background = gradient(14, 0xfff3fbf7.toInt(), 0xffecf8f2.toInt(), stroke = 0xff9dcbb7.toInt())
        tintShadow(this, 2)
        addView(art(icon).apply { setColorFilter(forest) }, LinearLayout.LayoutParams(dp(21), dp(21)).apply {
            marginEnd = dp(15)
        })
        addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        end?.let { addView(it, LinearLayout.LayoutParams(dp(48), dp(48))) }
    }

    private fun passwordToggle() = ImageButton(activity).apply {
        setImageResource(R.drawable.ic_password_hidden)
        setColorFilter(forest)
        contentDescription = activity.getString(R.string.hb_auth_show_password)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(13), dp(13), dp(13), dp(13))
        background = interactive(gradient(14, Color.TRANSPARENT, Color.TRANSPARENT))
        setOnClickListener {
            val show = passwordInput.transformationMethod is PasswordTransformationMethod
            val start = passwordInput.selectionStart
            val end = passwordInput.selectionEnd
            passwordInput.transformationMethod = if (show) null else PasswordTransformationMethod.getInstance()
            if (start >= 0 && end >= 0) passwordInput.setSelection(start, end)
            setImageResource(if (show) R.drawable.ic_password_visible else R.drawable.ic_password_hidden)
            contentDescription = activity.getString(if (show) R.string.hb_auth_hide_password else R.string.hb_auth_show_password)
        }
    }

    private fun divider() = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(16), 0)
        fun line() = View(activity).apply { setBackgroundColor(0xffcad8d3.toInt()) }
        addView(line(), LinearLayout.LayoutParams(0, dp(1), 1f))
        addView(label(R.string.hb_auth_continue_with, 13f, muted).apply {
            setPadding(dp(8), 0, dp(8), 0)
        })
        addView(line(), LinearLayout.LayoutParams(0, dp(1), 1f))
    }

    private fun socialProviders() = LinearLayout(activity).apply {
        gravity = Gravity.CENTER
        clipChildren = false
        clipToPadding = false
        listOf(
            "Google" to R.drawable.ic_social_google,
            "Facebook" to R.drawable.ic_social_facebook,
            "Apple" to R.drawable.ic_social_apple
        ).forEachIndexed { index, (provider, icon) ->
            addView(ImageButton(activity).apply {
                setImageResource(icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(15), dp(13), dp(15), dp(13))
                background = interactive(gradient(21, Color.WHITE, 0xffeef9f4.toInt(), stroke = 0xffcce9de.toInt()))
                tintShadow(this, 4)
                contentDescription = activity.getString(R.string.hb_auth_continue_provider, provider)
                setOnClickListener {
                    Toast.makeText(activity, activity.getString(R.string.hb_auth_provider_unavailable, provider),
                        Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(dp(54), dp(51)).apply {
                if (index > 0) marginStart = dp(16)
            })
        }
    }

    private fun art(resource: Int, fit: ImageView.ScaleType = ImageView.ScaleType.FIT_CENTER) =
        ImageView(activity).apply {
            setImageResource(resource)
            scaleType = fit
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    private fun label(resource: Int?, size: Float, color: Int, weight: Int = 400) = TextView(activity).apply {
        resource?.let { setText(it) }
        textSize = size
        setTextColor(color)
        typeface = font(weight)
        gravity = Gravity.CENTER
        includeFontPadding = false
    }

    private fun font(weight: Int) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Typeface.create(Typeface.SANS_SERIF, weight, false)
    } else {
        when {
            weight >= 700 -> Typeface.DEFAULT_BOLD
            weight >= 500 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            else -> Typeface.SANS_SERIF
        }
    }

    private fun arrow(color: Int) = requireNotNull(activity.getDrawable(R.drawable.ic_welcome_arrow)).mutate().apply {
        setTint(color)
        setBounds(0, 0, dp(21), dp(21))
    }

    private fun gradient(
        radius: Int,
        vararg colors: Int,
        stroke: Int? = null,
        orientation: GradientDrawable.Orientation = GradientDrawable.Orientation.TOP_BOTTOM
    ) = GradientDrawable(orientation, colors).apply {
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }

    private fun interactive(shape: GradientDrawable, ripple: Int = 0x18006d46) = RippleDrawable(
        ColorStateList.valueOf(ripple),
        shape,
        GradientDrawable().apply {
            cornerRadius = shape.cornerRadius
            setColor(Color.WHITE)
        }
    )

    private fun tintShadow(view: View, depth: Int) {
        view.elevation = dp(depth).toFloat()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            view.outlineAmbientShadowColor = mintShadow
            view.outlineSpotShadowColor = mintShadow
        }
    }

    private fun row(top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    /** Validates form fields and submits the requested API operation. */
    private fun submit() {
        val identifier = identifierInput.text.toString().trim()
        val password = passwordInput.text.toString()
        val isEmail = identifier.contains('@') && identifier.matches(
            Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        )
        val isPhone = identifier.matches(Regex("^\\+[1-9]\\d{7,14}$"))
        if (!isEmail && !isPhone) {
            return showMessage("Enter a valid email or phone number with country code.", true)
        }
        if (password.length < 8) return showMessage("Password must be at least 8 characters.", true)

        setLoading(true)
        onSignIn(identifier, password) { message, isError ->
            setLoading(false)
            showMessage(message, isError)
        }
    }

    /** Updates controls to show or clear an in-progress request. */
    private fun setLoading(loading: Boolean) {
        signInButton.isEnabled = !loading
        identifierInput.isEnabled = !loading
        passwordInput.isEnabled = !loading
        signInButton.setText(if (loading) R.string.hb_auth_signing_in else R.string.hb_welcome_sign_in)
        if (loading) showMessage("Connecting to HereBuy API...", false)
    }

    /** Displays a user-facing status or form validation message. */
    fun showMessage(message: String, isError: Boolean = false) {
        statusText.text = message
        statusText.setTextColor(if (isError) activity.getColor(R.color.hb_error_text) else muted)
        statusText.visibility = View.VISIBLE
    }

    /** Converts a density-independent pixel value to screen pixels. */
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
}
