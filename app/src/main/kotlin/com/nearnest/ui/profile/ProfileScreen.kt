// FILE GUIDE: Shows account information, privacy details, app version, and sign-out controls.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest.ui.profile

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nearnest.BuildConfig
import com.nearnest.data.remote.ApiUser

/** Implements the signed-in user profile screen. */

class ProfileScreen(
    private val activity: Activity,
    private val currentUser: ApiUser,
    private val onSignOut: () -> Unit,
    private val onOpenConversation: (String) -> Unit = {}
) {
    private val transactions by lazy { TransactionUi(activity, currentUser.id, openConversation = onOpenConversation) }
    fun dispose() = transactions.dispose()

    private var avatarView: ImageView? = null

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_PROFILE_PHOTO || resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        runCatching {
            activity.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.getSharedPreferences(PREFERENCES, Activity.MODE_PRIVATE)
            .edit().putString(PROFILE_PHOTO_URI, uri.toString()).apply()
        showProfilePhoto(uri)
    }

    private fun showProfilePhoto(uri: Uri) {
        avatarView?.let { image ->
            image.setImageURI(uri)
            image.visibility = View.VISIBLE
        }
    }

    /** Builds and returns this component's Android view hierarchy. */
    fun createView(bottomBarHeightDp: Int): View {
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(bottomBarHeightDp + 24))
            setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_screen_background))
        }

        content.addView(accountCard(), LinearLayout.LayoutParams(-1, dp(250)))
        content.addView(profileStatsRow(), LinearLayout.LayoutParams(-1, dp(124)).apply {
            leftMargin = dp(12)
            rightMargin = dp(12)
            topMargin = dp(8)
        })
        listOf(
            Triple("My Listings", "Manage your products", "▣"),
            Triple("My Transactions", "View purchases and sales history", "▤"),
            Triple("Location & Privacy", "Manage location access and visibility", "⌖"),
            Triple("Notifications", "Message, pickup and offer reminders", "♧"),
            Triple("Account & Security", "Update your details and password", "◇"),
            Triple("About HereBuy", "Neighbourhood listings, picked up locally.  Version ${BuildConfig.VERSION_NAME}", "ⓘ")
        ).forEach { (title, description, icon) ->
            content.addView(menuRow(icon, title, description) {
                when (title) {
                    "My Transactions" -> transactions.history()
                    "Location & Privacy" -> activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", activity.packageName, null)
                    })
                    else -> android.widget.Toast.makeText(activity, "$title will be available soon.", android.widget.Toast.LENGTH_SHORT).show()
                }
            }, cardLayout(top = 8))
        }
        content.addView(actionButton("⇥   Sign Out", onSignOut, destructive = true),
            LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(18) })

        return ScrollView(activity).apply {
            isFillViewport = true
            setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_screen_background))
            isVerticalScrollBarEnabled = false
            addView(content, FrameLayout.LayoutParams(-1, -2))
        }
    }

    /** Refreshes profile data currently shown on screen. */
    fun refresh() {
        transactions.refreshOpenViews()
    }

    private fun contactCard(): View = cardContainer().apply {
        orientation = LinearLayout.HORIZONTAL
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(activity).apply {
                text = "✉   ${currentUser.email}"
                textSize = 13f
                setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
                maxLines = 1
            })
            addView(TextView(activity).apply {
                text = "☎   Phone number"
                textSize = 13f
                setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
                setPadding(0, dp(10), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        View(activity).apply { setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_border)) }
            .also { addView(it, LinearLayout.LayoutParams(dp(1), dp(48))) }
        addView(TextView(activity).apply {
            text = "⌖   Location\\n      Edit"
            textSize = 13f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
            setPadding(dp(12), 0, 0, 0)
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener {
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", activity.packageName, null)
                })
            }
        }, LinearLayout.LayoutParams(dp(142), dp(58)))
    }

    private fun menuRow(icon: String, title: String, description: String, onClick: () -> Unit): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = GradientDrawable().apply {
                setColor(activity.getColor(com.nearnest.R.color.hb_card_background))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), activity.getColor(com.nearnest.R.color.hb_border))
            }
            elevation = dp(1).toFloat()
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(TextView(activity).apply {
                text = icon
                textSize = 25f
                setTextColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    setColor(activity.getColor(com.nearnest.R.color.hb_screen_background))
                    cornerRadius = dp(12).toFloat()
                }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, dp(4), 0)
                addView(TextView(activity).apply {
                    text = title
                    textSize = 15f
                    setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                })
                addView(TextView(activity).apply {
                    text = description
                    textSize = 12f
                    setTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
                    maxLines = 1
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(activity).apply {
                text = "›"
                textSize = 27f
                setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
            })
        }

    /** Builds the profile header with a landscape, overlapping avatar, and picture picker. */
    private fun accountCard(): View {
        val header = FrameLayout(activity)
        header.addView(ProfileBannerView(activity), FrameLayout.LayoutParams(-1, dp(150)))
        header.addView(TextView(activity).apply {
            text = "Profile"
            textSize = 26f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(22)
            topMargin = dp(30)
        })
        header.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(13), dp(9), dp(15), dp(9))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), Color.argb(90, 20, 122, 67))
            }
            elevation = dp(2).toFloat()
            addView(ImageView(activity).apply {
                setImageResource(android.R.drawable.ic_menu_edit)
                setColorFilter(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
                contentDescription = null
            }, LinearLayout.LayoutParams(dp(16), dp(16)))
            addView(TextView(activity).apply {
                text = "Edit profile"
                textSize = 13f
                setTextColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(7), 0, 0, 0)
            })
            isClickable = true
            isFocusable = true
            contentDescription = "Edit profile"
            setOnClickListener { EditProfileScreen(activity, currentUser).show() }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(18)
            topMargin = dp(26)
        })
        val whiteBase = View(activity).apply {
            background = GradientDrawable().apply {
                setColor(activity.getColor(com.nearnest.R.color.hb_screen_background))
                cornerRadii = floatArrayOf(dp(26).toFloat(), dp(26).toFloat(), dp(26).toFloat(), dp(26).toFloat(), 0f, 0f, 0f, 0f)
            }
        }
        header.addView(whiteBase, FrameLayout.LayoutParams(-1, dp(126), Gravity.BOTTOM))

        val avatarStack = FrameLayout(activity)
        val avatarSize = dp(92)
        avatarStack.addView(TextView(activity).apply {
            text = currentUser.displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            textSize = 36f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_white))
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
                setStroke(dp(4), activity.getColor(com.nearnest.R.color.hb_white))
            }
        }, FrameLayout.LayoutParams(avatarSize, avatarSize, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        val photo = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activity.getColor(com.nearnest.R.color.hb_card_background))
                setStroke(dp(4), activity.getColor(com.nearnest.R.color.hb_white))
            }
            clipToOutline = true
            visibility = View.GONE
            contentDescription = "Profile picture"
        }
        avatarView = photo
        avatarStack.addView(photo, FrameLayout.LayoutParams(avatarSize, avatarSize, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        avatarStack.addView(ImageView(activity).apply {
            setImageResource(android.R.drawable.ic_menu_camera)
            setColorFilter(activity.getColor(com.nearnest.R.color.hb_heading))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activity.getColor(com.nearnest.R.color.hb_card_background))
                setStroke(dp(2), activity.getColor(com.nearnest.R.color.hb_deep_emerald))
            }
            setPadding(dp(7), dp(7), dp(7), dp(7))
            contentDescription = "Change profile picture"
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                activity.startActivityForResult(picker, REQUEST_PROFILE_PHOTO)
            }
        }, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(56)
            rightMargin = dp(2)
        })
        header.addView(avatarStack, FrameLayout.LayoutParams(dp(104), dp(94), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(77)
        })
        header.addView(TextView(activity).apply {
            text = currentUser.displayName
            textSize = 16f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = dp(176) })
        header.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(16), dp(6))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(48, 91, 170), Color.rgb(25, 52, 112))
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.rgb(177, 220, 255))
            }
            elevation = dp(3).toFloat()
            addView(VerificationBadgeView(activity), LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(TextView(activity).apply {
                text = "Get verified"
                textSize = 13f
                setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(7), 0, 0, 0)
            })
            isClickable = true
            isFocusable = true
            contentDescription = "Get verified"
            setOnClickListener {
                android.widget.Toast.makeText(activity, "Verification will be available soon.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(203)
        })

        activity.getSharedPreferences(PREFERENCES, Activity.MODE_PRIVATE)
            .getString(PROFILE_PHOTO_URI, null)?.let { showProfilePhoto(Uri.parse(it)) }
        return header
    }

    /** Shows profile summary metrics in four compact columns. */
    private fun profileStatsRow(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(10), dp(6), dp(10))
        background = GradientDrawable().apply {
            setColor(activity.getColor(com.nearnest.R.color.hb_screen_background))
            cornerRadius = dp(18).toFloat()
        }
        val metrics = listOf(
            Triple(MetricSymbolView.Kind.PURCHASES, "—", "Purchases"),
            Triple(MetricSymbolView.Kind.SALES, "—", "Sales"),
            Triple(MetricSymbolView.Kind.CONVERSATIONS, "—", "Conversations"),
            Triple(MetricSymbolView.Kind.RATING, "—", "Seller rating")
        )
        metrics.forEach { (symbol, value, label) ->
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                addView(MetricSymbolView(activity, symbol), LinearLayout.LayoutParams(dp(34), dp(34)))
                addView(TextView(activity).apply {
                    text = value
                    textSize = 16f
                    setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
                addView(TextView(activity).apply {
                    text = label
                    textSize = 12f
                    setTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
                    gravity = Gravity.CENTER
                    maxLines = 2
                }, LinearLayout.LayoutParams(-1, -2))
            }, LinearLayout.LayoutParams(0, -1, 1f))
        }
    }

    /** Draws the glossy ticket-shaped verification checkmark. */
    private inner class VerificationBadgeView(context: android.content.Context) : View(context) {
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = resources.displayMetrics.density * 2.3f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val size = minOf(width, height).toFloat()
            val cx = width / 2f
            val cy = height / 2f
            val outer = size * .48f
            val inner = size * .40f
            val ticket = Path()
            for (point in 0 until 24) {
                val angle = Math.PI * point / 12.0 - Math.PI / 2.0
                val radius = if (point % 2 == 0) outer else inner
                val x = cx + (kotlin.math.cos(angle) * radius).toFloat()
                val y = cy + (kotlin.math.sin(angle) * radius).toFloat()
                if (point == 0) ticket.moveTo(x, y) else ticket.lineTo(x, y)
            }
            ticket.close()
            badgePaint.shader = android.graphics.LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                Color.rgb(145, 215, 255), Color.rgb(33, 119, 232),
                android.graphics.Shader.TileMode.CLAMP
            )
            canvas.drawPath(ticket, badgePaint)
            badgePaint.shader = null
            badgePaint.color = Color.argb(85, 255, 255, 255)
            canvas.drawOval(cx - size * .2f, cy - size * .31f, cx + size * .2f, cy - size * .16f, badgePaint)
            canvas.drawLine(cx - size * .21f, cy, cx - size * .05f, cy + size * .16f, checkPaint)
            canvas.drawLine(cx - size * .05f, cy + size * .16f, cx + size * .24f, cy - size * .18f, checkPaint)
        }
    }

    /** Draws lightweight line icons for the profile metrics without adding image assets. */
    private class MetricSymbolView(context: android.content.Context, private val kind: Kind) : View(context) {
        enum class Kind { PURCHASES, SALES, CONVERSATIONS, RATING }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.getColor(com.nearnest.R.color.hb_deep_emerald)
            style = Paint.Style.STROKE
            strokeWidth = resources.displayMetrics.density * 3.2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.save()
            canvas.scale(width / 24f, height / 24f)
            paint.style = Paint.Style.FILL
            paint.shader = android.graphics.LinearGradient(
                0f, 2f, 0f, 22f, Color.rgb(35, 145, 78), Color.rgb(6, 78, 39),
                android.graphics.Shader.TileMode.CLAMP
            )
            when (kind) {
                Kind.PURCHASES -> {
                    canvas.drawRoundRect(4f, 8f, 20f, 21f, 3f, 3f, paint)
                    paint.style = Paint.Style.STROKE
                    paint.color = Color.rgb(6, 78, 39)
                    paint.strokeWidth = 2.4f
                    canvas.drawArc(8f, 3f, 16f, 13f, 180f, 180f, false, paint)
                    paint.style = Paint.Style.FILL
                    paint.shader = null
                    paint.color = Color.argb(90, 255, 255, 255)
                    canvas.drawRoundRect(5f, 9f, 19f, 12f, 2f, 2f, paint)
                }
                Kind.SALES -> {
                    val cart = Path().apply {
                        moveTo(2f, 4f); lineTo(5f, 5f); lineTo(7f, 16f); lineTo(19f, 16f)
                        lineTo(22f, 8f); lineTo(7f, 8f); lineTo(6f, 6f); lineTo(3f, 5f); close()
                    }
                    canvas.drawPath(cart, paint)
                    paint.shader = null
                    paint.color = Color.rgb(6, 78, 39)
                    canvas.drawCircle(9f, 20f, 2f, paint)
                    canvas.drawCircle(18f, 20f, 2f, paint)
                    paint.color = Color.argb(100, 255, 255, 255)
                    canvas.drawLine(8f, 10f, 19f, 10f, paint)
                }
                Kind.CONVERSATIONS -> {
                    val bubble = Path().apply {
                        moveTo(5f, 4f); lineTo(19f, 4f); quadTo(21f, 4f, 21f, 6f)
                        lineTo(21f, 15f); quadTo(21f, 17f, 19f, 17f); lineTo(11f, 17f)
                        lineTo(6f, 21f); lineTo(7f, 16f); lineTo(5f, 16f); quadTo(3f, 16f, 3f, 14f)
                        lineTo(3f, 6f); quadTo(3f, 4f, 5f, 4f); close()
                    }
                    canvas.drawPath(bubble, paint)
                    paint.shader = null
                    paint.color = Color.argb(145, 255, 255, 255)
                    canvas.drawRoundRect(7f, 8f, 17f, 9.5f, 1f, 1f, paint)
                    canvas.drawRoundRect(7f, 12f, 15f, 13.5f, 1f, 1f, paint)
                }
                Kind.RATING -> {
                    val star = Path()
                    for (point in 0 until 10) {
                        val angle = Math.PI * point / 5.0 - Math.PI / 2.0
                        val radius = if (point % 2 == 0) 10f else 4.5f
                        val x = 12f + (kotlin.math.cos(angle) * radius).toFloat()
                        val y = 12f + (kotlin.math.sin(angle) * radius).toFloat()
                        if (point == 0) star.moveTo(x, y) else star.lineTo(x, y)
                    }
                    star.close()
                    canvas.drawPath(star, paint)
                    paint.shader = null
                    paint.color = Color.argb(100, 255, 255, 255)
                    canvas.drawPath(Path().apply {
                        moveTo(12f, 3f); lineTo(13.5f, 10f); lineTo(19f, 10f); lineTo(13.5f, 12f); close()
                    }, paint)
                }
            }
            paint.shader = null
            canvas.restore()
        }
    }

    /** Draws a lightweight green landscape banner without adding image assets. */
    private inner class ProfileBannerView(context: android.content.Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            paint.shader = android.graphics.LinearGradient(0f, 0f, 0f, h,
                activity.getColor(com.nearnest.R.color.hb_light_sage), activity.getColor(com.nearnest.R.color.hb_light_sage), android.graphics.Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
            paint.color = activity.getColor(com.nearnest.R.color.hb_primary_emerald)
            canvas.drawPath(Path().apply {
                moveTo(0f, h * .66f); cubicTo(w * .2f, h * .48f, w * .32f, h * .82f, w * .52f, h * .61f)
                cubicTo(w * .72f, h * .42f, w * .82f, h * .72f, w, h * .52f); lineTo(w, h); lineTo(0f, h); close()
            }, paint)
            paint.color = activity.getColor(com.nearnest.R.color.hb_secondary_sage)
            canvas.drawPath(Path().apply {
                moveTo(0f, h * .79f); cubicTo(w * .24f, h * .62f, w * .4f, h * .88f, w * .62f, h * .73f)
                cubicTo(w * .8f, h * .61f, w * .9f, h * .78f, w, h * .68f); lineTo(w, h); lineTo(0f, h); close()
            }, paint)
            paint.color = activity.getColor(com.nearnest.R.color.hb_primary_emerald)
            for (x in floatArrayOf(w * .07f, w * .13f, w * .82f, w * .91f)) {
                canvas.drawRect(x - dp(1), h * .47f, x + dp(1), h * .68f, paint)
                canvas.drawOval(x - dp(10), h * .42f, x + dp(10), h * .59f, paint)
            }
        }
    }

    /** Builds a profile information card with a title and description. */
    private fun sectionCard(title: String, description: String): LinearLayout = cardContainer().apply {
        addView(TextView(activity).apply {
            text = title
            textSize = 16f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }, LinearLayout.LayoutParams(-1, -2))
        addView(TextView(activity).apply {
            text = description
            textSize = 14f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
            setLineSpacing(dp(3).toFloat(), 1f)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
    }

    /** Creates the shared profile card container. */
    private fun cardContainer() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = GradientDrawable().apply {
            setColor(activity.getColor(com.nearnest.R.color.hb_card_background))
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), activity.getColor(com.nearnest.R.color.hb_border))
        }
        elevation = dp(1).toFloat()
    }

    /** Builds a profile action button and applies its visual style. */
    private fun actionButton(
        label: String,
        onClick: () -> Unit,
        destructive: Boolean = false
    ) = Button(activity).apply {
        text = label
        setOnClickListener { onClick() }
        if (destructive) {
            setTextColor(activity.getColor(com.nearnest.R.color.hb_error_text))
            backgroundTintList = android.content.res.ColorStateList.valueOf(activity.getColor(com.nearnest.R.color.hb_error_background))
        } else {
            setTextColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
            backgroundTintList = android.content.res.ColorStateList.valueOf(activity.getColor(com.nearnest.R.color.hb_light_sage))
        }
    }

    /** Creates spacing parameters for a profile card. */
    private fun cardLayout(top: Int) = LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = dp(top)
    }

    /** Converts a density-independent pixel value to screen pixels. */
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private companion object {
        const val REQUEST_PROFILE_PHOTO = 9_417
        const val PREFERENCES = "herebuy_profile"
        const val PROFILE_PHOTO_URI = "profile_photo_uri"
    }
}
