// FILE GUIDE: Loads the signed-in seller listings and renders loading, empty, error, and listing-card states.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest.ui.home

import android.app.Activity
import android.app.AlertDialog
import android.widget.EditText
import android.widget.Toast
import android.text.InputType
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nearnest.data.remote.AuthRepository
import com.nearnest.data.remote.ListingItem
import com.nearnest.data.remote.MarketplaceMoney
import com.nearnest.data.remote.MyListingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Implements the selling hub, showing the user's listings and an action to sell another item. */

class MyListingsScreen(
    private val activity: Activity,
    private val onSellNew: () -> Unit,
    private val onClose: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repository = MyListingsRepository()
    private lateinit var content: LinearLayout
    private lateinit var status: TextView
    private lateinit var addButton: Button

    /** Builds and returns this component's Android view hierarchy. */
    fun createView(): View {
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(246, 248, 246))
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(18))
            setBackgroundColor(Color.WHITE)
        }
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(TextView(activity).apply {
            text = "Your listings"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(24, 67, 42))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        headerRow.addView(TextView(activity).apply {
            text = "Back"
            textSize = 14f
            setTextColor(Color.rgb(24, 130, 91))
            setPadding(dp(12), dp(10), dp(4), dp(10))
            setOnClickListener { onClose() }
        })
        header.addView(headerRow)
        header.addView(TextView(activity).apply {
            text = "Manage the items you're offering to your neighborhood."
            textSize = 14f
            setTextColor(Color.rgb(99, 112, 103))
            setPadding(0, dp(5), dp(38), 0)
        })
        page.addView(header, LinearLayout.LayoutParams(-1, -2))

        addButton = Button(activity).apply {
            text = "Sell an item"
            setTextColor(Color.WHITE)
            backgroundTintList = null
            background = GradientDrawable().apply {
                setColor(Color.rgb(20, 122, 67))
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener { onSellNew() }
        }
        status = TextView(activity).apply {
            textSize = 14f
            setTextColor(Color.rgb(83, 101, 117))
            setPadding(dp(20), dp(20), dp(20), dp(12))
        }
        page.addView(status, LinearLayout.LayoutParams(-1, -2))
        content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(20))
        }
        page.addView(ScrollView(activity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content, LinearLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(addButton, LinearLayout.LayoutParams(-1, dp(52)).apply {
            setMargins(dp(16), dp(8), dp(16), dp(12))
        })
        load()
        return page
    }

    /** Cancels this screen's coroutine scope and releases its pending work. */
    fun onDestroy() = scope.cancel()

    /** Reloads the current screen's remote or account data. */
    fun refresh() = load()

    /** Loads remote data and updates the screen's loading, error, and result states. */
    private fun load() {
        if (!::status.isInitialized) return
        status.text = "Loading your listings..."
        content.removeAllViews()
        addButton.isEnabled = false
        val token = AuthRepository(activity).getAccessToken()
        if (token.isNullOrBlank()) {
            status.text = "Please sign in again to view your listings."
            addButton.isEnabled = true
            return
        }
        scope.launch {
            try {
                val listings = repository.getMine(token)
                render(listings)
            } catch (error: Exception) {
                status.text = error.localizedMessage ?: "Could not load your listings. Tap to retry."
                status.setOnClickListener { load() }
            } finally {
                addButton.isEnabled = true
            }
        }
    }

    /** Displays the supplied records in the screen's content area. */
    private fun render(listings: List<ListingItem>) {
        status.setOnClickListener(null)
        if (listings.isEmpty()) {
            status.text = "No listings yet. Sell an item and it'll appear here for you to manage."
            return
        }
        status.text = "${listings.size} ${if (listings.size == 1) "listing" else "listings"}"
        listings.forEach { listing ->
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), Color.rgb(226, 232, 237))
                }
            }
            val titleRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(TextView(activity).apply {
                text = listing.title
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(24, 67, 42))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            val state = when (listing.status.lowercase()) {
                "available" -> "For sale"
                "reserved" -> "Reserved"
                "sold" -> "Sold"
                "unavailable" -> "Currently unavailable"
                else -> listing.status.replaceFirstChar { it.uppercase() }
            }
            titleRow.addView(TextView(activity).apply {
                text = state
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(24, 105, 60))
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    setColor(Color.rgb(232, 244, 234))
                    cornerRadius = dp(20).toFloat()
                }
            })
            card.addView(titleRow)
            card.addView(TextView(activity).apply {
                text = "${MarketplaceMoney.formatMinor(listing.effectivePriceMinorUnits, listing.currencyCode, listing.currencyExponent)} / ${listing.quantityUnit}  ·  ${listing.category}"
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(24, 130, 91))
                setPadding(0, dp(7), 0, 0)
            })
            card.addView(TextView(activity).apply {
                text = "${MarketplaceMoney.formatQuantity(listing.availableQuantity, listing.quantityUnit)} available · ${listing.reservedQuantity} reserved · ${listing.soldQuantity} sold"
                textSize = 13f
                setTextColor(Color.rgb(83, 101, 117))
                setPadding(0, dp(4), 0, 0)
            })
            if (listing.description.isNotBlank()) card.addView(TextView(activity).apply {
                text = listing.description
                textSize = 14f
                setTextColor(Color.rgb(83, 101, 117))
                setPadding(0, dp(6), 0, 0)
            })
            if (listing.pickupArea.isNotBlank()) card.addView(TextView(activity).apply {
                text = "Pickup: ${listing.pickupArea}"
                textSize = 13f
                setTextColor(Color.rgb(108, 122, 135))
                setPadding(0, dp(6), 0, 0)
            })
            card.addView(Button(activity).apply {
                text = "Restock"; isAllCaps = false
                setOnClickListener { showRestock(listing) }
            })
            content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
    }

    private fun showRestock(listing: ListingItem) {
        val input = EditText(activity).apply { hint = "Quantity to add (${listing.quantityUnit})"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL }
        val prefs = activity.getSharedPreferences("inventory-restock", Activity.MODE_PRIVATE)
        val pendingKey = "${listing.sellerId}:${listing.id}"
        val saved = prefs.getString(pendingKey, null)?.split('|')
        if (saved?.size == 2) input.setText(saved[1])
        val dialog = AlertDialog.Builder(activity).setTitle("Restock ${listing.title}")
            .setView(input).setNegativeButton("Close", null).setPositiveButton("Add stock", null).create()
        dialog.setOnShowListener {
            val submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            submit.setOnClickListener {
                val quantity = runCatching { MarketplaceMoney.parseQuantity(input.text.toString(), listing.quantityUnit).toPlainString() }.getOrNull()
                if (quantity == null) { input.error = "Enter a valid quantity"; return@setOnClickListener }
                val stored = prefs.getString(pendingKey, null)?.split('|')
                if (stored?.size == 2 && stored[1] != quantity) { input.error = "Retry the pending quantity first: ${stored[1]}"; return@setOnClickListener }
                val key = stored?.firstOrNull() ?: java.util.UUID.randomUUID().toString()
                prefs.edit().putString(pendingKey, "$key|$quantity").commit()
                val token = AuthRepository(activity).getAccessToken() ?: return@setOnClickListener
                submit.isEnabled = false; input.isEnabled = false
                scope.launch {
                    try {
                        repository.restock(token, listing.id, quantity, key)
                        prefs.edit().remove(pendingKey).apply()
                        dialog.dismiss(); refresh()
                    } catch (error: Exception) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        if (error is com.nearnest.data.remote.ApiException && error.statusCode in setOf(403, 404, 409, 422)) prefs.edit().remove(pendingKey).apply()
                        Toast.makeText(activity, error.localizedMessage ?: "Restock failed. Retry the same quantity.", Toast.LENGTH_LONG).show()
                    } finally { submit.isEnabled = true; input.isEnabled = true }
                }
            }
        }
        dialog.show()
    }

    /** Converts a density-independent pixel value to screen pixels. */
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
}
