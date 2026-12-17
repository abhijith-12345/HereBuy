// FILE GUIDE: Collects listing details and posts a new item to the API after validating required fields.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest.ui.sell

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.DynamicDrawableSpan
import android.text.style.ImageSpan
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.PathParser
import androidx.core.view.WindowCompat
import androidx.core.widget.doAfterTextChanged
import com.nearnest.R
import com.nearnest.data.remote.AuthRepository
import com.nearnest.data.remote.CreateListingRepository
import com.nearnest.data.remote.MarketplaceMoney
import com.nearnest.ui.map.PickupPoint
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Implements the new listing form and submission state. */

class SellItemScreen(
    private val activity: Activity,
    private val initialPickupPoint: PickupPoint?,
    private val onPickLocation: (PickupPoint?, (PickupPoint) -> Unit) -> Unit,
    private val onClose: () -> Unit,
    private val onListingCreated: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repository = CreateListingRepository()
    private lateinit var titleInput: EditText
    private lateinit var descriptionInput: EditText
    private lateinit var priceInput: EditText
    private lateinit var inventoryInput: EditText
    private lateinit var quantityUnitInput: Spinner
    private lateinit var pickupAreaInput: EditText
    private lateinit var categoryInput: Spinner
    private lateinit var pickupSummary: TextView
    private lateinit var statusText: TextView
    private lateinit var saveButton: Button
    private var pickupPoint: PickupPoint? = null
    private val photos = mutableListOf<Bitmap>()
    private lateinit var photoList: LinearLayout
    private lateinit var addPhotoButton: Button
    private lateinit var galleryButton: Button
    private lateinit var photoHeading: TextView
    private var loadingPhotos = false

    private val emerald get() = color(R.color.hb_primary_pressed)
    private val deep get() = color(R.color.hb_primary_dark)
    private val primary get() = color(R.color.hb_text_primary)
    private val secondary get() = color(R.color.hb_text_secondary)
    private val mint get() = color(R.color.hb_surface_secondary)
    private val white get() = color(R.color.hb_surface)
    private val border get() = color(R.color.hb_border)
    private val onPrimary get() = color(R.color.hb_text_on_primary)
    private var posting = false

    /** Builds and returns this component's Android view hierarchy. */
    fun createView(): View {
        pickupPoint = null
        val page = object : LinearLayout(activity) {
            private val insetPaint = Paint().apply { color = emerald }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                canvas.drawRect(0f, 0f, width.toFloat(), paddingTop.toFloat(), insetPaint)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.hb_screen_background))
            val controller = WindowCompat.getInsetsController(activity.window, this)
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                private var lightStatusBars = true

                override fun onViewAttachedToWindow(view: View) {
                    lightStatusBars = controller.isAppearanceLightStatusBars
                    controller.isAppearanceLightStatusBars = false
                }

                override fun onViewDetachedFromWindow(view: View) {
                    controller.isAppearanceLightStatusBars = lightStatusBars
                }
            })
        }
        page.addView(createHeader(), layout())

        val form = column().apply {
            isFocusableInTouchMode = true
            setPadding(dp(20), dp(8), dp(20), dp(16))
        }
        val textInputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val numberInputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL

        form.addView(section("Item details", Icon.TAG))
        val details = column().apply {
            background = surface(radius = 10)
            elevation = dp(2).toFloat()
            setPadding(dp(8), dp(4), dp(8), dp(6))
        }
        titleInput = input("e.g. Mango, Jackfruit, Clay Pot", textInputType)
        details.addView(field(Icon.BOX, titleInput, "What are you selling?"), layout())
        categoryInput = dropdown(listOf("Produce", "Food", "Home", "Clothing", "Other"), "Category")
        details.addView(field(Icon.LEAF, categoryInput, "Category", mint), layout(top = 6))
        priceInput = input("Enter price per piece", numberInputType)
        details.addView(field(Icon.RUPEE, priceInput, "Unit price (INR)"), layout(top = 6))
        form.addView(details, layout(top = 4))

        form.addView(section("Inventory", Icon.LAYERS), layout(top = 8))
        inventoryInput = input("Quantity", numberInputType).apply {
            setText("1")
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        quantityUnitInput = dropdown(listOf("piece", "pack", "kg", "g", "litre", "ml"), "Unit").apply {
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                    priceInput.hint = "Enter price per ${parent.getItemAtPosition(position)}"
                }

                override fun onNothingSelected(parent: AdapterView<*>) = Unit
            }
        }
        val quantity = column().apply {
            addView(label("Quantity", 12f))
            addView(line().apply {
                addView(stepButton("−", "Decrease quantity", -1), LinearLayout.LayoutParams(dp(36), dp(36)))
                addView(inventoryInput, LinearLayout.LayoutParams(0, dp(40), 1f))
                addView(stepButton("+", "Increase quantity", 1), LinearLayout.LayoutParams(dp(36), dp(36)))
            }, layout())
        }
        val inventory = line().apply {
            background = surface(radius = 10)
            elevation = dp(2).toFloat()
            setPadding(dp(14), dp(4), dp(8), dp(4))
            addView(quantity, LinearLayout.LayoutParams(0, -2, 1.3f))
            addView(View(activity).apply { setBackgroundColor(border) },
                LinearLayout.LayoutParams(dp(1), dp(36)).apply { marginStart = dp(12); marginEnd = dp(8) })
            addView(column().apply {
                setPadding(dp(8), 0, 0, 0)
                addView(label("Unit", 12f))
                addView(quantityUnitInput, layout(height = 40))
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        form.addView(inventory, layout(top = 4))

        photoHeading = label("", 17f, bold = true)
        form.addView(section(photoHeading, Icon.PHOTO), layout(top = 8))
        addPhotoButton = action("Take Photo", Icon.CAMERA, mint) { openCamera() }.apply { textSize = 11f }
        galleryButton = action("Choose from Gallery", Icon.PHOTO, mint) { openGallery() }.apply { textSize = 11f }
        form.addView(column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            background = surface(mint, 12, emerald, dashed = true)
            setPadding(dp(8), dp(8), dp(8), dp(6))
            addView(line().apply {
                addView(icon(Icon.PHOTO_ADD), LinearLayout.LayoutParams(dp(24), dp(24)))
                addView(label("Add Photos", 17f, deep, bold = true),
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
                contentDescription = "Add photos from gallery"
                isFocusable = true
                setOnClickListener { openGallery() }
            })
            addView(label("Take a photo or choose from gallery", 12f, secondary).apply {
                gravity = Gravity.CENTER
            }, layout(top = 4))
            addView(line().apply {
                gravity = Gravity.CENTER
                addView(addPhotoButton, LinearLayout.LayoutParams(0, dp(42), 0.85f))
                addView(galleryButton, LinearLayout.LayoutParams(0, dp(42), 1.25f).apply { marginStart = dp(4) })
                addView(label("Up to $MAX_PHOTOS photos", 11f, deep, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = surface(color(R.color.hb_success_bg), 16)
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                }, LinearLayout.LayoutParams(0, -2, 0.95f).apply { marginStart = dp(4) })
            }, layout(top = 4))
        }, layout(top = 4))
        photoList = column()
        form.addView(photoList, layout())
        refreshPhotos()

        descriptionInput = input(
            "Description (condition, size, details)",
            textInputType or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            minLines = 2
            maxLines = 5
        }
        val descriptionCount = label("0 / $MAX_DESCRIPTION_LENGTH", 12f, secondary).apply {
            gravity = Gravity.END
        }
        descriptionInput.doAfterTextChanged { descriptionCount.text = "${it?.length ?: 0} / $MAX_DESCRIPTION_LENGTH" }
        form.addView(line().apply {
            gravity = Gravity.TOP
            background = surface()
            setPadding(dp(10), dp(6), dp(8), dp(6))
            addView(icon(Icon.DOCUMENT), LinearLayout.LayoutParams(dp(19), dp(19)))
            addView(column().apply {
                addView(descriptionInput, layout())
                addView(descriptionCount, layout())
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        }, layout(top = 10))

        form.addView(section("Pickup location", Icon.PIN), layout(top = 8))
        pickupAreaInput = input("Area or pickup instructions", textInputType).apply { minHeight = dp(38) }
        form.addView(field(Icon.NAVIGATION, pickupAreaInput), layout(top = 4))
        pickupSummary = label("", 12f, secondary)
        updatePickupSummary()
        form.addView(hintRow(Icon.INFO, pickupSummary), layout(top = 6))
        form.addView(action("Choose Pickup Spot on Map", Icon.PIN, color(R.color.hb_success_bg)) {
            onPickLocation(pickupPoint ?: initialPickupPoint) { point ->
                pickupPoint = point
                updatePickupSummary()
            }
        }, layout(top = 6, height = 44))
        form.addView(hintRow(Icon.LOCK, label(
            "Buyers see this selected spot. Your live location is not shared.", 12f, secondary
        )), layout(top = 6))

        statusText = label("", 13f, secondary).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        form.addView(statusText, layout(top = 6))

        saveButton = action(POST_LABEL, Icon.STORE, deep, foreground = onPrimary) { submit() }.apply {
            textSize = 18f
            background = RippleDrawable(
                ColorStateList.valueOf(color(R.color.hb_icon_ripple)),
                gradient(GradientDrawable.Orientation.TOP_BOTTOM, emerald, deep, 14),
                null
            )
            elevation = dp(3).toFloat()
        }
        form.addView(saveButton, layout(top = 12, height = 48).apply {
            marginStart = -dp(8)
            marginEnd = -dp(8)
        })

        page.addView(ScrollView(activity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            setClipToPadding(false)
            addView(form, FrameLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        form.requestFocus()
        return page
    }

    private fun createHeader() = line().apply {
        background = gradient(GradientDrawable.Orientation.LEFT_RIGHT, emerald, color(R.color.hb_primary))
        setPadding(dp(8), 0, dp(16), 0)
        addView(ImageButton(activity).apply {
            setImageDrawable(glyph(Icon.BACK, onPrimary, 24))
            background = selectableBackground()
            contentDescription = "Back"
            setOnClickListener { onClose() }
        }, LinearLayout.LayoutParams(dp(42), dp(48)))
        addView(column().apply {
            setPadding(0, dp(4), 0, dp(6))
            addView(label("Sell an Item", 24f, onPrimary, bold = true))
            addView(label("List your product for your neighbourhood", 12f, onPrimary))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(ImageView(activity).apply {
            setImageResource(R.drawable.sell_storefront)
            scaleType = ImageView.ScaleType.FIT_END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(64), dp(42)).apply {
            gravity = Gravity.BOTTOM
            marginStart = dp(4)
        })
    }

    /** Cancels this screen's coroutine scope and releases its pending work. */
    fun onDestroy() = scope.cancel()

    @Suppress("DEPRECATION")
    private fun openCamera() {
        if (posting || loadingPhotos || photos.size >= MAX_PHOTOS) return
        try {
            activity.startActivityForResult(Intent(MediaStore.ACTION_IMAGE_CAPTURE), CAPTURE_PHOTO)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "No camera app is available.", Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    private fun openGallery() {
        if (posting || loadingPhotos || photos.size >= MAX_PHOTOS) return
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, MAX_PHOTOS - photos.size > 1)
        }
        try {
            activity.startActivityForResult(intent, PICK_PHOTOS)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "No photo picker is available.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadGalleryPhotos(data: Intent?) {
        val selections = data?.clipData
        val uris = if (selections != null) {
            (0 until selections.itemCount).mapNotNull { selections.getItemAt(it).uri }
        } else {
            listOfNotNull(data?.data)
        }.distinct().take(MAX_PHOTOS - photos.size)
        if (uris.isEmpty()) return
        loadingPhotos = true
        saveButton.isEnabled = false
        refreshPhotos()
        scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri ->
                        try {
                            decodeGalleryPhoto(uri)
                        } catch (_: IOException) {
                            null
                        } catch (_: SecurityException) {
                            null
                        }
                    }
                }
                photos.addAll(loaded)
                if (loaded.size < uris.size) {
                    Toast.makeText(activity, "Some selected photos could not be opened.", Toast.LENGTH_SHORT).show()
                }
            } finally {
                loadingPhotos = false
                saveButton.isEnabled = !posting
                refreshPhotos()
            }
        }
    }

    private fun decodeGalleryPhoto(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(activity.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longestSide = maxOf(info.size.width, info.size.height)
                if (longestSide > MAX_PHOTO_DIMENSION) {
                    val scale = MAX_PHOTO_DIMENSION.toFloat() / longestSide
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        }

        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val resolver = activity.contentResolver
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > MAX_PHOTO_DIMENSION) {
            options.inSampleSize *= 2
        }
        options.inJustDecodeBounds = false
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    @Suppress("DEPRECATION")
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK || posting || loadingPhotos || photos.size >= MAX_PHOTOS) return
        if (requestCode == PICK_PHOTOS) {
            loadGalleryPhotos(data)
            return
        }
        if (requestCode != CAPTURE_PHOTO) return
        val photo = data?.extras?.get("data") as? Bitmap
        if (photo == null) {
            Toast.makeText(activity, "The camera did not return a photo. Try again.", Toast.LENGTH_SHORT).show()
            return
        }
        photos.add(photo)
        refreshPhotos()
    }

    private fun refreshPhotos() {
        photoHeading.text = "Photos (${photos.size}/$MAX_PHOTOS)"
        val canAdd = !posting && !loadingPhotos && photos.size < MAX_PHOTOS
        addPhotoButton.isEnabled = canAdd
        galleryButton.isEnabled = canAdd
        addPhotoButton.alpha = if (canAdd) 1f else 0.5f
        galleryButton.alpha = addPhotoButton.alpha
        photoList.removeAllViews()
        photos.forEachIndexed { index, photo ->
            val row = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(activity).apply {
                    setImageBitmap(photo)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = "Item photo ${index + 1}"
                    background = surface(mint)
                    clipToOutline = true
                }, LinearLayout.LayoutParams(dp(64), dp(64)))
                addView(Button(activity).apply {
                    text = "Remove photo ${index + 1}"
                    isAllCaps = false
                    isEnabled = !posting
                    setOnClickListener {
                        photos.removeAt(index)
                        refreshPhotos()
                    }
                })
            }
            photoList.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
    }

    private companion object {
        const val MAX_PHOTOS = 4
        const val CAPTURE_PHOTO = 7_303
        const val PICK_PHOTOS = 7_304
        const val MAX_PHOTO_DIMENSION = 1600
        const val MAX_DESCRIPTION_LENGTH = 2000
        const val POST_LABEL = "Post Item for Sale"
        const val DEFAULT_CURRENCY_CODE = "INR"
        const val DEFAULT_CURRENCY_EXPONENT = 2
    }

    /** Validates form fields and submits the requested API operation. */
    private fun submit() {
        val title = titleInput.text.toString().trim()
        val description = descriptionInput.text.toString().trim()
        val area = pickupAreaInput.text.toString().trim()
        val priceText = priceInput.text.toString().trim()
        val price = priceText.toBigDecimalOrNull()
        val quantityUnit = quantityUnitInput.selectedItem?.toString() ?: "piece"
        val quantity = runCatching { MarketplaceMoney.parseQuantity(inventoryInput.text.toString(), quantityUnit) }.getOrNull()
        val point = pickupPoint
        val accessToken = AuthRepository(activity).getAccessToken()
        if (title.isBlank()) return showError("Add an item name.")
        if (title.length > 100) return showError("Item name must be 100 characters or fewer.")
        if (price == null || price < java.math.BigDecimal.ZERO) return showError("Enter a valid price.")
        val priceMinor = try { MarketplaceMoney.majorToMinor(priceText, DEFAULT_CURRENCY_EXPONENT) }
        catch (_: Exception) { return showError("Price must use no more than two decimal places.") }
        if (quantity == null) return showError("Enter a valid quantity for this unit.")
        if (price > java.math.BigDecimal("100000000")) return showError("Price is too high.")
        if (description.length > MAX_DESCRIPTION_LENGTH) return showError("Description is too long.")
        if (area.length > 120) return showError("Pickup area must be 120 characters or fewer.")
        if (point == null) return showError("Choose the pickup spot on the map.")
        if (accessToken.isNullOrBlank()) return showError("Please sign in again before posting.")

        setLoading(true)
        scope.launch {
            try {
                val attachedPhotos = photos.toList()
                val photoUrls = withContext(Dispatchers.Default) {
                    attachedPhotos.map { photo ->
                        val output = ByteArrayOutputStream()
                        check(photo.compress(Bitmap.CompressFormat.JPEG, 85, output)) {
                            "Could not prepare a listing photo."
                        }
                        "data:image/jpeg;base64," + Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                    }
                }
                repository.createListing(
                    accessToken = accessToken,
                    title = title,
                    description = description,
                    category = categoryInput.selectedItem.toString(),
                    price = price.toDouble(),
                    pickupArea = area,
                    latitude = point.latitude,
                    longitude = point.longitude,
                    photoUrls = photoUrls,
                    priceMinorUnits = priceMinor,
                    inventoryQuantity = quantity.toPlainString(),
                    quantityUnit = quantityUnit,
                    currencyCode = DEFAULT_CURRENCY_CODE,
                    currencyExponent = DEFAULT_CURRENCY_EXPONENT
                )
                Toast.makeText(activity, "Your item is now listed", Toast.LENGTH_SHORT).show()
                onListingCreated()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                showError(error.localizedMessage ?: "Could not post the item. Please try again.")
                setLoading(false)
            }
        }
    }

    /** Updates controls to show or clear an in-progress request. */
    private fun setLoading(loading: Boolean) {
        posting = loading
        refreshPhotos()
        saveButton.isEnabled = !loading
        saveButton.text = actionLabel(if (loading) "Posting…" else POST_LABEL, Icon.STORE, onPrimary)
        statusText.text = if (loading) "Posting your item…" else statusText.text
        statusText.setTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
        statusText.visibility = View.VISIBLE
    }

    /** Displays Error in this component. */
    private fun showError(message: String) {
        statusText.text = message
        statusText.setTextColor(activity.getColor(com.nearnest.R.color.hb_error_text))
        statusText.visibility = View.VISIBLE
    }

    /** Refreshes the form summary for the currently selected pickup coordinate. */
    private fun updatePickupSummary() {
        val point = pickupPoint
        pickupSummary.text = if (point == null) {
            "No pickup spot selected yet."
        } else {
            "Pickup spot: %.5f, %.5f".format(point.latitude, point.longitude)
        }
    }

    private enum class Icon(val path: String) {
        BACK("M19,12H4 M11,5L4,12L11,19"),
        TAG("M3,11L11,3H20Q21,3 21,4V13L13,21Z M16,7h.1"),
        BOX("M3,7L12,3L21,7V17L12,21L3,17Z M3,7L12,11L21,7 M12,11v3"),
        LEAF("M4,18C2,9 9,4 21,3C20,15 14,20 6,18 M3,22C6,16 9,13 14,10"),
        RUPEE("M5,4H19 M5,9H19 M6,4C18,4 18,14 6,14L16,22"),
        LAYERS("M2,8L12,3L22,8L12,13Z M2,12L12,17L22,12 M2,16L12,21L22,16"),
        PHOTO("M3,4H21V20H3Z M3,17L9,12L13,16L16,13L21,17 M8,8h.1"),
        PHOTO_ADD("M14,4H3V21H20V12 M3,17L9,12L13,15L16,12 M8,8h.1 M19,2V8 M16,5H22"),
        CAMERA("M3,7H7L9,4H15L17,7H21V20H3Z M15,13a3,3 0 1,0 -6,0a3,3 0 1,0 6,0"),
        DOCUMENT("M5,3H14L19,8V21H5Z M14,3V8H19 M8,12H15 M8,16H13"),
        PIN("M20,10C20,15 12,22 12,22C12,22 4,15 4,10a8,8 0 1,1 16,0Z M15,10a3,3 0 1,0 -6,0a3,3 0 1,0 6,0"),
        NAVIGATION("M21,3L3,10L10,13L13,21Z"),
        INFO("M22,12a10,10 0 1,0 -20,0a10,10 0 1,0 20,0 M12,11V17 M12,7h.1"),
        LOCK("M5,11H19V22H5Z M8,11V7a4,4 0 0,1 8,0v4 M12,15v3"),
        STORE("M4,11V21H20V11 M9,21V15H15V21 M4,3H20L22,9Q22,13 19,13Q17,13 16,11Q14,15 12,11Q10,15 8,11Q7,13 5,13Q2,13 2,9Z")
    }

    private fun glyph(icon: Icon, tint: Int, size: Int): Drawable {
        val path = requireNotNull(PathParser.createPathFromPathData(icon.path))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.9f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        return object : Drawable() {
            override fun draw(canvas: Canvas) {
                val save = canvas.save()
                canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
                canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
                canvas.drawPath(path, paint)
                canvas.restoreToCount(save)
            }

            override fun getIntrinsicWidth() = dp(size)
            override fun getIntrinsicHeight() = dp(size)
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
            @Suppress("DEPRECATION")
            override fun getOpacity() = PixelFormat.TRANSLUCENT
        }
    }

    private fun icon(symbol: Icon) = ImageView(activity).apply {
        setImageDrawable(glyph(symbol, deep, 20))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun section(title: String, symbol: Icon) = section(label(title, 17f, bold = true), symbol)

    private fun section(title: TextView, symbol: Icon) = line().apply {
        minimumHeight = dp(28)
        addView(icon(symbol), LinearLayout.LayoutParams(dp(22), dp(22)))
        addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
    }

    private fun hintRow(symbol: Icon, text: TextView) = line().apply {
        setPadding(dp(6), 0, dp(4), 0)
        addView(icon(symbol), LinearLayout.LayoutParams(dp(16), dp(16)))
        addView(text, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
    }

    private fun field(symbol: Icon, control: View, title: String? = null, fill: Int = white) = line().apply {
        background = surface(fill)
        minimumHeight = dp(40)
        setPadding(dp(8), dp(2), dp(6), dp(2))
        addView(icon(symbol), LinearLayout.LayoutParams(dp(20), dp(20)))
        val contents = column().apply {
            if (title != null) {
                if (control.id == View.NO_ID) control.id = View.generateViewId()
                addView(label(title, 12f).apply { labelFor = control.id })
            }
            addView(control, layout(height = if (control is Spinner) 28 else -2))
        }
        addView(contents, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
    }

    private fun action(
        title: String,
        symbol: Icon,
        fill: Int,
        foreground: Int = deep,
        activate: () -> Unit
    ) = Button(activity).apply {
        isAllCaps = false
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(foreground)
        setPadding(dp(4), 0, dp(4), 0)
        minimumWidth = 0
        minWidth = 0
        minimumHeight = 0
        minHeight = 0
        val iconSize = if (symbol == Icon.PHOTO || symbol == Icon.CAMERA) 14 else 20
        text = actionLabel(title, symbol, foreground, iconSize)
        gravity = Gravity.CENTER
        background = RippleDrawable(ColorStateList.valueOf(color(R.color.hb_icon_ripple)), surface(fill), null)
        stateListAnimator = null
        setOnClickListener { activate() }
    }

    private fun actionLabel(title: String, symbol: Icon, foreground: Int, size: Int = 20): CharSequence =
        SpannableString("  $title").apply {
            val image = glyph(symbol, foreground, size).apply { setBounds(0, 0, dp(size), dp(size)) }
            setSpan(ImageSpan(image, DynamicDrawableSpan.ALIGN_BASELINE), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

    private fun stepButton(title: String, description: String, change: Int) = Button(activity).apply {
        text = title
        contentDescription = description
        textSize = 23f
        includeFontPadding = false
        setPadding(0, 0, 0, 0)
        stateListAnimator = null
        setTextColor(if (change > 0) onPrimary else deep)
        val fill = if (change > 0) emerald else color(R.color.hb_surface_selected)
        background = RippleDrawable(ColorStateList.valueOf(color(R.color.hb_icon_ripple)), surface(fill, 20, fill), null)
        setOnClickListener {
            val quantity = inventoryInput.text.toString().toBigDecimalOrNull() ?: BigDecimal.ONE
            val updated = quantity.add(BigDecimal.valueOf(change.toLong()))
            if (updated.signum() > 0) inventoryInput.setText(updated.stripTrailingZeros().toPlainString())
        }
    }

    private fun dropdown(options: List<String>, description: String) = Spinner(activity).apply {
        adapter = object : ArrayAdapter<String>(activity, android.R.layout.simple_spinner_item, options) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply {
                    setTextColor(primary)
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, 0, 0, 0)
                }
        }.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        backgroundTintList = ColorStateList.valueOf(deep)
        setPadding(0, 0, dp(24), 0)
        contentDescription = description
    }

    private fun input(hintText: String, inputTypeValue: Int) = EditText(activity).apply {
        inputType = inputTypeValue
        if (inputTypeValue and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0) setSingleLine(true)
        hint = hintText
        textSize = 14f
        setTextColor(primary)
        setHintTextColor(secondary)
        setPadding(0, dp(2), 0, dp(2))
        background = null
    }

    private fun label(value: String, size: Float, tint: Int = primary, bold: Boolean = false) =
        TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(tint)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun surface(fill: Int = white, radius: Int = 8, outline: Int = border, dashed: Boolean = false) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radius).toFloat()
            if (dashed) setStroke(dp(1), outline, dp(4).toFloat(), dp(3).toFloat())
            else setStroke(dp(1), outline)
        }

    private fun gradient(orientation: GradientDrawable.Orientation, start: Int, end: Int, radius: Int = 0) =
        GradientDrawable(orientation, intArrayOf(start, end)).apply { cornerRadius = dp(radius).toFloat() }

    private fun selectableBackground(): Drawable? {
        val value = TypedValue()
        activity.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, value, true)
        return if (value.resourceId != 0) activity.getDrawable(value.resourceId) else null
    }

    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    private fun line() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }

    private fun layout(top: Int = 0, height: Int = -2) =
        LinearLayout.LayoutParams(-1, if (height < 0) height else dp(height)).apply { topMargin = dp(top) }

    private fun color(resource: Int) = activity.getColor(resource)

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
}
