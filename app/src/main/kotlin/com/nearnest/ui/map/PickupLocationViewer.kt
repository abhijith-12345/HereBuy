package com.nearnest.ui.map

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.TextView
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView

/** A single lazily-created local map view for a tapped encrypted pickup-location card. */
class PickupLocationViewer(
    private val activity: Activity,
    private val point: PickupPoint,
    private val title: String,
    private val address: String,
    private val onClose: () -> Unit
) {
    private lateinit var mapView: MapView
    private var destroyed = false

    fun createView(): View {
        MapLibre.getInstance(activity)
        val root = FrameLayout(activity).apply { setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_screen_background)) }
        mapView = MapView(activity)
        mapView.onCreate(null)
        root.addView(mapView, FrameLayout.LayoutParams(-1, -1))
        root.addView(TextView(activity).apply {
            text = "●"
            textSize = 34f
            gravity = Gravity.CENTER
            setTextColor(activity.getColor(com.nearnest.R.color.hb_deep_emerald))
            elevation = dp(6).toFloat()
            contentDescription = "Shared pickup point"
        }, FrameLayout.LayoutParams(dp(52), dp(60), Gravity.CENTER))
        val header = TextView(activity).apply {
            text = if (address.isBlank()) title else "$title\n$address"
            textSize = 16f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(14), dp(64), dp(14))
            setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_screen_background))
            elevation = dp(5).toFloat()
        }
        root.addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(TextView(activity).apply {
            text = "‹"
            textSize = 32f
            gravity = Gravity.CENTER
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
            setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_screen_background))
            elevation = dp(6).toFloat()
            setOnClickListener { onClose() }
            contentDescription = "Close pickup map"
        }, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP or Gravity.END))
        root.setOnApplyWindowInsetsListener { _, insets ->
            val top = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                insets.getInsets(WindowInsets.Type.systemBars()).top else insets.systemWindowInsetTop
            (header.layoutParams as FrameLayout.LayoutParams).also { it.topMargin = top }.let { header.layoutParams = it }
            insets
        }
        mapView.getMapAsync { map ->
            map.uiSettings.isCompassEnabled = true
            map.setStyle("asset://map/nearnest-map-style.json") {
                map.cameraPosition = CameraPosition.Builder()
                    .target(LatLng(point.latitude, point.longitude)).zoom(16.0).build()
            }
        }
        return root
    }

    fun onStart() { if (::mapView.isInitialized && !destroyed) mapView.onStart() }
    fun onResume() { if (::mapView.isInitialized && !destroyed) mapView.onResume() }
    fun onPause() { if (::mapView.isInitialized && !destroyed) mapView.onPause() }
    fun onStop() { if (::mapView.isInitialized && !destroyed) mapView.onStop() }
    fun onLowMemory() { if (::mapView.isInitialized && !destroyed) mapView.onLowMemory() }
    fun onSaveInstanceState(outState: Bundle) { if (::mapView.isInitialized && !destroyed) mapView.onSaveInstanceState(outState) }
    fun onDestroy() { if (::mapView.isInitialized && !destroyed) { destroyed = true; mapView.onDestroy() } }
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
}
