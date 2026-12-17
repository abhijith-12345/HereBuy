// FILE GUIDE: Collects listing details and posts a new item to the API after validating required fields.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest.ui.sell

import android.app.Activity
import android.content.Intent
import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.provider.MediaStore
import android.util.Base64
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.nearnest.data.remote.AuthRepository
import com.nearnest.data.remote.CreateListingRepository
import com.nearnest.data.remote.MarketplaceMoney
import com.nearnest.ui.map.PickupPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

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
    private var posting = false

    /** Builds and returns this component's Android view hierarchy. */
    fun createView(): View {
        pickupPoint = null
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_screen_background))
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(20), dp(12))
            setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_screen_background))
        }
        val back = TextView(activity).apply {
            text = "‹"
            textSize = 34f
            gravity = Gravity.CENTER
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
            contentDescription = "Back"
            setOnClickListener { onClose() }
        }
        header.addView(back, LinearLayout.LayoutParams(dp(42), dp(48)))
        header.addView(TextView(activity).apply {
            text = "Sell an item"
            textSize = 20f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        page.addView(header, LinearLayout.LayoutParams(-1, -2))

        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }
        form.addView(sectionTitle("Item details"))
        titleInput = input("What are you selling?", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        form.addView(titleInput, fieldLayout(top = 12))

        categoryInput = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Produce", "Food", "Home", "Clothing", "Other")
            )
            background = fieldBackground()
            setPadding(dp(12), 0, dp(12), 0)
        }
        form.addView(categoryInput, fieldLayout(top = 10))

        priceInput = input("Unit price (INR)", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        form.addView(priceInput, fieldLayout(top = 10))
        form.addView(sectionTitle("Inventory"), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        inventoryInput = input("Available quantity", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL).apply {
            setText("1")
        }
        quantityUnitInput = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item,
                listOf("piece", "pack", "kg", "g", "litre", "ml"))
            background = fieldBackground()
            setPadding(dp(12), 0, dp(12), 0)
        }
        val inventoryRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(inventoryInput, LinearLayout.LayoutParams(0, dp(52), 1f))
            addView(quantityUnitInput, LinearLayout.LayoutParams(dp(132), dp(52)).apply { marginStart = dp(8) })
        }
        form.addView(inventoryRow, fieldLayout(top = 8))
        form.addView(sectionTitle("Photos"), LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(16)
        })
        addPhotoButton = Button(activity).apply {
            isAllCaps = false
            setOnClickListener { openCamera() }
        }
        form.addView(addPhotoButton, fieldLayout(top = 4))
        photoList = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        form.addView(photoList)
        refreshPhotos()

        descriptionInput = input(
            "Description (condition, size, details)",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            minLines = 4
            maxLines = 6
            setSingleLine(false)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        form.addView(descriptionInput, LinearLayout.LayoutParams(-1, dp(112)).apply { topMargin = dp(10) })

        form.addView(sectionTitle("Pickup location"), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) })
        pickupAreaInput = input("Area or pickup instructions", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        form.addView(pickupAreaInput, fieldLayout(top = 12))
        pickupSummary = TextView(activity).apply {
            textSize = 13f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
            setPadding(dp(2), dp(10), dp(2), dp(2))
        }
        updatePickupSummary()
        form.addView(pickupSummary, LinearLayout.LayoutParams(-1, -2))
        val chooseLocation = Button(activity).apply {
            text = "Choose pickup spot on map"
            setTextColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
            backgroundTintList = ColorStateList.valueOf(activity.getColor(com.nearnest.R.color.hb_light_sage))
            setOnClickListener {
                onPickLocation(pickupPoint ?: initialPickupPoint) { point ->
                    pickupPoint = point
                    updatePickupSummary()
                }
            }
        }
        form.addView(chooseLocation, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
        form.addView(TextView(activity).apply {
            text = "Buyers see this selected spot. Your live location is not shared."
            textSize = 12f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
            setPadding(dp(2), dp(7), dp(2), 0)
        }, LinearLayout.LayoutParams(-1, -2))

        statusText = TextView(activity).apply {
            textSize = 13f
            visibility = View.GONE
        }
        form.addView(statusText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        saveButton = Button(activity).apply {
            text = "Post item for sale"
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_on_primary))
            backgroundTintList = ColorStateList.valueOf(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
            setOnClickListener { submit() }
        }
        form.addView(saveButton, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(18) })

        page.addView(ScrollView(activity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(form, LinearLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        return page
    }

    /** Cancels this screen's coroutine scope and releases its pending work. */
    fun onDestroy() = scope.cancel()

    @Suppress("DEPRECATION")
    private fun openCamera() {
        if (posting || photos.size >= MAX_PHOTOS) return
        try {
            activity.startActivityForResult(Intent(MediaStore.ACTION_IMAGE_CAPTURE), CAPTURE_PHOTO)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "No camera app is available.", Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != CAPTURE_PHOTO || resultCode != Activity.RESULT_OK || photos.size >= MAX_PHOTOS) return
        val photo = data?.extras?.get("data") as? Bitmap
        if (photo == null) {
            Toast.makeText(activity, "The camera did not return a photo. Try again.", Toast.LENGTH_SHORT).show()
            return
        }
        photos.add(photo)
        refreshPhotos()
    }

    private fun refreshPhotos() {
        addPhotoButton.text = "Take photo (${photos.size}/$MAX_PHOTOS)"
        addPhotoButton.isEnabled = !posting && photos.size < MAX_PHOTOS
        photoList.removeAllViews()
        photos.forEachIndexed { index, photo ->
            val row = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(activity).apply {
                    setImageBitmap(photo)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = "Item photo ${index + 1}"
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
        if (description.length > 2000) return showError("Description is too long.")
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
        saveButton.text = if (loading) "Posting…" else "Post item for sale"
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

    /** Creates a consistently styled section heading. */
    private fun sectionTitle(text: String) = TextView(activity).apply {
        this.text = text
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
    }

    /** Creates a consistently styled text-entry field. */
    private fun input(hintText: String, inputTypeValue: Int) = EditText(activity).apply {
        hint = hintText
        textSize = 15f
        setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
        setHintTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
        inputType = inputTypeValue
        setSingleLine(true)
        setPadding(dp(14), 0, dp(14), 0)
        background = fieldBackground()
    }

    /** Creates the shared rounded field background. */
    private fun fieldBackground() = GradientDrawable().apply {
        setColor(activity.getColor(com.nearnest.R.color.hb_card_background))
        cornerRadius = dp(12).toFloat()
        setStroke(dp(1), activity.getColor(com.nearnest.R.color.hb_border))
    }

    /** Creates vertical spacing parameters for a form field. */
    private fun fieldLayout(top: Int) = LinearLayout.LayoutParams(-1, dp(52)).apply {
        topMargin = dp(top)
    }

    /** Converts a density-independent pixel value to screen pixels. */
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
}
