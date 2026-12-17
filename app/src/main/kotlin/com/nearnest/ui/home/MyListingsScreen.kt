// FILE GUIDE: Loads the signed-in seller listings and renders loading, empty, error, and listing-card states.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest.ui.home

import android.app.Activity
import android.app.AlertDialog
import android.widget.EditText
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.Toast
import android.text.InputType
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import kotlinx.coroutines.withContext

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
    private lateinit var listingContainer: LinearLayout
    private lateinit var searchField: EditText
    private lateinit var summaryValues: List<TextView>
    private var allListings: List<ListingItem> = emptyList()
    private var selectedFilter: String = "All"
    private val photoCache = mutableMapOf<String, Bitmap?>()
    private val photoRequests = mutableSetOf<String>()

    /** Builds and returns this component's Android view hierarchy. */
    fun createView(): View {
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_screen_background))
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        header.addView(TextView(activity).apply {
            text = "\u2190"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
            background = roundedSurface(com.nearnest.R.color.hb_card_background, com.nearnest.R.color.hb_border, 22)
            contentDescription = "Back"
            isClickable = true
            isFocusable = true
            setOnClickListener { onClose() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
        val headerText = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        headerText.addView(TextView(activity).apply {
            text = "Your Listings"
            textSize = 22f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
        })
        headerText.addView(TextView(activity).apply {
            text = "Manage the items you're offering to your neighborhood."
            textSize = 12f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
        })
        header.addView(headerText, LinearLayout.LayoutParams(0, -2, 1f))
        val headerMenu = TextView(activity).apply {
            text = "\u2190"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
            background = roundedSurface(com.nearnest.R.color.hb_card_background, com.nearnest.R.color.hb_border, 22)
            contentDescription = "Listing options"
            isClickable = true
            isFocusable = true
            setOnClickListener { anchor ->
                PopupMenu(activity, anchor).apply {
                    menu.add("Refresh listings").setOnMenuItemClickListener { load(); true }
                    show()
                }
            }
        }
        header.addView(headerMenu, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(8) })
        page.addView(header, LinearLayout.LayoutParams(-1, -2))

        status = TextView(activity).apply {
            textSize = 13f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
            setPadding(dp(4), dp(10), dp(4), dp(10))
            gravity = Gravity.CENTER
            visibility = View.GONE
            setOnClickListener { load() }
        }
        content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(12))
        }
        content.addView(createSummaryCard(), LinearLayout.LayoutParams(-1, dp(76)).apply { bottomMargin = dp(12) })
        val searchRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val searchBox = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(10), 0)
            background = roundedSurface(com.nearnest.R.color.hb_card_background, com.nearnest.R.color.hb_border, 26)
        }
        searchBox.addView(TextView(activity).apply {
            text = "\u2315"
            textSize = 27f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_primary_emerald))
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(32), dp(42)))
        searchField = EditText(activity).apply {
            hint = "Search your listings..."
            textSize = 14f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
            setHintTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            background = null
            setPadding(dp(8), 0, dp(4), 0)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = renderFilteredListings()
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
        }
        searchBox.addView(searchField, LinearLayout.LayoutParams(0, dp(46), 1f))
        searchRow.addView(searchBox, LinearLayout.LayoutParams(0, dp(48), 1f))
        val filterButton = TextView(activity).apply {
            text = "\u2637"
            textSize = 23f
            gravity = Gravity.CENTER
            setTextColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
            background = roundedSurface(com.nearnest.R.color.hb_light_sage, com.nearnest.R.color.hb_border, 22)
            contentDescription = "Filter listings"
            isClickable = true
            isFocusable = true
            setOnClickListener { anchor ->
                PopupMenu(activity, anchor).apply {
                    listOf("All", "For sale", "Reserved", "Sold", "Unavailable").forEach { option ->
                        menu.add(option).setOnMenuItemClickListener {
                            selectedFilter = option
                            renderFilteredListings()
                            true
                        }
                    }
                    show()
                }
            }
        }
        searchRow.addView(filterButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        content.addView(searchRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        content.addView(status, LinearLayout.LayoutParams(-1, -2))
        listingContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        content.addView(listingContainer, LinearLayout.LayoutParams(-1, -2))
        page.addView(ScrollView(activity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content, LinearLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, 0, 1f))

        addButton = Button(activity).apply {
            text = "\uFF0B   Sell an Item"
            textSize = 16f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            background = roundedSurface(com.nearnest.R.color.hb_deep_emerald, com.nearnest.R.color.hb_deep_emerald, 32)
            setOnClickListener { onSellNew() }
        }
        page.addView(addButton, LinearLayout.LayoutParams(-1, dp(56)).apply {
            setMargins(dp(16), dp(6), dp(16), dp(12))
        })
        load()
        return page
    }

    private fun createSummaryCard(): LinearLayout {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = roundedSurface(com.nearnest.R.color.hb_card_background, com.nearnest.R.color.hb_border, 22)
            elevation = dp(1).toFloat()
        }
        val values = mutableListOf<TextView>()
        val labels = listOf("Listings", "Total stock", "Reserved", "Sold")
        val glyphs = listOf("\u2B21", "\u2B21", "\u2667", "\u25A3")
        labels.forEachIndexed { index, title ->
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val amount = TextView(activity).apply {
                text = "${glyphs[index]}  0"
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
            }
            values += amount
            cell.addView(amount)
            cell.addView(TextView(activity).apply {
                text = title
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
            })
            card.addView(cell, LinearLayout.LayoutParams(0, -1, 1f))
            if (index < labels.lastIndex) card.addView(View(activity).apply {
                setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_border))
            }, LinearLayout.LayoutParams(dp(1), dp(34)))
        }
        summaryValues = values
        return card
    }

    private fun roundedSurface(fill: Int, stroke: Int, radius: Int) = GradientDrawable().apply {
        setColor(activity.getColor(fill))
        cornerRadius = dp(radius).toFloat()
        if (stroke != fill) setStroke(dp(1), activity.getColor(stroke))
    }

    /** Cancels this screen's coroutine scope and releases its pending work. */
    fun onDestroy() = scope.cancel()

    /** Reloads the current screen's remote or account data. */
    fun refresh() = load()

    /** Loads remote data and updates the screen's loading, error, and result states. */
    private fun load() {
        if (!::status.isInitialized) return
        status.text = "Loading your listings..."
        listingContainer.removeAllViews()
        status.visibility = View.VISIBLE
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
        allListings = listings
        val stock = listings.sumOf { it.inventoryQuantity.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO }
        val reserved = listings.sumOf { it.reservedQuantity.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO }
        val sold = listings.sumOf { it.soldQuantity.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO }
        summaryValues[0].text = "\u2B21  ${listings.size}"
        summaryValues[1].text = "\u2B21  ${stock.stripTrailingZeros().toPlainString()}"
        summaryValues[2].text = "\u2667  ${reserved.stripTrailingZeros().toPlainString()}"
        summaryValues[3].text = "\u25A3  ${sold.stripTrailingZeros().toPlainString()}"
        status.setOnClickListener(null)
        if (listings.isEmpty()) {
            status.text = "No listings yet. Sell an item and it'll appear here for you to manage."
            status.visibility = View.VISIBLE
            listingContainer.removeAllViews()
            return
        }
        status.visibility = View.GONE
        renderFilteredListings()
    }

    private fun renderFilteredListings() {
        if (!::listingContainer.isInitialized) return
        listingContainer.removeAllViews()
        val query = if (::searchField.isInitialized) searchField.text.toString().trim() else ""
        val matching = allListings.filter { listing ->
            val state = when (listing.status.lowercase()) {
                "available" -> "For sale"
                "reserved" -> "Reserved"
                "sold" -> "Sold"
                else -> "Unavailable"
            }
            val matchesFilter = selectedFilter == "All" || selectedFilter == state
            val matchesSearch = query.isBlank() || listing.title.contains(query, true) || listing.category.contains(query, true)
            matchesFilter && matchesSearch
        }
        if (matching.isEmpty()) {
            status.text = if (allListings.isEmpty()) "No listings yet. Sell an item and it'll appear here to manage." else "No listings match your search."
            status.visibility = View.VISIBLE
            return
        }
        status.visibility = View.GONE
        matching.forEach { listing ->
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(10), dp(8), dp(10))
                background = roundedSurface(com.nearnest.R.color.hb_card_background, com.nearnest.R.color.hb_border, 24)
                elevation = dp(1).toFloat()
            }
            val photo = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = roundedSurface(com.nearnest.R.color.hb_light_sage, com.nearnest.R.color.hb_light_sage, 18)
                clipToOutline = true
                contentDescription = "${listing.title} photo"
                tag = listing.id
                val cachedPhoto = photoCache[listing.id]
                if (cachedPhoto != null) setImageBitmap(cachedPhoto)
                else setImageDrawable(android.graphics.drawable.ColorDrawable(activity.getColor(com.nearnest.R.color.hb_light_sage)))
            }
            card.addView(photo, LinearLayout.LayoutParams(dp(72), dp(72)).apply { marginEnd = dp(12) })
            loadPhoto(listing, photo)
            val details = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val titleRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(TextView(activity).apply {
                text = listing.title
                textSize = 16f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            val state = when (listing.status.lowercase()) {
                "available" -> "For sale"
                "reserved" -> "Reserved"
                "sold" -> "Sold"
                "unavailable" -> "Unavailable"
                else -> listing.status.replaceFirstChar { it.uppercase() }
            }
            titleRow.addView(TextView(activity).apply {
                text = state
                textSize = 10.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(activity.getColor(when (listing.status.lowercase()) {
                    "sold" -> com.nearnest.R.color.hb_text_secondary
                    "reserved" -> com.nearnest.R.color.hb_pending_text
                    else -> com.nearnest.R.color.hb_deep_emerald
                }))
                setPadding(dp(8), dp(5), dp(8), dp(5))
                background = roundedSurface(
                    if (listing.status.lowercase() == "reserved") com.nearnest.R.color.hb_pending_background else com.nearnest.R.color.hb_light_sage,
                    if (listing.status.lowercase() == "reserved") com.nearnest.R.color.hb_pending_background else com.nearnest.R.color.hb_light_sage, 18)
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) })
            val menu = TextView(activity).apply {
                text = "\u22EE"
                textSize = 22f
                gravity = Gravity.CENTER
                setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
                contentDescription = "${listing.title} options"
                isClickable = true
                isFocusable = true
                setOnClickListener { anchor ->
                    PopupMenu(activity, anchor).apply {
                        menu.add("Restock").setOnMenuItemClickListener { showRestock(listing); true }
                        show()
                    }
                }
            }
            titleRow.addView(menu, LinearLayout.LayoutParams(dp(28), dp(34)).apply { marginStart = dp(2) })
            details.addView(titleRow)
            val categoryGlyph = if (listing.category.contains("home", true) || listing.category.contains("garden", true)) "\u2302" else "\u2667"
            details.addView(TextView(activity).apply {
                text = "$categoryGlyph  ${listing.category}"
                textSize = 11f
                setTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(1) })
            details.addView(TextView(activity).apply {
                text = "${MarketplaceMoney.formatMinor(listing.effectivePriceMinorUnits, listing.currencyCode, listing.currencyExponent)} / ${listing.quantityUnit}"
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            val metrics = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedSurface(com.nearnest.R.color.hb_screen_background, com.nearnest.R.color.hb_screen_background, 12)
            }
            val quantities = listOf(
                Triple("\u2B21", listing.availableQuantity, "available"),
                Triple("\u2667", listing.reservedQuantity, "reserved"),
                Triple("\u25A3", listing.soldQuantity, "sold")
            )
            quantities.forEachIndexed { index, (glyph, amount, label) ->
                val metric = TextView(activity).apply {
                    text = "$glyph  ${amount.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: amount} $label"
                    textSize = 10f
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
                    setPadding(dp(3), dp(5), dp(3), dp(5))
                }
                metrics.addView(metric, LinearLayout.LayoutParams(0, -2, 1f))
                if (index < quantities.lastIndex) metrics.addView(View(activity).apply {
                    setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_border))
                }, LinearLayout.LayoutParams(dp(1), dp(24)))
            }
            details.addView(metrics, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            listingContainer.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
    }

    private fun loadPhoto(listing: ListingItem, target: ImageView) {
        if (photoCache.containsKey(listing.id) || !photoRequests.add(listing.id)) return
        val source = listing.photoUrls.firstOrNull()
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching {
                    if (source.isNullOrBlank()) return@runCatching null
                    val bytes = when {
                        source.startsWith("data:image/") && source.contains(";base64,") ->
                            android.util.Base64.decode(source.substringAfter(','), android.util.Base64.DEFAULT)
                        source.startsWith("https://") -> {
                            val connection = java.net.URI(source).toURL().openConnection().apply {
                                connectTimeout = 5_000
                                readTimeout = 5_000
                            }
                            connection.getInputStream().use { stream ->
                                val output = java.io.ByteArrayOutputStream()
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = stream.read(buffer)
                                    if (count < 0) break
                                    require(output.size() + count <= 5 * 1024 * 1024) { "Listing photo is too large" }
                                    output.write(buffer, 0, count)
                                }
                                output.toByteArray()
                            }
                        }
                        else -> return@runCatching null
                    }
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    var sample = 1
                    while (options.outWidth / sample > 256 && options.outHeight / sample > 256) sample *= 2
                    options.inJustDecodeBounds = false
                    options.inSampleSize = sample
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                }.getOrNull()
            }
            photoCache[listing.id] = bitmap
            if (target.tag == listing.id && bitmap != null) target.setImageBitmap(bitmap)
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
