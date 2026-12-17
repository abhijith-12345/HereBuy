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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.PathParser
import com.nearnest.R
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
    private lateinit var addButton: View
    private lateinit var listingContainer: LinearLayout
    private lateinit var searchField: EditText
    private lateinit var summaryValues: List<TextView>
    private var allListings: List<ListingItem> = emptyList()
    private var selectedFilter: String = "All"
    private val photoCache = mutableMapOf<String, Bitmap?>()
    private val photoRequests = mutableSetOf<String>()
    private val visiblePhotos = mutableMapOf<String, ImageView>()
    private val visiblePhotoPlaceholders = mutableMapOf<String, View>()

    /** Builds and returns this component's Android view hierarchy. */
    fun createView(): View {
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(color(R.color.hb_product_background), color(R.color.hb_screen_background),
                    color(R.color.hb_product_background))
            )
            isFocusableInTouchMode = true
        }
        val headerBackdrop = object : FrameLayout(activity) {
            private val wash = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = activity.getColor(R.color.hb_secondary_sage) }
            private val waves = listOf(
                PathParser.createPathFromPathData("M0,1 C.35,.50 .57,.03 1,.14 V1 Z"),
                PathParser.createPathFromPathData("M.27,1 C.60,.57 .78,.38 1,.43 V1 Z")
            )

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val start = width * 0.68f
                canvas.save()
                canvas.translate(start, 0f)
                canvas.scale(width - start, height.toFloat())
                waves.forEachIndexed { index, wave ->
                    wash.alpha = if (index == 0) 46 else 30
                    if (wave != null) canvas.drawPath(wave, wash)
                }
                canvas.restore()
            }
        }.apply { setWillNotDraw(false) }
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        header.addView(iconControl(chatIcon(ChatIcon.BACK, 20), "Back", R.color.hb_card_background, 48) {
            onClose()
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) })
        val headerText = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        headerText.addView(text("Your Listings", 24f, R.color.hb_heading, bold = true))
        headerText.addView(text("Manage the items you\u2019re offering to your neighborhood.", 14f, R.color.hb_text_secondary))
        header.addView(headerText, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(iconControl(chatIcon(ChatIcon.MORE, 20), "Listing options", R.color.hb_card_background, 48) { anchor ->
            PopupMenu(activity, anchor).apply {
                menu.add("Refresh listings").setOnMenuItemClickListener { load(); true }
                show()
            }
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        headerBackdrop.addView(header, FrameLayout.LayoutParams(-1, -2))
        page.addView(headerBackdrop, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        status = TextView(activity).apply {
            textSize = 13f
            setTextColor(activity.getColor(R.color.hb_text_secondary))
            setPadding(dp(4), dp(10), dp(4), dp(10))
            gravity = Gravity.CENTER
            visibility = View.GONE
            setOnClickListener { load() }
        }
        content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(16))
        }
        content.addView(createSummaryCard(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
        val searchRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val searchBox = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            background = roundedSurface(R.color.hb_card_background, R.color.hb_border, 24)
        }
        searchBox.addView(iconView(chatIcon(ChatIcon.SEARCH, 20)), LinearLayout.LayoutParams(dp(20), dp(20)))
        searchField = EditText(activity).apply {
            hint = "Search your listings..."
            textSize = 14f
            setTextColor(color(R.color.hb_text_primary))
            setHintTextColor(activity.getColor(R.color.hb_text_secondary))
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
        searchBox.addView(searchField, LinearLayout.LayoutParams(0, -1, 1f))
        searchRow.addView(searchBox, LinearLayout.LayoutParams(0, dp(48), 1f))
        val filterButton = iconControl(glyph(InventoryIcon.FILTER, 20), "Filter listings", R.color.hb_product_background, 48) { anchor ->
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

        addButton = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val title = "Sell an Item"
            contentDescription = title
            isFocusable = true
            isClickable = true
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(color(R.color.hb_primary_dark), color(R.color.hb_primary_pressed))).apply {
                cornerRadius = dp(24).toFloat()
            }
            elevation = dp(1).toFloat()
            setPadding(dp(16), 0, dp(16), 0)
            addView(iconView(chatIcon(ChatIcon.PLUS, 22, color(R.color.hb_text_on_primary))).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(8) })
            addView(text(title, 16f, R.color.hb_text_on_primary, bold = true).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            setOnClickListener { onSellNew() }
        }
        page.addView(addButton, LinearLayout.LayoutParams(-1, dp(56)).apply {
            setMargins(dp(16), dp(8), dp(16), dp(8))
        })
        page.requestFocus()
        load()
        return page
    }

    private fun createSummaryCard(): LinearLayout {
        val card = LinearLayout(activity).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(76)
            setPadding(dp(4), dp(8), dp(4), dp(8))
            background = roundedSurface(R.color.hb_card_background, R.color.hb_border, 18)
        }
        val values = mutableListOf<TextView>()
        val headings = listOf("Listings", "Total stock", "Reserved", "Sold")
        val icons = listOf(InventoryIcon.BOX, InventoryIcon.STOCK, InventoryIcon.BOOKMARK, InventoryIcon.CART)
        headings.forEachIndexed { index, heading ->
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(2), 0, dp(2), 0)
            }
            val amount = text("0", 20f, R.color.hb_heading, bold = true).apply {
                gravity = Gravity.CENTER
                setCompoundDrawablesRelative(glyph(icons[index], 20), null, null, null)
                compoundDrawablePadding = dp(5)
            }
            values += amount
            cell.addView(amount)
            cell.addView(text(heading, 12f, R.color.hb_text_secondary).apply {
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
            card.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
            if (index < headings.lastIndex) card.addView(divider(), LinearLayout.LayoutParams(dp(1), dp(40)))
        }
        summaryValues = values
        return card
    }

    private enum class InventoryIcon(val path: String) {
        BOX("M12,2 L22,7 V17 L12,22 L2,17 V7 Z M2,7 L12,12 L22,7 M12,12 V22"),
        STOCK("M12,2 L22,7 V17 L12,22 L2,17 V7 Z M2,7 L12,12 L22,7 M12,12 V15"),
        BOOKMARK("M6,2 H18 Q19,2 19,3 V22 L12,17 L5,22 V3 Q5,2 6,2 Z"),
        CART("M2,3 H5 L8,15 H20 L23,6 H6 M10,20 H10.2 M19,20 H19.2"),
        FILTER("M2,4 H22 M5,7 L10,13 V19 L14,21 V13 L19,7"),
        LEAF("M5,17 C2,8 12,5 21,3 C21,13 16,20 8,18 M3,22 L15,10")
    }

    private fun glyph(icon: InventoryIcon, size: Int): Drawable {
        val path = requireNotNull(PathParser.createPathFromPathData(icon.path))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = activity.getColor(R.color.hb_deep_emerald)
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        return object : Drawable() {
            override fun draw(canvas: Canvas) {
                canvas.save()
                canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
                canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
                canvas.drawPath(path, paint)
                canvas.restore()
            }

            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(filter: android.graphics.ColorFilter?) { paint.colorFilter = filter }
            @Suppress("DEPRECATION")
            override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }.apply { setBounds(0, 0, dp(size), dp(size)) }
    }

    private fun chatIcon(icon: ChatIcon, size: Int, tint: Int = color(R.color.hb_deep_emerald)) =
        ChatIconDrawable(icon, tint).apply { setBounds(0, 0, dp(size), dp(size)) }

    private fun iconView(icon: Drawable) = ImageView(activity).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageDrawable(icon)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun iconControl(icon: Drawable, title: String, fill: Int?, size: Int, action: (View) -> Unit) =
        FrameLayout(activity).apply {
            addView(iconView(icon).apply {
                val inset = (dp(size) - icon.bounds.width()) / 2
                setPadding(inset, inset, inset, inset)
                if (fill != null) {
                    background = roundedSurface(fill, R.color.hb_border, 12)
                }
            }, FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER))
            contentDescription = title
            isFocusable = true
            setOnClickListener { action(it) }
        }

    private fun text(value: String, size: Float, tint: Int, bold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(color(tint))
        includeFontPadding = false
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun divider() = View(activity).apply { setBackgroundColor(color(R.color.hb_border)) }

    private fun color(resource: Int) = activity.getColor(resource)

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
        visiblePhotos.clear()
        visiblePhotoPlaceholders.clear()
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
        summaryValues[0].text = listings.size.toString()
        summaryValues[1].text = stock.stripTrailingZeros().toPlainString()
        summaryValues[2].text = reserved.stripTrailingZeros().toPlainString()
        summaryValues[3].text = sold.stripTrailingZeros().toPlainString()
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
        visiblePhotos.clear()
        visiblePhotoPlaceholders.clear()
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
            listingContainer.addView(listingCard(listing), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }
    }

    private fun listingCard(listing: ListingItem): View {
        val card = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(96)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = roundedSurface(R.color.hb_card_background, R.color.hb_border, 16)
        }
        val photoFrame = FrameLayout(activity).apply {
            background = roundedSurface(R.color.hb_light_sage, R.color.hb_border, 12)
            clipToOutline = true
        }
        val photo = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "${listing.title} photo"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            photoCache[listing.id]?.let { setImageBitmap(it) }
        }
        photoFrame.addView(photo, FrameLayout.LayoutParams(-1, -1))
        val placeholder = iconView(chatIcon(ChatIcon.PHOTO, 24, color(R.color.hb_secondary_sage))).apply {
            contentDescription = "No photo available"
            visibility = if (photoCache[listing.id] == null) View.VISIBLE else View.GONE
        }
        photoFrame.addView(placeholder, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
        card.addView(photoFrame, LinearLayout.LayoutParams(dp(72), dp(72)).apply { marginEnd = dp(12) })
        visiblePhotos[listing.id] = photo
        visiblePhotoPlaceholders[listing.id] = placeholder
        loadPhoto(listing)
        val details = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val titleRow = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(text(listing.title, 16f, R.color.hb_text_primary, bold = true).apply {
            maxLines = 2
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val state = listing.status.lowercase()
        val stateText = when (state) {
            "available" -> "For sale"
            "reserved" -> "Reserved"
            "sold" -> "Sold"
            "unavailable" -> "Unavailable"
            else -> listing.status.replaceFirstChar { it.uppercase() }
        }
        val stateFill = when (state) {
            "available" -> R.color.hb_success_background
            "reserved" -> R.color.hb_pending_background
            else -> R.color.hb_light_sage
        }
        val stateColor = when (state) {
            "available" -> R.color.hb_success_text
            "reserved" -> R.color.hb_pending_text
            else -> R.color.hb_text_secondary
        }
        titleRow.addView(text(stateText, 11f, stateColor, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = roundedSurface(stateFill, stateFill, 16)
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) })
        titleRow.addView(iconControl(chatIcon(ChatIcon.MORE, 18, color(R.color.hb_text_primary)),
            "${listing.title} options", null, 44) { anchor ->
            PopupMenu(activity, anchor).apply {
                menu.add("Restock").setOnMenuItemClickListener { showRestock(listing); true }
                show()
            }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        details.addView(titleRow)

        val homeCategory = listing.category.contains("home", true) || listing.category.contains("garden", true)
        val categoryIcon = if (homeCategory) chatIcon(ChatIcon.HOME, 14) else glyph(InventoryIcon.LEAF, 14)
        details.addView(text(listing.category, 12f, R.color.hb_text_secondary).apply {
            maxLines = 2
            setCompoundDrawablesRelative(categoryIcon, null, null, null)
            compoundDrawablePadding = dp(5)
        }, LinearLayout.LayoutParams(-1, -2))
        val price = MarketplaceMoney.formatMinor(listing.effectivePriceMinorUnits, listing.currencyCode, listing.currencyExponent)
        details.addView(text("$price / ${listing.quantityUnit}", 16f, R.color.hb_deep_emerald, bold = true),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })

        details.addView(stockStrip(listing), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        return card
    }

    private fun stockStrip(listing: ListingItem) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = roundedSurface(R.color.hb_product_background, R.color.hb_product_background, 7)
        val quantities = listOf(
            Triple(InventoryIcon.BOX, listing.availableQuantity, "available"),
            Triple(InventoryIcon.BOOKMARK, listing.reservedQuantity, "reserved"),
            Triple(InventoryIcon.CART, listing.soldQuantity, "sold")
        )
        quantities.forEachIndexed { index, (icon, quantity, title) ->
            val amount = quantity.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: quantity
            addView(text("$amount $title", 11f, R.color.hb_text_primary).apply {
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setCompoundDrawablesRelative(glyph(icon, 14), null, null, null)
                compoundDrawablePadding = dp(4)
                setPadding(dp(3), dp(5), dp(3), dp(5))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (index < quantities.lastIndex) addView(divider(), LinearLayout.LayoutParams(dp(1), dp(24)))
        }
    }

    private fun loadPhoto(listing: ListingItem) {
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
            if (bitmap != null) {
                visiblePhotos[listing.id]?.setImageBitmap(bitmap)
                visiblePhotoPlaceholders[listing.id]?.visibility = View.GONE
            }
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
