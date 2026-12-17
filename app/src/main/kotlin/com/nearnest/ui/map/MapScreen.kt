// FILE GUIDE: Owns the map viewport, optional location access, visible listing markers, and map lifecycle.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest.ui.map

import android.app.Activity
import android.app.AlertDialog
import android.widget.LinearLayout
import android.widget.Button
import com.nearnest.data.remote.NearbyListing
import com.nearnest.data.remote.MarketplaceMoney
import java.text.NumberFormat
import java.util.Locale
import android.content.pm.PackageManager
import android.location.Location
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.util.LruCache
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import com.nearnest.R
import com.nearnest.data.remote.ApiClientProvider
import com.nearnest.data.remote.AuthRepository
import com.nearnest.data.remote.NearbyListingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode

/** Owns the map view, map style, camera, loading state, and MapView lifecycle. */
class MapScreen(private val activity: Activity, private val currentUserId: String) {
    private val compactControls = activity.resources.configuration.screenHeightDp < 500 ||
        activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    private val locationButtonSizeDp = if (compactControls) 42 else 48
    private lateinit var mapView: MapView
    private lateinit var mapStatus: TextView
    private var myLocationButton: ImageButton? = null
    private var map: MapLibreMap? = null
    private var currentStyle: Style? = null
    private var mapStyleLoaded = false
    private var lastUserLocation: Location? = null
    private var labelsVisible = true
    private var focusOnLocationAfterPermission = false
    private val listingsRepository = NearbyListingsRepository()
    private val listingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var viewportJob: Job? = null
    private var cameraListenersAttached = false
    private lateinit var mapRoot: FrameLayout
    private lateinit var markers: MarketplaceMarkers
    private var listingCard: ListingMapPreview? = null
    private var closingCard: ListingMapPreview? = null
    private var cardPhotoJob: Job? = null
    private var popupBounds: PreviewBounds? = null
    private var popupObstacles = emptyList<PreviewBounds>()
    private val thumbnails = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private var selectedListing: NearbyListing? = null
    private var detailsListingId: String? = null
    private var detailsAvailability: TextView? = null
    private var detailsEnquire: Button? = null
    private val listingFormat = Locale.forLanguageTag("en-IN")
    var onMapBearingChanged: ((Float) -> Unit)? = null
    var onStartChatWithSeller: ((sellerId: String, listingId: String) -> Unit)? = null

