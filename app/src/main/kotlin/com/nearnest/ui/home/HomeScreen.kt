// FILE GUIDE: Composes the map, search controls, bottom navigation, profile, posted items, sell form, and pickup picker overlays.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest.ui.home

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Toast
import com.nearnest.R
import com.nearnest.data.remote.ApiUser
import com.nearnest.data.remote.AuthRepository
import com.nearnest.data.remote.ChatRepository
import com.nearnest.data.remote.ListingAlertRepository
import com.nearnest.data.remote.PushDeviceRepository
import com.nearnest.ui.map.MapScreen
import com.nearnest.ui.map.PreviewBounds
import com.nearnest.ui.map.PickupLocationPicker
import com.nearnest.ui.profile.ProfileScreen
import com.nearnest.ui.sell.SellItemScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Landing screen for HereBuy, with the nearby map as its main content. */
class HomeScreen(
    private val activity: Activity,
    private val currentUser: ApiUser,
    private val onSignOut: () -> Unit = {}
) {
    private val mapScreen = MapScreen(activity, currentUser.id)
    private val alertRepository = ListingAlertRepository(activity)
    private val pushDeviceRepository = PushDeviceRepository()
    private val chatRepository = ChatRepository(activity)
    private val alertScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var showMapLabels = true
    private var hasStarted = false
    private var hasResumed = false
    private var activePicker: PickupLocationPicker? = null
    private var activePickerView: View? = null
    private var activeSellScreen: SellItemScreen? = null
    private var activeSellView: View? = null
    private var activeMyListingsScreen: MyListingsScreen? = null
    private var activeMyListingsView: View? = null
    private var chatScreen: ChatScreen? = null
    private var conversationOpen = false
    private var savedChatStatusBarColor: Int? = null
    private var savedChatNavigationBarColor: Int? = null
    private var savedChatSystemUiFlags: Int? = null
    private var chatView: View? = null
    private var contentTopInset = 0
    private var contentBottomInset = 0
    private var contentLeftInset = 0
    private var contentRightInset = 0
    private var contentKeyboardInset = 0
    private var notificationsScreen: ListingNotificationsScreen? = null
    private var alertPollingJob: Job? = null
    private var marketplaceSignature: String? = null
    private var chatUnreadPollingJob: Job? = null
    private var notificationBadgeUpdater: ((Int) -> Unit)? = null
    private var bottomNavigationBar: BottomNavBar? = null
    private var selectedDestination = BottomNavBar.Destination.HOME
    private var backAction: (() -> Boolean)? = null
    private var pushToken: String? = null
    private var registeredPushSettings: String? = null
    private var activeProfileScreen: ProfileScreen? = null

    /** Builds and returns this component's Android view hierarchy. */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        activeSellScreen?.onActivityResult(requestCode, resultCode, data)
        chatScreen?.onActivityResult(requestCode, resultCode, data)
        activeProfileScreen?.onActivityResult(requestCode, resultCode, data)
    }

    fun createView(savedInstanceState: Bundle?): View {
        val root = FrameLayout(activity).apply {
            setBackgroundColor(activity.getColor(com.nearnest.R.color.hb_screen_background))
        }
        val mapContent = mapScreen.createView(savedInstanceState)
        root.addView(mapContent, FrameLayout.LayoutParams(-1, -1))
        val compact = isCompactLayout()
        val navigationBarHeightDp = if (compact) 82 else 100
        val mapControls = mutableListOf<View>()
        val profileScreen = ProfileScreen(activity, currentUser, onSignOut, onOpenConversation = { openChatConversation(it) })
        activeProfileScreen = profileScreen
        val profileView = profileScreen.createView(navigationBarHeightDp).apply {
            visibility = View.GONE
        }
        val alertsScreen = ListingNotificationsScreen(activity, alertRepository)
        notificationsScreen = alertsScreen
        val alertsView = alertsScreen.createView().apply { visibility = View.GONE }
        lateinit var navigationBar: BottomNavBar
        lateinit var showMyListings: () -> Unit
        var sellOpenedFromMyListings = false
        /** Closes the pickup map overlay and releases its MapView lifecycle resources. */
        fun dismissPicker() {
            val picker = activePicker ?: return
            if (hasResumed) picker.onPause()
            if (hasStarted) picker.onStop()
            picker.onDestroy()
            activePickerView?.let(root::removeView)
            activePickerView = null
            activePicker = null
        }
        /** Removes the posted-items screen and restores the main map and bottom navigation. */
        fun closeMyListings() {
            activeMyListingsScreen?.onDestroy()
            activeMyListingsScreen = null
            activeMyListingsView?.let(root::removeView)
            activeMyListingsView = null
            profileView.visibility = View.GONE
            alertsView.visibility = View.GONE
            chatView?.visibility = View.GONE
            chatScreen?.setVisible(false)
            mapContent.visibility = View.VISIBLE
            mapControls.forEach { it.visibility = View.VISIBLE }
            navigationBar.visibility = View.VISIBLE
            selectedDestination = BottomNavBar.Destination.HOME
            navigationBar.selectDestination(BottomNavBar.Destination.HOME)
        }
        /** Removes the sell form and returns to its originating screen, refreshing data when requested. */
        fun closeSellScreen(refreshListings: Boolean = false, returnToMyListings: Boolean = false) {
            dismissPicker()
            activeSellScreen?.onDestroy()
            activeSellScreen = null
            activeSellView?.let(root::removeView)
            activeSellView = null
            profileView.visibility = View.GONE
            alertsView.visibility = View.GONE
            chatView?.visibility = View.GONE
            chatScreen?.setVisible(false)
            mapContent.visibility = if (returnToMyListings) View.GONE else View.VISIBLE
            mapControls.forEach { it.visibility = if (returnToMyListings) View.GONE else View.VISIBLE }
            activeMyListingsView?.visibility = if (returnToMyListings) View.VISIBLE else View.GONE
            navigationBar.visibility = if (returnToMyListings) View.GONE else View.VISIBLE
            if (!returnToMyListings) {
                selectedDestination = BottomNavBar.Destination.HOME
                navigationBar.selectDestination(BottomNavBar.Destination.HOME)
            }
            if (refreshListings) mapScreen.refreshNearbyListings()
        }
        /** Opens the listing form and remembers whether Back should return to posted items. */
        fun showSellScreen(fromMyListings: Boolean = false) {
            if (activeSellScreen != null) return
            sellOpenedFromMyListings = fromMyListings
            profileView.visibility = View.GONE
            chatView?.visibility = View.GONE
            chatScreen?.setVisible(false)
            mapContent.visibility = View.GONE
            mapControls.forEach { it.visibility = View.GONE }
            navigationBar.visibility = View.GONE
            val screen = SellItemScreen(
                activity = activity,
                initialPickupPoint = mapScreen.currentMapCenter(),
                onPickLocation = { initialPoint, onSelected ->
                    dismissPicker()
                    val picker = PickupLocationPicker(
                        activity = activity,
                        initialPoint = initialPoint,
                        onSelected = { point ->
                            dismissPicker()
                            onSelected(point)
                        },
                        onCancel = { dismissPicker() }
                    )
                    activePicker = picker
                    activePickerView = picker.createView()
                    root.addView(activePickerView, FrameLayout.LayoutParams(-1, -1))
                    if (hasStarted) picker.onStart()
                    if (hasResumed) picker.onResume()
                },
                onClose = { closeSellScreen(returnToMyListings = fromMyListings) },
                onListingCreated = {
                    closeSellScreen(refreshListings = true, returnToMyListings = fromMyListings)
                    if (fromMyListings) activeMyListingsScreen?.refresh()
                }
            )
            activeSellScreen = screen
            activeSellView = screen.createView()
            activeSellView?.setPadding(
                contentLeftInset, contentTopInset, contentRightInset, maxOf(contentBottomInset, contentKeyboardInset)
            )
            root.addView(activeSellView, FrameLayout.LayoutParams(-1, -1))
        }
        // Opens seller-owned listings, reusing and refreshing the screen if it is already open.
        showMyListings = {
            if (activeMyListingsScreen != null) {
                activeMyListingsScreen?.refresh()
            } else {
                profileView.visibility = View.GONE
                alertsView.visibility = View.GONE
                chatView?.visibility = View.GONE
                chatScreen?.setVisible(false)
                mapContent.visibility = View.GONE
                mapControls.forEach { it.visibility = View.GONE }
                navigationBar.visibility = View.GONE
                val screen = MyListingsScreen(
                    activity = activity,
                    onSellNew = { showSellScreen(fromMyListings = true) },
                    onClose = { closeMyListings() }
                )
                activeMyListingsScreen = screen
                activeMyListingsView = screen.createView()
                activeMyListingsView?.setPadding(
                    contentLeftInset, contentTopInset, contentRightInset, contentBottomInset
                )
                root.addView(activeMyListingsView, FrameLayout.LayoutParams(-1, -1))
            }
        }
        navigationBar = BottomNavBar(activity, onDestinationSelected = { destination ->
            selectedDestination = destination
            when (destination) {
                BottomNavBar.Destination.PROFILE -> {
                    chatScreen?.setVisible(false)
                    chatView?.visibility = View.GONE
                    alertsView.visibility = View.GONE
                    profileScreen.refresh()
                    mapContent.visibility = View.GONE
                    mapControls.forEach { it.visibility = View.GONE }
                    profileView.visibility = View.VISIBLE
                }
                BottomNavBar.Destination.HOME -> {
                    mapScreen.refreshNearbyListings()
                    chatScreen?.setVisible(false)
                    chatView?.visibility = View.GONE
                    alertsView.visibility = View.GONE
                    profileView.visibility = View.GONE
                    mapContent.visibility = View.VISIBLE
                    mapControls.forEach { it.visibility = View.VISIBLE }
                }
                BottomNavBar.Destination.NOTIFICATIONS -> {
                    chatScreen?.setVisible(false)
                    chatView?.visibility = View.GONE
                    profileView.visibility = View.GONE
                    mapContent.visibility = View.GONE
                    mapControls.forEach { it.visibility = View.GONE }
                    alertsView.visibility = View.VISIBLE
                    alertsScreen.open(mapScreen.currentUserLocation() != null)
                    navigationBar.setNotificationCount(alertRepository.getUnreadCount())
                }
                BottomNavBar.Destination.CHAT -> {
                    alertsView.visibility = View.GONE
                    profileView.visibility = View.GONE
                    mapContent.visibility = View.GONE
                    mapControls.forEach { it.visibility = View.GONE }
                    if (chatView == null) {
                        prepareChatScreen()
                        chatView = chatScreen?.createView()?.apply {
                            setPadding(0, contentTopInset, 0, chatBottomPadding(navigationBar))
                            clipToPadding = false
                        }
                        chatView?.let { view ->
                            root.addView(view, root.indexOfChild(navigationBar), FrameLayout.LayoutParams(-1, -1))
                        }
                    }
                    chatView?.visibility = View.VISIBLE
                    chatScreen?.setVisible(true)
                }
            }
        }, onSellingClick = { showMyListings() })
        bottomNavigationBar = navigationBar
        prepareChatScreen()
        val searchBarHeightDp = if (compact) 46 else 50
        val searchTopOffsetDp = if (compact) 48 else 80
        val controlSizeDp = if (compact) 42 else 48
        val controlGapDp = if (compact) 8 else 12
        val settingsTopOffsetDp = searchTopOffsetDp + searchBarHeightDp + 12
        val compassBottomMarginDp = navigationBar.preferredHeightDp + controlGapDp
        val gpsBottomMarginDp = compassBottomMarginDp + controlSizeDp + controlGapDp
        val searchWidthDp = (activity.resources.configuration.screenWidthDp - 32)
            .coerceAtLeast(0)
            .coerceAtMost(640)

        val searchBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            background = GradientDrawable().apply {
                setColor(activity.getColor(com.nearnest.R.color.hb_card_background))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), activity.getColor(com.nearnest.R.color.hb_border))
            }
            elevation = dp(3).toFloat()
        }
        val searchIcon = ImageView(activity).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = ColorStateList.valueOf(activity.getColor(com.nearnest.R.color.hb_text_secondary))
            contentDescription = "Search"
        }
        searchBar.addView(searchIcon, LinearLayout.LayoutParams(dp(22), dp(22)))
        val searchInput = EditText(activity).apply {
            hint = "Search nearby items"
            textSize = 15f
            setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary))
            setHintTextColor(activity.getColor(com.nearnest.R.color.hb_text_secondary))
            background = null
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setPadding(dp(10), 0, 0, 0)
        }
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, -1, 1f))
        root.addView(
            searchBar,
            FrameLayout.LayoutParams(dp(searchWidthDp), dp(searchBarHeightDp), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(searchTopOffsetDp)
            }
        )
        mapControls += searchBar

        val mapSettingsButton = ImageButton(activity).apply {
            contentDescription = "Map filters"
            setImageResource(R.drawable.ic_map_filter)
            imageTintList = ColorStateList.valueOf(activity.getColor(com.nearnest.R.color.hb_text_secondary))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activity.getColor(com.nearnest.R.color.hb_card_background))
                setStroke(dp(1), activity.getColor(com.nearnest.R.color.hb_border))
            }
            elevation = dp(4).toFloat()
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                val popup = PopupMenu(activity, this)
                val labelsItem = popup.menu.add("Show map labels").apply {
                    isCheckable = true
                    isChecked = showMapLabels
                }
                val radiusItem = popup.menu.add("Item alerts within ${alertRepository.getRadiusKm()} km")
                popup.setOnMenuItemClickListener { selected ->
                    if (selected == labelsItem) {
                        showMapLabels = !showMapLabels
                        labelsItem.isChecked = showMapLabels
                        mapScreen.setLabelsVisible(showMapLabels)
                    } else if (selected == radiusItem) {
                        showAlertRadiusDialog { radius ->
                            alertRepository.setRadiusKm(radius)
                            radiusItem.title = "Item alerts within $radius km"
                            notificationsScreen?.refresh(mapScreen.currentUserLocation() != null)
                            restartAlertPolling()
                        }
                    }
                    true
                }
                popup.show()
            }
        }
        root.addView(
            mapSettingsButton,
            FrameLayout.LayoutParams(dp(controlSizeDp), dp(controlSizeDp), Gravity.TOP or Gravity.END).apply {
                marginEnd = dp(16)
                topMargin = dp(settingsTopOffsetDp)
            }
        )
        mapControls += mapSettingsButton

        val compassButton = ImageButton(activity).apply {
            contentDescription = "Reset map direction to north"
            setImageResource(R.drawable.ic_map_compass)
            imageTintList = null
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activity.getColor(com.nearnest.R.color.hb_card_background))
                setStroke(dp(1), activity.getColor(com.nearnest.R.color.hb_border))
            }
            elevation = dp(4).toFloat()
            val iconPadding = if (compact) 10 else 12
            setPadding(dp(iconPadding), dp(iconPadding), dp(iconPadding), dp(iconPadding))
            setOnClickListener { mapScreen.resetMapOrientation() }
        }
        mapScreen.onMapBearingChanged = { bearing -> compassButton.rotation = -bearing }
        root.addView(
            compassButton,
            FrameLayout.LayoutParams(dp(controlSizeDp), dp(controlSizeDp), Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = dp(16)
                bottomMargin = dp(compassBottomMarginDp)
            }
        )
        mapControls += compassButton

        root.addView(profileView, FrameLayout.LayoutParams(-1, -1))
        root.addView(alertsView, FrameLayout.LayoutParams(-1, -1))
        notificationBadgeUpdater = navigationBar::setNotificationCount
        navigationBar.setNotificationCount(alertRepository.getUnreadCount())
        root.addView(
            navigationBar,
            FrameLayout.LayoutParams(-1, dp(navigationBar.preferredHeightDp), Gravity.BOTTOM)
        )
        mapScreen.onStartChatWithSeller = { sellerId, listingId ->
            if (sellerId == currentUser.id) {
                Toast.makeText(activity, "This is your listing.", Toast.LENGTH_SHORT).show()
            } else {
                navigationBar.selectDestination(BottomNavBar.Destination.CHAT)
                chatScreen?.startConversationWithUser(sellerId, listingId)
            }
        }
        root.setOnApplyWindowInsetsListener { _, insets ->
            val cutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) insets.displayCutout else null
            val (leftInset, topInset, rightInset, bottomInset) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val systemBars = insets.getInsets(WindowInsets.Type.systemBars())
                val safeCutout = insets.getInsets(WindowInsets.Type.displayCutout())
                listOf(
                    maxOf(systemBars.left, safeCutout.left),
                    maxOf(systemBars.top, safeCutout.top),
                    maxOf(systemBars.right, safeCutout.right),
                    maxOf(systemBars.bottom, safeCutout.bottom)
                )
            } else {
                listOf(
                    maxOf(insets.systemWindowInsetLeft, cutout?.safeInsetLeft ?: 0),
                    maxOf(insets.systemWindowInsetTop, cutout?.safeInsetTop ?: 0),
                    maxOf(insets.systemWindowInsetRight, cutout?.safeInsetRight ?: 0),
                    maxOf(insets.systemWindowInsetBottom, cutout?.safeInsetBottom ?: 0)
                )
            }
            contentTopInset = topInset
            contentBottomInset = bottomInset
            contentLeftInset = leftInset
            contentRightInset = rightInset
            contentKeyboardInset = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                insets.getInsets(WindowInsets.Type.ime()).bottom
            } else {
                // Earlier Android versions resize the window with adjustResize.
                0
            }

            val searchLayout = searchBar.layoutParams as FrameLayout.LayoutParams
            searchLayout.topMargin = topInset + dp(searchTopOffsetDp)
            searchBar.layoutParams = searchLayout

            val settingsLayout = mapSettingsButton.layoutParams as FrameLayout.LayoutParams
            settingsLayout.topMargin = topInset + dp(settingsTopOffsetDp)
            mapSettingsButton.layoutParams = settingsLayout

            val compassLayout = compassButton.layoutParams as FrameLayout.LayoutParams
            compassLayout.bottomMargin = bottomInset + dp(compassBottomMarginDp)
            compassButton.layoutParams = compassLayout

            val navigationLayout = navigationBar.layoutParams as FrameLayout.LayoutParams
            navigationLayout.bottomMargin = bottomInset
            navigationBar.layoutParams = navigationLayout

            profileView.setPadding(0, topInset, 0, bottomInset)
            alertsView.setPadding(0, topInset, 0, bottomInset)
            activeSellView?.setPadding(leftInset, topInset, rightInset, maxOf(bottomInset, contentKeyboardInset))
            activeMyListingsView?.setPadding(leftInset, topInset, rightInset, bottomInset)
            chatView?.setPadding(0, topInset, 0, chatBottomPadding(navigationBar))

            mapScreen.setBottomObstructionPx(bottomInset + dp(gpsBottomMarginDp))
            insets
        }
        root.viewTreeObserver.addOnGlobalLayoutListener {
            if (mapContent.isShown) {
                val gap = dp(8)
                val bounds = PreviewBounds(
                    contentLeftInset + gap, searchBar.bottom + gap,
                    root.width - contentRightInset - gap, navigationBar.top - gap
                )
                val obstacles = listOf(mapSettingsButton, compassButton).map { button ->
                    PreviewBounds(button.left - gap, button.top - gap, button.right + gap, button.bottom + gap)
                }
                mapScreen.setPreviewBounds(bounds, obstacles)
            }
        }

        backAction = {
            when {
                activePicker != null -> {
                    dismissPicker()
                    true
                }
                activeSellScreen != null -> {
                    closeSellScreen(returnToMyListings = sellOpenedFromMyListings)
                    true
                }
                activeMyListingsScreen != null -> {
                    closeMyListings()
                    true
                }
                selectedDestination == BottomNavBar.Destination.CHAT && chatScreen?.handleBackPressed() == true -> true
                selectedDestination != BottomNavBar.Destination.HOME -> {
                    navigationBar.selectDestination(BottomNavBar.Destination.HOME)
                    true
                }
                else -> false
            }
        }

        return root
    }

    private fun chatBottomPadding(navigationBar: BottomNavBar): Int =
        if (contentKeyboardInset > 0) {
            // The keyboard covers bottom navigation; place the composer directly above it.
            maxOf(contentBottomInset, contentKeyboardInset)
        } else if (conversationOpen) {
            contentBottomInset
        } else {
            contentBottomInset + dp(navigationBar.preferredHeightDp)
        }

    /** Closes the topmost in-app screen and reports whether Back was consumed. */
    fun handleBackPressed(): Boolean = backAction?.invoke() ?: false

    /** Opens a conversation requested by a chat notification after authentication. */
    fun openChatConversation(conversationId: String) {
        bottomNavigationBar?.selectDestination(BottomNavBar.Destination.CHAT)
        chatScreen?.openConversationFromNotification(conversationId)
    }

    /** Supplies the current FCM token after Android notification permission is granted. */
    fun setPushToken(token: String) {
        pushToken = token
        registeredPushSettings = null
        restartAlertPolling()
    }

    /** Handles the result of the device location permission prompt. */
    fun onRequestPermissionsResult(requestCode: Int, grantResults: IntArray) =
        mapScreen.onRequestPermissionsResult(requestCode, grantResults).also {
            chatScreen?.onRequestPermissionsResult(requestCode, grantResults)
            restartAlertPolling()
        }

    /** Forwards Android start lifecycle to owned map views. */
    fun onStart() {
        hasStarted = true
        mapScreen.onStart()
        activePicker?.onStart()
    }

    /** Resumes owned map views and location updates. */
    fun onResume() {
        hasResumed = true
        activeProfileScreen?.refresh()
        mapScreen.onResume()
        activePicker?.onResume()
        chatScreen?.onResume()
        startAlertPolling()
        startChatUnreadPolling()
    }

    /** Pauses owned map views and location updates. */
    fun onPause() {
        hasResumed = false
        alertPollingJob?.cancel()
        alertPollingJob = null
        chatUnreadPollingJob?.cancel()
        chatUnreadPollingJob = null
        chatScreen?.onPause()
        activePicker?.onPause()
        mapScreen.onPause()
    }

    /** Stops owned map views and location updates. */
    fun onStop() {
        hasStarted = false
        activePicker?.onStop()
        mapScreen.onStop()
    }

    /** Forwards Android low-memory notification to the map view. */
    fun onLowMemory() {
        mapScreen.onLowMemory()
        activePicker?.onLowMemory()
    }

    /** Releases resources and cancels work owned by this screen. */
    fun onDestroy() {
        activeProfileScreen?.dispose()
        activeProfileScreen = null
        backAction = null
        alertPollingJob?.cancel()
        alertScope.coroutineContext[Job]?.cancel()
        notificationBadgeUpdater = null
        bottomNavigationBar = null
        chatScreen?.onPause()
        chatScreen?.onDestroy()
        activePicker?.onDestroy()
        activeSellScreen?.onDestroy()
        activeMyListingsScreen?.onDestroy()
        mapScreen.onDestroy()
    }

    /** Saves state needed to restore the current view. */
    fun onSaveInstanceState(outState: Bundle) {
        mapScreen.onSaveInstanceState(outState)
        activePicker?.onSaveInstanceState(outState)
    }

    /** Converts a density-independent pixel value to screen pixels. */
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    /** Starts foreground polling for newly live listings around the device location. */
    private fun startAlertPolling() {
        if (!hasResumed || alertPollingJob?.isActive == true) return
        val token = AuthRepository(activity).getAccessToken() ?: return
        alertPollingJob = alertScope.launch {
            while (isActive) {
                val location = mapScreen.currentUserLocation()
                pushToken?.let { deviceToken ->
                    try {
                        val showPreviews = activity.getSharedPreferences(CHAT_NOTIFICATION_PREFERENCES, Activity.MODE_PRIVATE)
                            .getBoolean(SHOW_CHAT_PREVIEWS, false)
                        val settingsKey = "$deviceToken:${location?.latitude}:${location?.longitude}:" +
                            "${alertRepository.getRadiusKm()}:$showPreviews"
                        if (settingsKey != registeredPushSettings) {
                            pushDeviceRepository.register(
                                token, deviceToken, location?.latitude, location?.longitude,
                                alertRepository.getRadiusKm(), showPreviews
                            )
                            registeredPushSettings = settingsKey
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("HereBuy", "Could not register push notifications", error)
                    }
                }
                if (location != null) {
                    try {
                        val unread = alertRepository.checkForNewListings(token, location.latitude, location.longitude)
                        notificationBadgeUpdater?.invoke(unread)
                        notificationsScreen?.refresh(true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("HereBuy", "Could not refresh nearby item alerts", error)
                    }
                } else notificationsScreen?.refresh(false)
                delay(ALERT_POLL_INTERVAL_MS)
            }
        }
    }

    /** Restarts foreground alert polling after the radius or location access changes. */
    private fun restartAlertPolling() {
        alertPollingJob?.cancel()
        alertPollingJob = null
        startAlertPolling()
    }

    private fun prepareChatScreen() {
        if (chatScreen != null) return
        chatScreen = ChatScreen(
            activity = activity,
            currentUser = currentUser,
            repository = chatRepository,
            onExploreMap = { bottomNavigationBar?.selectDestination(BottomNavBar.Destination.HOME) },
            onUnreadCountChanged = { bottomNavigationBar?.setChatCount(it) },
            onConversationVisibilityChanged = { open ->
                if (conversationOpen != open) {
                    conversationOpen = open
                    if (open) {
                        savedChatStatusBarColor = activity.window.statusBarColor
                        savedChatNavigationBarColor = activity.window.navigationBarColor
                        savedChatSystemUiFlags = activity.window.decorView.systemUiVisibility
                        activity.window.statusBarColor = activity.getColor(R.color.hb_header_background)
                        activity.window.navigationBarColor = activity.getColor(R.color.hb_nav_background)
                        var flags = activity.window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                        activity.window.decorView.systemUiVisibility = flags
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            activity.window.insetsController?.setSystemBarsAppearance(
                                0, android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
                        }
                    } else {
                        savedChatStatusBarColor?.let { activity.window.statusBarColor = it }
                        savedChatNavigationBarColor?.let { activity.window.navigationBarColor = it }
                        savedChatSystemUiFlags?.let { activity.window.decorView.systemUiVisibility = it }
                    }
                    bottomNavigationBar?.let { navigation ->
                        if (selectedDestination == BottomNavBar.Destination.CHAT) {
                            navigation.visibility = if (open) View.GONE else View.VISIBLE
                        }
                        chatView?.setPadding(0, contentTopInset, 0, chatBottomPadding(navigation))
                    }
                }
            },
            onChatPreviewPreferenceChanged = {
                registeredPushSettings = null
                restartAlertPolling()
            }
        )
        if (hasResumed) chatScreen?.onResume()
    }

    private fun startChatUnreadPolling() {
        if (!hasResumed || chatUnreadPollingJob?.isActive == true) return
        val token = AuthRepository(activity).getAccessToken() ?: return
        chatUnreadPollingJob = alertScope.launch {
            var encryptionReady = false
            while (isActive) {
                if (!encryptionReady) {
                    try {
                        chatScreen?.prepareEncryption(token)
                        encryptionReady = true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("HereBuy", "Could not prepare chat encryption", error)
                    }
                }
                if (selectedDestination != BottomNavBar.Destination.CHAT) {
                    try {
                        val threads = chatRepository.getConversations(token)
                        val signature = chatRepository.inventoryRevision + threads.joinToString { "${it.id}:${it.updatedAt}" }
                        if (marketplaceSignature != signature) {
                            if (marketplaceSignature != null) {
                                mapScreen.refreshNearbyListings()
                                activeMyListingsScreen?.refresh()
                                activeProfileScreen?.refresh()
                            }
                            marketplaceSignature = signature
                        }
                        val unreadCount = threads.sumOf { it.unreadCount }
                        bottomNavigationBar?.setChatCount(unreadCount)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("HereBuy", "Could not refresh unread message count", error)
                    }
                }
                chatScreen?.retryQueuedMessages()
                delay(CHAT_UNREAD_POLL_INTERVAL_MS)
            }
        }
    }

    /** Lets the user choose the distance used to match nearby live listings. */
    private fun showAlertRadiusDialog(onSelected: (Int) -> Unit) {
        val options = intArrayOf(1, 2, 5, 10, 20, 50, 100)
        AlertDialog.Builder(activity)
            .setTitle("Item alert radius")
            .setSingleChoiceItems(options.map { "$it km" }.toTypedArray(), options.indexOf(alertRepository.getRadiusKm())) { dialog, which ->
                onSelected(options[which])
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Reports whether the device is using a compact or landscape layout. */
    private fun isCompactLayout(): Boolean {
        val configuration = activity.resources.configuration
        return configuration.screenHeightDp < 500 ||
            configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    private companion object {
        const val ALERT_POLL_INTERVAL_MS = 60_000L
        const val CHAT_UNREAD_POLL_INTERVAL_MS = 5_000L
        const val CHAT_NOTIFICATION_PREFERENCES = "herebuy_chat_notification_preferences"
        const val SHOW_CHAT_PREVIEWS = "show_previews"
    }
}
