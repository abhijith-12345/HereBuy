package com.nearnest.ui.profile

import android.app.Activity
import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nearnest.R
import com.nearnest.data.remote.ApiUser

/** Full-screen editor for the signed-in user's basic profile details. */
class EditProfileScreen(
    private val activity: Activity,
    private val user: ApiUser
) {
    private val preferences = activity.getSharedPreferences("herebuy_profile", Activity.MODE_PRIVATE)
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    fun show() {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(activity.getColor(R.color.hb_screen_background))
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
            addView(TextView(activity).apply {
                text = "‹"
                textSize = 34f
                setTextColor(activity.getColor(R.color.hb_text_primary))
                gravity = Gravity.CENTER
                contentDescription = "Back"
                setOnClickListener { dialog.dismiss() }
            }, LinearLayout.LayoutParams(dp(44), dp(48)))
            addView(TextView(activity).apply {
                text = "Edit profile"
                textSize = 21f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(activity.getColor(R.color.hb_text_primary))
                setPadding(dp(8), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        page.addView(header)
        val fields = listOf(
            "Full name" to (preferences.getString("profile_name", user.displayName) ?: user.displayName),
            "Email" to (preferences.getString("profile_email", user.email.orEmpty()) ?: user.email.orEmpty()),
            "Phone number" to (preferences.getString("profile_phone", user.phoneNumber.orEmpty()) ?: user.phoneNumber.orEmpty()),
            "Address" to (preferences.getString("profile_address", "") ?: "")
        )
        val inputs = mutableListOf<EditText>()
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(24))
        }
        fields.forEach { (label, value) ->
            body.addView(TextView(activity).apply {
                text = label
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(activity.getColor(R.color.hb_text_secondary))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            val input = EditText(activity).apply {
                setText(value)
                textSize = 16f
                setTextColor(activity.getColor(R.color.hb_text_primary))
                setSingleLine(label != "Address")
                if (label == "Address") minLines = 2
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    setColor(activity.getColor(R.color.hb_card_background))
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), activity.getColor(R.color.hb_border))
                }
            }
            inputs += input
            body.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        }
        page.addView(ScrollView(activity).apply { addView(body) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        val save = TextView(activity).apply {
            text = "Save changes"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(activity.getColor(R.color.hb_text_on_primary))
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(activity.getColor(R.color.hb_deep_emerald))
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener {
                preferences.edit()
                    .putString("profile_name", inputs[0].text.toString().trim())
                    .putString("profile_email", inputs[1].text.toString().trim())
                    .putString("profile_phone", inputs[2].text.toString().trim())
                    .putString("profile_address", inputs[3].text.toString().trim())
                    .apply()
                dialog.dismiss()
            }
        }
        page.addView(save, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(22), dp(10), dp(22), dp(24))
        })
        dialog.setContentView(page)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dialog.show()
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    }
}