    /** Builds and returns this component's Android view hierarchy. */
    fun createView(savedInstanceState: Bundle?): View {
        MapLibre.getInstance(activity)

        val root = FrameLayout(activity).apply { setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_screen_background)) }
        mapRoot = root
        mapView = MapView(activity)
        mapView.onCreate(savedInstanceState)
        root.addView(mapView, FrameLayout.LayoutParams(-1, -1))
        markers = MarketplaceMarkers(activity)
        root.addView(markers, FrameLayout.LayoutParams(-1, -1))
        markers.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateMarkerPositions() }

        mapStatus = TextView(activity).apply {
            text = "Loading map..."
            textSize = 14f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_on_primary))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(11), dp(16), dp(11))
            background = GradientDrawable().apply {
                setColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
                cornerRadius = dp(24).toFloat()
            }
            elevation = dp(4).toFloat()
        }
        root.addView(mapStatus, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        val locationButton = ImageButton(activity).apply {
            contentDescription = "Center map on my location"
            setImageResource(R.drawable.ic_my_location)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activity.getColor(com.nearnest.R.color.hb_card_background))
            }
            elevation = dp(5).toFloat()
            setPadding(dp(if (compactControls) 9 else 12), dp(if (compactControls) 9 else 12), dp(if (compactControls) 9 else 12), dp(if (compactControls) 9 else 12))
            setOnClickListener { onMyLocationButtonClicked() }
        }
        myLocationButton = locationButton
        root.addView(
            locationButton,
            FrameLayout.LayoutParams(dp(locationButtonSizeDp), dp(locationButtonSizeDp), Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = dp(16)
                bottomMargin = dp(116)
            }
        )

        mapView.addOnDidFinishLoadingStyleListener {
            activity.runOnUiThread { mapStatus.text = "Map style loaded; loading streets..." }
        }
        mapView.addOnDidFinishLoadingMapListener {
            activity.runOnUiThread {
                mapStatus.visibility = View.GONE
            }
        }
        mapView.addOnDidFailLoadingMapListener { errorMessage ->
            activity.runOnUiThread {
                mapStatus.visibility = View.VISIBLE
                mapStatus.text = "Map failed to load. Tap to retry."
                mapStatus.contentDescription = errorMessage
                mapStatus.setOnClickListener { loadMap() }
            }
        }

        loadMap()
        return root
    }

    /** Loads the map style, resets the initial camera, and starts location permission handling. */
    private fun loadMap() {
        mapStatus.visibility = View.VISIBLE
        mapStatus.text = "Loading map..."
        mapView.getMapAsync { map ->
            this.map = map
            map.uiSettings.isCompassEnabled = false
            if (!cameraListenersAttached) {
                map.addOnMapClickListener { coordinate ->
                    val listing = markers.listingAt(map.projection.toScreenLocation(coordinate))
                    if (listing == null) dismissListingCard()
                    else if (selectedListing?.id != listing.id) showListingCard(listing)
                    listing != null
                }
                map.addOnCameraMoveListener {
                    updateMarkerPositions()
                    viewportJob?.cancel()
                    onMapBearingChanged?.invoke(map.cameraPosition.bearing.toFloat())
                }
                map.addOnCameraIdleListener {
                    if (mapStyleLoaded) loadListingsInViewport()
                }
                cameraListenersAttached = true
            }
            map.setStyle(MAP_STYLE_URL) { style ->
                mapStyleLoaded = true
                currentStyle = style
                setLabelsVisible(labelsVisible)
                map.cameraPosition = CameraPosition.Builder()
                    .target(LatLng(12.9716, 77.5946))
                    .zoom(13.0)
                    .build()
                requestLocationAccess(focusOnLocationAfterPermission)
                loadListingsInViewport()
            }
        }
    }

    /** Requests location permission and optionally focuses the map on the user. */
    private fun requestLocationAccess(focus: Boolean = false) {
        if (hasLocationPermission()) {
            showUserLocation(focus)
            if (focus) focusOnLocationAfterPermission = false
        } else {
            activity.requestPermissions(
                arrayOf(
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                LOCATION_PERMISSION_REQUEST
            )
        }
    }

    /** Handles the result of the device location permission prompt. */
    fun onRequestPermissionsResult(requestCode: Int, grantResults: IntArray) {
        if (requestCode != LOCATION_PERMISSION_REQUEST || !mapStyleLoaded) return

        if (hasLocationPermission()) {
            showUserLocation(focus = focusOnLocationAfterPermission)
            focusOnLocationAfterPermission = false
        } else {
            // Location improves recentering; viewport browsing still works without it.
            mapStatus.visibility = View.GONE
        }
    }

    /** Checks whether precise or approximate location access is granted. */
    private fun hasLocationPermission(): Boolean =
        activity.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            activity.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Handles a tap on the map's current-location control. */
    private fun onMyLocationButtonClicked() {
        focusOnLocationAfterPermission = true
        if (mapStyleLoaded) requestLocationAccess(focus = true)
    }

    @Suppress("MissingPermission")
    /** Reads the device location, updates the location marker, and optionally moves the camera. */
    private fun showUserLocation(focus: Boolean = false) {
        val currentMap = map ?: return
        val style = currentStyle ?: return
        try {
            val locationComponent = currentMap.locationComponent
            locationComponent.activateLocationComponent(
                LocationComponentActivationOptions.builder(activity, style).build()
            )
            locationComponent.isLocationComponentEnabled = true
            locationComponent.renderMode = RenderMode.NORMAL
            locationComponent.cameraMode = CameraMode.TRACKING
            val lastLocation = locationComponent.lastKnownLocation
            if (lastLocation != null) lastUserLocation = lastLocation
            if (focus) {
                if (lastLocation != null) {
                    currentMap.animateCamera(
                        CameraUpdateFactory.newLatLngZoom(
                            LatLng(lastLocation.latitude, lastLocation.longitude),
                            USER_LOCATION_ZOOM
                        ),
                        500
                    )
                } else {
                    currentMap.animateCamera(CameraUpdateFactory.zoomTo(USER_LOCATION_ZOOM), 500)
                }
            }
            mapStatus.visibility = View.GONE
        } catch (error: Exception) {
            mapStatus.visibility = View.VISIBLE
            mapStatus.text = "Could not show current location"
            mapStatus.contentDescription = error.message
        }
    }

    /** Converts a density-independent pixel value to screen pixels. */
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    /** Debounces camera changes, fetches every listing in the visible bounds, and replaces markers. */
    private fun loadListingsInViewport() {
        if (!ApiClientProvider.isConfigured) return
        val accessToken = AuthRepository(activity).getAccessToken() ?: return
        viewportJob?.cancel()
        viewportJob = listingsScope.launch {
            try {
                delay(VIEWPORT_REQUEST_DEBOUNCE_MS)
                val currentMap = map ?: return@launch
                val bounds = currentMap.projection.visibleRegion.latLngBounds
                val center = currentMap.cameraPosition.target ?: return@launch
                val listings = listingsRepository.getInViewport(
                    accessToken = accessToken,
                    west = bounds.longitudeWest,
                    south = bounds.latitudeSouth,
                    east = bounds.longitudeEast,
                    north = bounds.latitudeNorth,
                    centerLatitude = center.latitude,
                    centerLongitude = center.longitude
                )
                markers.setListings(listings)
                selectedListing?.let { previous ->
                    val latest = listings.firstOrNull { it.id == previous.id }
                    if (latest == null || !latest.canShowMarketplaceMarker()) dismissListingCard()
                    else if (latest.copy(distanceMeters = previous.distanceMeters) != previous) {
                        showListingCard(latest, animateOpening = false)
                    }
                }
                detailsListingId?.let { id ->
                    val latest = listings.firstOrNull { it.id == id }
                    detailsAvailability?.text = when {
                        latest == null -> "Currently unavailable"
                        latest.status == "reserved" -> "Fully reserved"
                        else -> "${MarketplaceMoney.formatQuantity(latest.availableQuantity, latest.quantityUnit)} available"
                    }
                    detailsEnquire?.isEnabled = latest?.canShowMarketplaceMarker() == true
                }
                updateMarkerPositions()
                mapStatus.visibility = View.GONE
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                mapStatus.visibility = View.VISIBLE
                mapStatus.text = "Could not load map listings"
                mapStatus.contentDescription = error.localizedMessage
            }
        }
    }

    private fun updateMarkerPositions() {
        val currentMap = map ?: return
        markers.project(currentMap.projection, currentMap.cameraPosition.zoom)
        positionListingCard()
    }

    /** Receives the safe map area and the floating controls from the Home layout. */
    internal fun setPreviewBounds(bounds: PreviewBounds, obstacles: List<PreviewBounds>) {
        val gap = dp(8)
        val location = myLocationButton?.let {
            PreviewBounds(it.left - gap, it.top - gap, it.right + gap, it.bottom + gap)
        }
        val nextObstacles = if (location == null) obstacles else obstacles + location
        if (popupBounds == bounds && popupObstacles == nextObstacles) return
        popupBounds = bounds
        popupObstacles = nextObstacles
        positionListingCard()
    }

    private fun positionListingCard() {
        val card = listingCard ?: return
        val listing = selectedListing ?: return
        val projection = map?.projection ?: return
        val bounds = popupBounds ?: return
        val pin = projection.toScreenLocation(LatLng(listing.latitude, listing.longitude))
        val x = pin.x.toInt()
        val y = pin.y.toInt()
        val pinHeight = dp(46)
        val belowGap = dp(4)
        val width = minOf(dp(310), bounds.right - bounds.left)
        val availableHeight = maxOf(y - pinHeight - bounds.top, bounds.bottom - y - belowGap)
        if (width < dp(160) || availableHeight < dp(88) ||
            x !in bounds.left..bounds.right || y !in bounds.top..bounds.bottom
        ) {
            card.visibility = View.INVISIBLE
            return
        }
        fun measureAndPlace(candidateWidth: Int, heightLimit: Int): ListingPreviewPlacement? {
            card.heightLimit = heightLimit
            card.measure(
                View.MeasureSpec.makeMeasureSpec(candidateWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(heightLimit, View.MeasureSpec.AT_MOST)
            )
            return placeListingPreview(
                x, y, candidateWidth, card.measuredHeight, bounds, popupObstacles, pinHeight, 0, belowGap
            )
        }
        val narrowerWidth = (width - dp(48)).coerceAtLeast(dp(160))
        val placement = measureAndPlace(width, availableHeight)
            ?: measureAndPlace(narrowerWidth, availableHeight)
            ?: measureAndPlace(width, minOf(dp(112), availableHeight))
        if (placement == null) {
            card.visibility = View.INVISIBLE
            return
        }
        val params = card.layoutParams
        if (params.width != card.measuredWidth || params.height != card.measuredHeight) {
            params.width = card.measuredWidth
            params.height = card.measuredHeight
            card.layoutParams = params
        }
        card.moveTo(placement)
        card.visibility = View.VISIBLE
    }

    private fun dismissListingCard(animated: Boolean = true) {
        val card = listingCard
        listingCard = null
        selectedListing = null
        markers.select(null)
        cardPhotoJob?.cancel()
        cardPhotoJob = null
        closingCard?.let {
            it.animate().cancel()
            mapRoot.removeView(it)
        }
        closingCard = null
        if (card == null) return
        card.finishOpening()
        card.animate().cancel()
        if (!animated || !card.isShown || !activity.mapAnimationsEnabled()) {
            mapRoot.removeView(card)
            return
        }
        closingCard = card
        // Remove the exiting card from hit testing immediately while it fades out.
        card.descendantFocusability = FrameLayout.FOCUS_BLOCK_DESCENDANTS
        card.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        fun disableClicks(view: View) {
            view.isClickable = false
            if (view is android.view.ViewGroup) {
                for (index in 0 until view.childCount) disableClicks(view.getChildAt(index))
            }
        }
        disableClicks(card)
        card.animate().alpha(0f).scaleX(0.95f).scaleY(0.95f).setDuration(150).withEndAction {
            mapRoot.removeView(card)
            if (closingCard === card) closingCard = null
        }.start()
    }

    private fun showListingCard(listing: NearbyListing, animateOpening: Boolean = true) {
        if (selectedListing?.id != listing.id) dismissListingCard(animated = false)
        else {
            cardPhotoJob?.cancel()
            listingCard?.let { mapRoot.removeView(it) }
        }
        selectedListing = listing
        markers.select(listing.id)
        val price = MarketplaceMoney.formatMinor(
            listing.effectivePriceMinorUnits, listing.currencyCode, listing.currencyExponent, listingFormat
        ) + " / ${listing.quantityUnit}"
        val availability = "${MarketplaceMoney.formatQuantity(listing.availableQuantity, listing.quantityUnit)} available"
        val distance = currentUserLocation()?.let { user ->
            val meters = FloatArray(1)
            Location.distanceBetween(user.latitude, user.longitude, listing.latitude, listing.longitude, meters)
            NumberFormat.getNumberInstance(listingFormat).apply {
                maximumFractionDigits = 1
            }.format(meters[0] / 1_000.0) + " km away"
        }
        val card = ListingMapPreview(
            activity, listing, price, availability, distance, listing.sellerId != currentUserId,
            onClose = { dismissListingCard() },
            onView = {
                dismissListingCard()
                showListingDetails(listing, price, distance)
            },
            onEnquire = {
                dismissListingCard()
                onStartChatWithSeller?.invoke(listing.sellerId, listing.id)
            }
        )
        listingCard = card
        mapRoot.addView(card, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.LEFT))
        positionListingCard()
        if (animateOpening && card.visibility == View.VISIBLE) card.open()
        if (listing.photoUrls.isNotEmpty()) {
            cardPhotoJob = listingsScope.launch {
                for (source in listing.photoUrls) {
                    val cached = thumbnails.get(source)
                    val bitmap = cached ?: withContext(Dispatchers.IO) { loadListingImage(source, dp(80)) }
                    if (bitmap != null) {
                        if (cached == null) thumbnails.put(source, bitmap)
                        card.thumbnail.setPadding(0, 0, 0, 0)
                        card.thumbnail.scaleType = ImageView.ScaleType.CENTER_CROP
                        card.thumbnail.setImageBitmap(bitmap)
                        break
                    }
                }
            }
        }
    }

    private fun loadListingImage(source: String, thumbnailSize: Int? = null): Bitmap? = runCatching {
        val options = BitmapFactory.Options()
        fun decode(stream: java.io.InputStream): Bitmap? {
            if (thumbnailSize != null) {
                val buffered = stream.buffered()
                buffered.mark(512 * 1024)
                options.inJustDecodeBounds = true
                BitmapFactory.decodeStream(buffered, null, options)
                buffered.reset()
                options.inJustDecodeBounds = false
                while (minOf(options.outWidth, options.outHeight) / (options.inSampleSize.coerceAtLeast(1) * 2) >= thumbnailSize) {
                    options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                }
                return BitmapFactory.decodeStream(buffered, null, options)
            }
            return BitmapFactory.decodeStream(stream, null, options)
        }
        when {
            source.startsWith("data:image/jpeg;base64,") ->
                android.util.Base64.decode(source.substringAfter(','), android.util.Base64.DEFAULT)
                    .inputStream().use(::decode)
            source.startsWith("https://", ignoreCase = true) -> {
                val connection = java.net.URI(source).toURL().openConnection().apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                }
                connection.getInputStream().use(::decode)
            }
            else -> null
        }
    }.getOrNull()

    private fun showListingDetails(listing: NearbyListing, price: String, distance: String?) {
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), dp(20))
        }
        fun addText(value: String, size: Float, color: Int, bold: Boolean = false) {
            if (value.isBlank()) return
            content.addView(TextView(activity).apply {
                text = value
                textSize = size
                setTextColor(color)
                if (bold) typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, 0, dp(10))
            })
        }
        addText(price, 24f, activity.getColor(com.nearnest.R.color.hb_price_highlight), bold = true)
        addText(when (listing.status.lowercase()) {
            "reserved" -> "Reserved"
            "unavailable" -> "Currently unavailable"
            else -> "${MarketplaceMoney.formatQuantity(listing.availableQuantity, listing.quantityUnit)} available"
        }, 14f, activity.getColor(com.nearnest.R.color.hb_text_secondary), bold = true)
        detailsListingId = listing.id
        detailsAvailability = content.getChildAt(content.childCount - 1) as? TextView
        addText(listOfNotNull(listing.category, distance, listing.pickupArea)
            .filter { it.isNotBlank() }.joinToString(" \u00B7 "), 14f, activity.getColor(com.nearnest.R.color.hb_text_secondary))
        addText(listing.description.ifBlank { "No description provided." }, 16f, activity.getColor(com.nearnest.R.color.hb_text_primary))
        val photos = listing.photoUrls.mapIndexed { index, source ->
            val preview = android.widget.ImageView(activity).apply {
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                contentDescription = "Listing photo ${index + 1}"
                setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_product_background))
            }
            content.addView(preview, LinearLayout.LayoutParams(-1, dp(220)).apply {
                bottomMargin = dp(10)
            })
            source to preview
        }
        val dialogBuilder = AlertDialog.Builder(activity)
            .setTitle(listing.title)
            .setView(android.widget.ScrollView(activity).apply { addView(content) })
            .setNegativeButton("Close", null)
        val canEnquire = listing.sellerId != currentUserId
        if (canEnquire) dialogBuilder.setPositiveButton("Enquire", null)
        val dialog = dialogBuilder.create()
        dialog.show()
        detailsEnquire = dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            isEnabled = listing.canShowMarketplaceMarker()
            contentDescription = "Enquire with seller"
            setOnClickListener {
                dialog.dismiss()
                onStartChatWithSeller?.invoke(listing.sellerId, listing.id)
            }
        }
        val photoJob = listingsScope.launch {
            for ((source, preview) in photos) {
                val bitmap = withContext(Dispatchers.IO) { loadListingImage(source) }
                if (bitmap != null) {
                    preview.setImageBitmap(bitmap)
                } else {
                    val index = content.indexOfChild(preview)
                    content.removeView(preview)
                    content.addView(TextView(activity).apply { text = "Photo unavailable" }, index)
                }
            }
        }
        dialog.setOnDismissListener {
            photoJob.cancel()
            detailsListingId = null; detailsAvailability = null; detailsEnquire = null
        }
    }

    /** Returns the current map center as a pickup coordinate when available. */
    fun currentMapCenter(): PickupPoint? {
        val target = map?.cameraPosition?.target ?: return null
        return PickupPoint(target.latitude, target.longitude)
    }

    /** Returns the last device location when location permission is available. */
    fun currentUserLocation(): PickupPoint? {
        if (!hasLocationPermission()) return null
        val location = map?.locationComponent?.lastKnownLocation ?: lastUserLocation ?: return null
        lastUserLocation = location
        return PickupPoint(location.latitude, location.longitude)
    }

    /** Reloads listing markers for the map's current visible bounds. */
    fun refreshNearbyListings() = loadListingsInViewport()

    /** Adjusts map camera padding for controls at the bottom of the screen. */
    fun setBottomObstructionPx(bottomObstructionPx: Int) {
        val button = myLocationButton ?: return
        val params = button.layoutParams as? FrameLayout.LayoutParams ?: return
        params.bottomMargin = bottomObstructionPx
        button.layoutParams = params
    }

    /** Toggles map labels without reloading the map. */
    fun setLabelsVisible(visible: Boolean) {
        labelsVisible = visible
        currentStyle?.layers
            ?.filterIsInstance<SymbolLayer>()
            ?.forEach { layer ->
                layer.setProperties(visibility(if (labelsVisible) Property.VISIBLE else Property.NONE))
            }
    }

    /** Resets the map bearing to north. */
    fun resetMapOrientation() {
        val currentMap = map ?: return
        val currentPosition = currentMap.cameraPosition
        val northUpPosition = CameraPosition.Builder()
            .target(currentPosition.target)
            .zoom(currentPosition.zoom)
            .bearing(0.0)
            .tilt(0.0)
            .build()
        currentMap.animateCamera(CameraUpdateFactory.newCameraPosition(northUpPosition), 350)
    }

    /** Forwards Android start lifecycle to owned map views. */
    fun onStart() = mapView.onStart()
    /** Resumes owned map views and location updates. */
    fun onResume() {
        mapView.onResume()
        markers.setResumed(true)
        loadListingsInViewport()
    }
    /** Pauses owned map views and location updates. */
    fun onPause() {
        markers.setResumed(false)
        listingCard?.finishOpening()
        mapView.onPause()
    }
    /** Stops owned map views and location updates. */
    fun onStop() = mapView.onStop()
    /** Forwards Android low-memory notification to the map view. */
    fun onLowMemory() = mapView.onLowMemory()
    /** Releases resources and cancels work owned by this screen. */
    fun onDestroy() {
        dismissListingCard(animated = false)
        viewportJob?.cancel()
        listingsScope.cancel()
        thumbnails.evictAll()
        mapView.onDestroy()
    }
    /** Saves state needed to restore the current view. */
    fun onSaveInstanceState(outState: Bundle) = mapView.onSaveInstanceState(outState)

    private companion object {
        const val MAP_STYLE_URL = "asset://map/nearnest-map-style.json"
        const val LOCATION_PERMISSION_REQUEST = 4102
        const val USER_LOCATION_ZOOM = 18.0
        const val VIEWPORT_REQUEST_DEBOUNCE_MS = 100L
    }
}
