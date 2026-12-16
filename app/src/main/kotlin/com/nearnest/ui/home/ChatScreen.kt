package com.nearnest.ui.home

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.LinearGradient
import android.graphics.Shader
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.WindowManager
import android.app.Dialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipboardManager
import android.content.ClipData
import android.view.Window
import android.animation.ObjectAnimator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.HorizontalScrollView
import android.widget.ProgressBar
import android.widget.PopupMenu
import androidx.core.content.FileProvider
import androidx.core.app.ActivityCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.LocalDate
import java.time.LocalTime
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import com.nearnest.data.remote.ListingItem
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.nearnest.data.remote.PurchaseTransaction
import com.nearnest.data.remote.TransactionRepository
import com.nearnest.ui.profile.TransactionUi
import com.nearnest.data.remote.ApiUser
import com.nearnest.data.remote.AuthRepository
import com.nearnest.data.remote.ApiException
import com.nearnest.data.remote.ChatConversation
import com.nearnest.data.remote.ChatListingEnquiry
import com.nearnest.data.remote.ChatProductReply
import com.nearnest.data.remote.containsHistory
import com.nearnest.data.remote.ChatMessage
import com.nearnest.data.remote.ChatMessagePagination
import com.nearnest.data.remote.ChatPublicKey
import com.nearnest.data.remote.ChatAttachmentRequest
import com.nearnest.data.remote.PreparedChatMessage
import com.nearnest.data.remote.ChatRepository
import com.nearnest.data.remote.ChatProtocol
import com.nearnest.data.remote.DecryptedChatMessage
import com.nearnest.data.remote.MarketplaceEvent
import com.nearnest.data.remote.MarketplaceOffer
import com.nearnest.data.remote.MarketplaceOfferCreateRequest
import com.nearnest.data.remote.MarketplaceMoney
import com.nearnest.data.remote.ProductReservation
import com.nearnest.data.remote.PickupAppointment
import com.nearnest.data.remote.SharedPickupLocation
import com.nearnest.data.remote.ReservationExtension
import com.nearnest.data.remote.PrivatePickupPoint
import com.nearnest.data.remote.PickupSchedulingPolicy
import com.nearnest.data.remote.PickupLocationPolicy
import com.nearnest.ui.map.PickupLocationPicker
import com.nearnest.ui.map.PickupPoint
import com.nearnest.ui.map.PickupLocationViewer
import com.nearnest.notifications.HereBuyPush
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** End-to-end encrypted direct-message inbox and conversation view. */
class ChatScreen(
    private val activity: Activity,
    private val currentUser: ApiUser,
    private val onExploreMap: () -> Unit = {},
    private val onUnreadCountChanged: (Int) -> Unit = {},
    private val onChatPreviewPreferenceChanged: () -> Unit = {},
    private val repository: ChatRepository = ChatRepository(activity)
) {
    private val transactionRepository = TransactionRepository()
    private var transactions: List<PurchaseTransaction> = emptyList()
    private val transactionUi by lazy { TransactionUi(activity, currentUser.id,
        onChanged = { refreshMessages() }, openConversation = { openConversationFromNotification(it) }) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val accessToken get() = AuthRepository(activity).getAccessToken()
    private val safetyPreferences = activity.getSharedPreferences(SAFETY_PREFERENCES, Activity.MODE_PRIVATE)
    private val chatPreferences = activity.getSharedPreferences(CHAT_PREFERENCES, Activity.MODE_PRIVATE)
    private val outboxDirectory = File(activity.filesDir, "chat-outbox/${currentUser.id}").apply { mkdirs() }
    private val presenceSessionId = chatPreferences.getString("session:${currentUser.id}", null)
        ?: java.util.UUID.randomUUID().toString().also {
            chatPreferences.edit().putString("session:${currentUser.id}", it).commit()
        }

    private var root: LinearLayout? = null
    private var toolbar: LinearLayout? = null
    private var body: FrameLayout? = null
    private var messagesColumn: LinearLayout? = null
    private var messagesScroll: ChatTimelineScrollView? = null
    private var composer: LinearLayout? = null
    private var securityNotice: TextView? = null
    private var productReplyStrip: LinearLayout? = null
    private var activeProductReply: ChatProductReply? = null
    private var renderedProductReply: List<Any?>? = null
    private val draftProductReplies = mutableMapOf<String, ChatProductReply>()
    private val requestedProductPreviews = mutableSetOf<String>()
    private var attachmentPreviewStrip: HorizontalScrollView? = null
    private var attachmentPreviewRow: LinearLayout? = null
    private var offlineBanner: TextView? = null
    private var listingStrip: LinearLayout? = null
    private val listingCache = mutableMapOf<String, ListingItem>()
    private val thumbnailCache = mutableMapOf<String, android.graphics.Bitmap?>()
    private val latestPreviews = mutableMapOf<String, DecryptedChatMessage>()
    private val pendingMessages = mutableMapOf<String, MutableList<OptimisticChatMessage>>()
    private val selectedImages = mutableListOf<PendingImage>()
    private val draftImages = mutableMapOf<String, MutableList<PendingImage>>()
    private val imageBitmapCache = mutableMapOf<String, Bitmap>()
    private val loadingImageIds = mutableSetOf<String>()
    private val drafts = mutableMapOf<String, String>()
    private val notificationPreferences = activity.getSharedPreferences(CHAT_NOTIFICATION_PREFERENCES, Activity.MODE_PRIVATE)
    private var isSending = false
    private var messageInput: EditText? = null
    private var sendButton: ImageButton? = null
    private var attachmentButton: ImageButton? = null
    private var galleryButton: ImageButton? = null
    private var cameraButton: ImageButton? = null
    private var searchActive = false
    private var searchQuery = ""
    private var currentSearchInput: EditText? = null
    private var typingDebounceJob: Job? = null
    private var persistJob: Job? = null
    private var presenceHeartbeatJob: Job? = null
    private var lastTypingSentAt = 0L
    private var cameraOutputFile: File? = null
    private var typingAnimator: ObjectAnimator? = null
    private var onViewerImageLoaded: ((String, Bitmap) -> Unit)? = null
    private var suppressTypingChanges = false
    private var currentConversation: ChatConversation? = null
    private var conversations: List<ChatConversation> = emptyList()
    private var displayedMessages = mutableListOf<DecryptedChatMessage>()
    private var identity: com.nearnest.data.remote.ChatLocalIdentity? = null
    private var activeSafetyNumber: String? = null
    private var peerKeyChanged = false
    private var peerKeyCheckUnavailable = false
    private var peerKeyError: String? = null
    private var isVisible = false
    private var isResumed = false
    private var isRefreshing = false
    private var pollingJob: Job? = null
    private var selectedFilter = ConversationFilter.ALL
    private val messagePagination = ChatMessagePagination()
    private var messageRefreshJob: Job? = null
    private var earlierMessagesJob: Job? = null
    private var openingConversationJob: Job? = null
    private var cachedMessagesJob: Job? = null
    private var showingCachedMessages = false
    private var cachedRefreshFailed = false
    private var isLoadingEarlierMessages = false
    private var earlierMessagesFailed = false
    private var historyLoadArmed = false
    private var forceScrollToLatest = false
    private var peerKeysPending = false
    private var renderedHeaderState: List<Any?>? = null
    private var renderedAttachmentPreviews: List<Pair<String, Bitmap>>? = null
    private var timelineConversationId: String? = null
    private var timelineTailId: String? = null
    private var attachmentLoadsScheduled = false
    private var lastTimelineScrollAt = 0L
    private var timelineTouchVersion = 0
    private val timelineRows = mutableMapOf<String, RenderedTimelineRow>()
    private var marketplaceEvents: List<MarketplaceEvent> = emptyList()
    private var pickupAppointments: List<PickupAppointment> = emptyList()
    private var pickupLocations: List<SharedPickupLocation> = emptyList()
    private var pickupExtensions: List<ReservationExtension> = emptyList()
    private val decryptedPickupInstructions = mutableMapOf<String, String>()
    private val decryptedPickupLocations = mutableMapOf<String, PrivatePickupPointContent>()
    private var activePickupPicker: PickupLocationPicker? = null
    private var activePickupViewer: PickupLocationViewer? = null
    private var activePickupDialog: Dialog? = null
    private val marketplaceActionsInFlight = mutableSetOf<String>()
    private var activeOfferDialog: Dialog? = null

    init {
        restoreOutbox()
    }

    fun createView(): LinearLayout {
        val screen = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SURFACE)
        }
        root = screen
        toolbar = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), dp(8), dp(4), dp(8))
            setBackgroundColor(Color.WHITE)
        }
        listingStrip = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(14))
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
        }
        offlineBanner = label("Offline — messages will retry when you're back online", 12f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            setBackgroundColor(Color.rgb(105, 111, 108))
            visibility = if (isNetworkConnected()) View.GONE else View.VISIBLE
        }
        body = FrameLayout(activity).apply { background = ChatWallpaper() }
        messagesScroll = ChatTimelineScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            isSmoothScrollingEnabled = false
            clipToPadding = false
            setPadding(dp(12), dp(8), dp(12), dp(18))
            visibility = View.GONE
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    timelineTouchVersion++
                    historyLoadArmed = true
                }
                false
            }
        }
        messagesColumn = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        messagesScroll?.addView(messagesColumn, FrameLayout.LayoutParams(-1, -2))
        messagesScroll?.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            lastTimelineScrollAt = android.os.SystemClock.uptimeMillis()
            scheduleVisibleAttachmentLoads()
            if (historyLoadArmed && scrollY < oldScrollY && scrollY <= dp(600)) loadEarlierMessages()
        }
        messagesScroll?.addOnLayoutChangeListener { view, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val scroll = view as ChatTimelineScrollView
            val previousHeight = oldBottom - oldTop
            val height = bottom - top
            val content = scroll.getChildAt(0)
            if (currentConversation != null && content != null && previousHeight > 0 && height != previousHeight) {
                val previousEnd = content.height - previousHeight + scroll.paddingTop + scroll.paddingBottom
                if (previousEnd - scroll.scrollY <= dp(80)) {
                    val end = content.height - height + scroll.paddingTop + scroll.paddingBottom
                    scroll.scrollTo(0, end.coerceAtLeast(0))
                }
                scheduleVisibleAttachmentLoads()
            }
        }
        composer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(12))
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
        }
        attachmentPreviewRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        attachmentPreviewStrip = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = View.GONE
            addView(attachmentPreviewRow, FrameLayout.LayoutParams(-2, -2))
        }
        messageInput = EditText(activity).apply {
            hint = "Type a message…"
            textSize = 15f
            setTextColor(Color.rgb(34, 48, 43))
            setHintTextColor(MUTED)
            setPadding(dp(14), dp(9), dp(2), dp(9))
            background = null
            minHeight = dp(46)
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        sendButton = iconButton(ChatIcon.SEND, "Send message", Color.WHITE) { sendCurrentMessage() }.apply {
            setPadding(dp(13), dp(13), dp(11), dp(13))
            background = greenActionBackground()
        }
        messageInput?.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendCurrentMessage()
                true
            } else false
        }
        attachmentButton = iconButton(ChatIcon.PLUS, "Attachments and quick replies") {
            attachmentButton?.let(::showAttachmentOptions)
        }.apply {
            background = outlined(Color.rgb(247, 248, 249), dp(22), BORDER)
            setPadding(dp(9), dp(9), dp(9), dp(9))
        }
        val inputPill = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = outlined(Color.WHITE, dp(28), BORDER)
            setPadding(0, 0, dp(4), 0)
            addView(messageInput, LinearLayout.LayoutParams(0, -2, 1f))
        }
        galleryButton = iconButton(ChatIcon.PHOTO, "Choose photos from gallery") { openGallery() }
        cameraButton = iconButton(ChatIcon.CAMERA, "Take a photo") { openCamera() }
        inputPill.addView(galleryButton, LinearLayout.LayoutParams(dp(36), dp(44)))
        inputPill.addView(cameraButton, LinearLayout.LayoutParams(dp(36), dp(44)))
        composer?.addView(attachmentButton, LinearLayout.LayoutParams(dp(36), dp(36)))
        composer?.addView(inputPill, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        composer?.addView(sendButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        messageInput?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = onDraftChanged(s?.toString().orEmpty())
            override fun afterTextChanged(s: Editable?) = Unit
        })
        body?.addView(messagesScroll, FrameLayout.LayoutParams(-1, -1))
        screen.addView(toolbar, LinearLayout.LayoutParams(-1, dp(78)))
        screen.addView(offlineBanner, LinearLayout.LayoutParams(-1, dp(36)))
        screen.addView(listingStrip, LinearLayout.LayoutParams(-1, -2))
        securityNotice = label("", 13f, MUTED).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            visibility = View.GONE
            setOnClickListener {
                val conversation = currentConversation ?: return@setOnClickListener
                if (peerKeyChanged) showSafetyNumber(conversation) else refreshMessages()
            }
        }
        screen.addView(securityNotice, LinearLayout.LayoutParams(-1, -2))
        screen.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        screen.addView(attachmentPreviewStrip, LinearLayout.LayoutParams(-1, -2))
        productReplyStrip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), 0)
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
        }
        screen.addView(productReplyStrip, LinearLayout.LayoutParams(-1, -2))
        screen.addView(composer, LinearLayout.LayoutParams(-1, -2))
        renderCurrentScreen()
        return screen
    }

    fun setVisible(visible: Boolean) {
        isVisible = visible
        if (!visible) {
            HereBuyPush.setActiveConversation(activity, null)
            pollingJob?.cancel()
            pollingJob = null
            typingDebounceJob?.cancel()
            sendTyping(false)
            return
        }
        setPresence(true)
        startPresenceHeartbeat()
        updateActiveConversation()
        updatePolling()
        refreshInbox()
    }

    fun onResume() {
        isResumed = true
        if (identity == null) scope.launch {
            val token = accessToken ?: return@launch
            try {
                prepareEncryption(token)
                retryQueuedMessages()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("HereBuy", "Could not prepare encrypted outbox", error)
            }
        }
        activePickupPicker?.onResume()
        activePickupViewer?.onResume()
        setPresence(true)
        startPresenceHeartbeat()
        if (isVisible) {
            retryQueuedMessages()
        }
        updateActiveConversation()
        updatePolling()
        if (isVisible) refreshInbox()
    }

    fun onPause() {
        isResumed = false
        activePickupPicker?.onPause()
        activePickupViewer?.onPause()
        HereBuyPush.setActiveConversation(activity, null)
        pollingJob?.cancel()
        pollingJob = null
        typingDebounceJob?.cancel()
        sendTyping(false)
        presenceHeartbeatJob?.cancel()
        presenceHeartbeatJob = null
        setPresence(false)
    }

    fun onDestroy() {
        cachedMessagesJob?.cancel()
        openingConversationJob?.cancel()
        messageRefreshJob?.cancel()
        earlierMessagesJob?.cancel()
        transactionUi.dispose()
        activeOfferDialog?.dismiss()
        activeOfferDialog = null
        pollingJob?.cancel()
        pollingJob = null
        presenceHeartbeatJob?.cancel()
        typingDebounceJob?.cancel()
        sendTyping(false)
        setPresence(false)
        scope.coroutineContext[Job]?.cancel()
        root = null
    }

    /** Handles gallery and camera results without requesting broad media permissions. */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_GALLERY && requestCode != REQUEST_CAMERA) return
        if (resultCode != Activity.RESULT_OK) {
            cameraOutputFile?.delete()
            cameraOutputFile = null
            return
        }
        val uris = mutableListOf<Uri>()
        if (requestCode == REQUEST_CAMERA) {
            cameraOutputFile?.let { uris += Uri.fromFile(it) }
        } else {
            data?.clipData?.let { clip ->
                for (index in 0 until clip.itemCount) uris += clip.getItemAt(index).uri
            }
            data?.data?.let { if (uris.isEmpty()) uris += it }
        }
        cameraOutputFile = null
        val remaining = (MAX_ATTACHMENTS_PER_MESSAGE - selectedImages.size).coerceAtLeast(0)
        if (uris.size > remaining) Toast.makeText(activity, "Attach up to six images per message.", Toast.LENGTH_SHORT).show()
        uris.take(remaining).forEach(::prepareSelectedImage)
    }

    private fun showAttachmentOptions(anchor: View) {
        PopupMenu(activity, anchor).apply {
            menu.add("Choose from gallery").setOnMenuItemClickListener { openGallery(); true }
            menu.add("Take a photo").setOnMenuItemClickListener { openCamera(); true }
            currentConversation?.let { conversation ->
                val replies = menu.addSubMenu("Quick replies")
                quickReplies(conversation).forEach { reply ->
                    replies.add(reply).setOnMenuItemClickListener {
                        messageInput?.apply {
                            setText(reply)
                            setSelection(reply.length)
                            requestFocus()
                            (activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                                ?.showSoftInput(this, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                        }
                        true
                    }
                }
            }
            show()
        }
    }

    private fun openGallery() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { activity.startActivityForResult(intent, REQUEST_GALLERY) }
            .onFailure { Toast.makeText(activity, "No gallery app is available.", Toast.LENGTH_SHORT).show() }
    }

    private fun openCamera() {
        val folder = File(activity.cacheDir, "chat-camera").apply { mkdirs() }
        val file = File(folder, "${java.util.UUID.randomUUID()}.jpg")
        val uri = runCatching {
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        }.getOrElse {
            Toast.makeText(activity, "Could not open the camera.", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        if (intent.resolveActivity(activity.packageManager) == null) {
            Toast.makeText(activity, "No camera app is available.", Toast.LENGTH_SHORT).show()
            return
        }
        cameraOutputFile = file
        activity.startActivityForResult(intent, REQUEST_CAMERA)
    }

    private fun prepareSelectedImage(uri: Uri) {
        if (selectedImages.size >= MAX_ATTACHMENTS_PER_MESSAGE) return
        scope.launch {
            try {
                val image = withContext(Dispatchers.IO) { compressImage(uri) }
                selectedImages += image
                currentConversation?.let { conversation -> draftImages[conversation.id] = selectedImages.toMutableList() }
                renderAttachmentPreviews()
                renderConversation()
                schedulePersistOutbox()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Toast.makeText(activity, error.localizedMessage ?: "Could not read that image.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun compressImage(uri: Uri): PendingImage {
        val source = activity.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Could not open this image.")
        require(source.size <= 30 * 1024 * 1024) { "Choose an image smaller than 30 MB." }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(source, 0, source.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "This file is not a supported image." }
        var sample = 1
        while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(source, 0, source.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("This image could not be decoded.")
        var bitmap = decoded
        val maxDimension = 1440
        if (maxOf(bitmap.width, bitmap.height) > maxDimension) {
            val scale = maxDimension.toFloat() / maxOf(bitmap.width, bitmap.height)
            bitmap = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
            if (bitmap !== decoded) decoded.recycle()
        }
        var quality = 84
        var bytes: ByteArray
        while (true) {
            bytes = ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
                output.toByteArray()
            }
            if (bytes.size <= MAX_IMAGE_BYTES) break
            if (quality > 58) quality -= 8 else {
                val smaller = Bitmap.createScaledBitmap(bitmap, (bitmap.width * 0.78f).toInt().coerceAtLeast(1),
                    (bitmap.height * 0.78f).toInt().coerceAtLeast(1), true)
                if (bitmap !== decoded) bitmap.recycle()
                bitmap = smaller
                quality = 78
            }
        }
        val preview = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        if (bitmap !== decoded) bitmap.recycle()
        decoded.recycle()
        source.fill(0)
        return PendingImage(java.util.UUID.randomUUID().toString(), "image/jpeg", bytes, preview)
    }

    private fun onDraftChanged(value: String) {
        currentConversation?.let { conversation ->
            drafts[conversation.id] = value
            schedulePersistOutbox()
        }
        if (!suppressTypingChanges) updateTypingFromInput(value)
    }

    private fun isNetworkConnected(): Boolean {
        val manager = activity.getSystemService(ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork ?: return false
        return manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private fun updateOfflineBanner() {
        offlineBanner?.visibility = if (isNetworkConnected()) View.GONE else View.VISIBLE
    }

    private fun setPresence(active: Boolean) {
        val token = accessToken ?: return
        scope.launch {
            runCatching { repository.updatePresence(token, presenceSessionId, active) }
        }
    }

    private fun startPresenceHeartbeat() {
        if (presenceHeartbeatJob?.isActive == true || !isResumed) return
        presenceHeartbeatJob = scope.launch {
            while (isActive && isResumed) {
                delay(PRESENCE_HEARTBEAT_MS)
                if (isResumed) setPresence(true)
            }
        }
    }

    private fun updateTypingFromInput(value: String) {
        val conversation = currentConversation ?: return
        if (value.isBlank() || conversation.messagingBlocked) {
            typingDebounceJob?.cancel()
            typingDebounceJob = null
            if (lastTypingSentAt != 0L) sendTyping(false)
            lastTypingSentAt = 0L
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (typingDebounceJob?.isActive == true) return
        if (lastTypingSentAt == 0L || now - lastTypingSentAt >= 3_000L) {
            typingDebounceJob = scope.launch {
                delay(350)
                val stillTyping = currentConversation?.id == conversation.id && !messageInput?.text.isNullOrBlank()
                if (stillTyping) {
                    sendTyping(true)
                    lastTypingSentAt = android.os.SystemClock.elapsedRealtime()
                }
            }
        }
    }

    private fun sendTyping(typing: Boolean) {
        val token = accessToken ?: return
        val conversation = currentConversation ?: return
        scope.launch { runCatching { repository.setTyping(token, conversation.id, typing) } }
    }

    internal fun retryQueuedMessages() {
        updateOfflineBanner()
        if (!isResumed || !isNetworkConnected() || isSending) return
        val now = System.currentTimeMillis()
        val queued = pendingMessages.values.asSequence().mapNotNull { it.firstOrNull() }.firstOrNull {
            (it.delivery == DeliveryState.FAILED || it.delivery == DeliveryState.WAITING) && it.nextRetryAtMillis <= now
        } ?: return
        val conversation = conversations.firstOrNull { it.containsHistory(queued.conversationId) }
        if (conversation == null) {
            scope.launch {
                val token = accessToken ?: return@launch
                runCatching { conversations = repository.getConversations(token) }
                conversations.firstOrNull { it.containsHistory(queued.conversationId) }?.let { deliverPendingMessage(it.copy(id = queued.conversationId), queued) }
            }
        } else deliverPendingMessage(conversation.copy(id = queued.conversationId), queued)
    }

    internal suspend fun prepareEncryption(token: String) {
        identity = repository.ensureIdentity(token, currentUser.id)
    }

    private fun renderAttachmentPreviews() {
        val strip = attachmentPreviewStrip ?: return
        val row = attachmentPreviewRow ?: return
        strip.visibility = if (selectedImages.isEmpty()) View.GONE else View.VISIBLE
        val previewState = selectedImages.map { it.id to it.bitmap }
        if (renderedAttachmentPreviews == previewState) return
        renderedAttachmentPreviews = previewState
        row.removeAllViews()
        selectedImages.forEach { image ->
            val tile = FrameLayout(activity).apply { contentDescription = "Selected photo" }
            val picture = ImageView(activity).apply {
                setImageBitmap(image.bitmap)
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(Color.WHITE, dp(12))
                clipToOutline = true
            }
            tile.addView(picture, FrameLayout.LayoutParams(dp(64), dp(64)))
            val remove = TextView(activity).apply {
                text = "×"
                textSize = 15f
                gravity = Gravity.CENTER
                contentDescription = "Remove selected photo"
                setTextColor(Color.WHITE)
                background = rounded(Color.rgb(55, 62, 59), dp(16))
                setOnClickListener {
                    selectedImages.remove(image)
                    currentConversation?.let { conversation -> draftImages[conversation.id] = selectedImages.toMutableList() }
                    removeLocalImage(image)
                    renderAttachmentPreviews()
                    schedulePersistOutbox()
                }
            }
            tile.addView(remove, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.END))
            row.addView(tile, LinearLayout.LayoutParams(dp(68), dp(68)).apply { marginEnd = dp(6) })
        }
    }

    private fun schedulePersistOutbox() {
        persistJob?.cancel()
        persistJob = scope.launch {
            delay(250)
            persistOutbox()
        }
    }

    private suspend fun persistOutbox() = withContext(Dispatchers.IO) {
        fun storeImage(image: PendingImage): StoredChatImage {
            val encryptedImage = File(outboxDirectory, "image-${image.id}.enc")
            if (!encryptedImage.exists()) encryptedImage.writeBytes(repository.protectLocalBytes(currentUser.id, image.bytes))
            val requestFile = if (image.request == null) null else "request-${image.id}.enc"
            if (image.request != null && requestFile != null) {
                val json = Json.encodeToString(image.request!!).toByteArray(Charsets.UTF_8)
                File(outboxDirectory, requestFile).writeBytes(repository.protectLocalBytes(currentUser.id, json))
            } else File(outboxDirectory, "request-${image.id}.enc").delete()
            return StoredChatImage(image.id, image.mediaType, encryptedImage.name, image.uploaded, requestFile)
        }
        val pending = pendingMessages.values.flatten().map { item ->
            StoredPendingMessage(
                id = item.id, conversationId = item.conversationId, text = item.text, createdAt = item.createdAt,
                expectedSafetyNumber = item.expectedSafetyNumber, deliveryAttempt = item.deliveryAttempt,
                nextRetryAtMillis = item.nextRetryAtMillis, prepared = item.prepared,
                images = item.images.map(::storeImage), productReply = item.productReply
            )
        }
        val storedDrafts = (drafts.keys + draftImages.keys + draftProductReplies.keys).map { conversationId ->
            StoredChatDraft(conversationId, drafts[conversationId].orEmpty(), draftImages[conversationId].orEmpty().map(::storeImage),
                draftProductReplies[conversationId])
        }
        val json = Json.encodeToString(StoredChatOutbox(pending, storedDrafts)).toByteArray(Charsets.UTF_8)
        val encrypted = repository.protectLocalBytes(currentUser.id, json)
        val temporary = File(outboxDirectory, "state.tmp")
        temporary.writeBytes(encrypted)
        val target = File(outboxDirectory, "state.enc")
        if (!temporary.renameTo(target)) {
            target.delete()
            check(temporary.renameTo(target)) { "Could not save the chat outbox." }
        }
    }

    private fun restoreOutbox() {
        scope.launch(Dispatchers.IO) {
            val stateFile = File(outboxDirectory, "state.enc")
            val restored = runCatching {
                val plaintext = repository.unprotectLocalBytes(currentUser.id, stateFile.readBytes())
                Json.decodeFromString<StoredChatOutbox>(String(plaintext, Charsets.UTF_8))
            }.getOrNull() ?: return@launch
            fun restoreImage(stored: StoredChatImage): PendingImage? = runCatching {
                val bytes = repository.unprotectLocalBytes(currentUser.id, File(outboxDirectory, stored.fileName).readBytes())
                val request = stored.requestFileName?.let { name ->
                    val encoded = repository.unprotectLocalBytes(currentUser.id, File(outboxDirectory, name).readBytes())
                    Json.decodeFromString<ChatAttachmentRequest>(String(encoded, Charsets.UTF_8))
                }
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                PendingImage(stored.id, stored.mediaType, bytes, bitmap, request, stored.uploaded)
            }.getOrNull()
            val loadedPending = restored.pending.mapNotNull { item ->
                val images = item.images.mapNotNull(::restoreImage).toMutableList()
                OptimisticChatMessage(
                    id = item.id, conversationId = item.conversationId, text = item.text, createdAt = item.createdAt,
                    expectedSafetyNumber = item.expectedSafetyNumber,
                    delivery = if (item.expectedSafetyNumber == null) DeliveryState.WAITING else DeliveryState.FAILED,
                    prepared = item.prepared, images = images, deliveryAttempt = item.deliveryAttempt,
                    nextRetryAtMillis = item.nextRetryAtMillis, productReply = item.productReply
                )
            }
            val loadedDrafts = restored.drafts.associate { draft ->
                draft.conversationId to (draft.text to draft.images.mapNotNull(::restoreImage).toMutableList())
            }
            withContext(Dispatchers.Main) {
                loadedPending.forEach { pending -> pendingMessages.getOrPut(pending.conversationId) { mutableListOf() }.add(pending) }
                loadedDrafts.forEach { (id, draft) -> drafts[id] = draft.first; draftImages[id] = draft.second }
                restored.drafts.forEach { draft -> draft.productReply?.let { draftProductReplies.putIfAbsent(draft.conversationId, it) } }
                currentConversation?.id?.let { id ->
                    messageInput?.setText(drafts[id].orEmpty())
                    selectedImages.clear()
                    selectedImages.addAll(draftImages[id].orEmpty())
                    if (activeProductReply == null) activeProductReply = draftProductReplies[id]
                    renderProductReplyPreview()
                    renderAttachmentPreviews()
                }
                renderMessageBubbles()
                retryQueuedMessages()
            }
        }
    }

    private fun imageFile(image: PendingImage) = File(outboxDirectory, "image-${image.id}.enc")

    private fun removeLocalImage(image: PendingImage) {
        File(outboxDirectory, "image-${image.id}.enc").delete()
        File(outboxDirectory, "request-${image.id}.enc").delete()
        image.bitmap.recycle()
    }

    fun handleBackPressed(): Boolean {
        if (currentConversation == null) return false
        currentConversation?.let { conversation -> draftImages[conversation.id] = selectedImages.toMutableList() }
        typingDebounceJob?.cancel()
        sendTyping(false)
        lastTypingSentAt = 0L
        currentConversation = null
        activeProductReply = null
        openingConversationJob?.cancel()
        resetMessageHistory()
        HereBuyPush.setActiveConversation(activity, null)
        selectedImages.clear()
        renderAttachmentPreviews()
        renderCurrentScreen()
        refreshInbox()
        return true
    }

    fun startConversationWithUser(recipientId: String, listingId: String) {
        val token = accessToken ?: return
        scope.launch {
            try {
                identity = repository.ensureIdentity(token, currentUser.id)
                val conversation = repository.createConversation(token, recipientId, listingId)
                conversations = (listOf(conversation) + conversations).distinctBy { it.id }
                openConversation(conversation, productReplyFor(conversation, listingId))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Toast.makeText(activity, error.localizedMessage ?: "Could not start that chat.", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun openConversationFromNotification(conversationId: String) {
        val token = accessToken ?: return
        scope.launch {
            try {
                while (isRefreshing) delay(50)
                conversations = repository.getConversations(token)
                updateUnreadCount()
                val conversation = conversations.firstOrNull { it.containsHistory(conversationId) }
                    ?: throw IllegalStateException("This conversation is no longer available.")
                openConversation(conversation)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Toast.makeText(activity, error.localizedMessage ?: "Could not open that conversation.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refreshInbox() {
        if (!isVisible || isRefreshing || messageRefreshJob?.isActive == true) return
        val token = accessToken ?: run {
            renderStatus("Please sign in again to view your messages.")
            return
        }
        isRefreshing = true
        if (conversations.isEmpty() && currentConversation == null) renderStatus("Preparing encrypted chats…")
        scope.launch {
            var ready = false
            try {
                identity = repository.ensureIdentity(token, currentUser.id)
                conversations = repository.getConversations(token)
                updateUnreadCount()
                refreshLatestPreviews(token)
                if (currentConversation == null) {
                    renderConversationList()
                } else {
                    checkConversationKey(token, currentConversation!!)
                    renderConversation()
                }
                ready = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                renderStatus(error.localizedMessage ?: "Could not load chats. Please try again.")
            } finally {
                isRefreshing = false
                if (ready && currentConversation != null) refreshMessages(token)
            }
        }
    }

    private fun refreshMessages(token: String? = null) {
        val activeToken = token ?: accessToken ?: return
        val conversation = currentConversation ?: return
        if (isRefreshing || messageRefreshJob?.isActive == true) return
        cachedRefreshFailed = false
        var generation = messagePagination.generation
        val initialTouchVersion = timelineTouchVersion
        fun isCurrent() = currentConversation?.id == conversation.id && messagePagination.generation == generation
        messageRefreshJob = scope.launch {
            try {
                kotlinx.coroutines.coroutineScope {
                    // Message ciphertext can travel while metadata and trust checks are in flight.
                    val requestedAfter = messagePagination.newestMessageId
                    val pageRequest = async { repository.getMessages(activeToken, conversation.id, requestedAfter) }
                    val updated = repository.getConversation(activeToken, conversation.id)
                    if (!isCurrent()) return@coroutineScope
                    currentConversation = updated
                    updateConversationInInbox(updated)
                    val keyCheckWasUnavailable = peerKeyCheckUnavailable
                    if (identity == null) identity = repository.ensureIdentity(activeToken, currentUser.id)
                    checkConversationKey(activeToken, conversation)
                    if (!isCurrent()) return@coroutineScope
                    if (peerKeyChanged) displayedMessages = trustedHistoryMessages(displayedMessages, conversation).toMutableList()
                    renderConversation()
                    var historyReset = false
                    if (keyCheckWasUnavailable && !peerKeyCheckUnavailable && !peerKeyChanged && messagePagination.initialized) {
                        if (!showingCachedMessages) displayedMessages.clear()
                        messagePagination.reset()
                        historyReset = true
                        generation = messagePagination.generation
                        earlierMessagesJob?.cancel()
                        isLoadingEarlierMessages = false
                        earlierMessagesFailed = false
                        historyLoadArmed = false
                        forceScrollToLatest = true
                    }
                    val initialPage = !messagePagination.initialized
                    val page = if (historyReset && requestedAfter != null) {
                        pageRequest.cancel()
                        repository.getMessages(activeToken, conversation.id)
                    } else pageRequest.await()
                    val decrypted = repository.decryptMessages(activeToken, currentUser.id, updated, page.messages)
                    if (!isCurrent()) return@coroutineScope
                    val trustedMessages = trustedHistoryMessages(decrypted, conversation)
                    // A fresh latest page replaces the preview: an offline gap may be longer than one page.
                    if (initialPage) displayedMessages.clear()
                    showingCachedMessages = false
                    messagePagination.acceptNewerPage(page)
                    if (initialPage && timelineTouchVersion == initialTouchVersion) forceScrollToLatest = true
                    appendMessages(trustedMessages)
                    cacheCurrentMessages()
                    renderConversation()
                    if (page.messages.isNotEmpty()) {
                        trustedMessages.lastOrNull { it.message.senderId == conversation.peerId }?.let { item ->
                            repository.markDelivered(activeToken, conversation.id, item.message.id)
                        }
                        displayedMessages.lastOrNull { it.text != null && !it.verificationFailed && !it.untrustedIdentity }?.let {
                            repository.markRead(activeToken, conversation.id, it.message.id)
                            val afterRead = repository.getConversation(activeToken, conversation.id)
                            if (isCurrent()) {
                                currentConversation = afterRead
                                updateConversationInInbox(afterRead)
                                updateUnreadCount()
                            }
                        }
                    }
                    if (!isCurrent()) return@coroutineScope
                    marketplaceEvents = try {
                        repository.getMarketplaceEvents(activeToken, conversation.id)
                    } catch (error: ApiException) {
                        if (error.statusCode != 404) throw error
                        emptyList()
                    }
                    refreshPickupState(activeToken, conversation)
                    if (!isCurrent()) return@coroutineScope
                    if (initialPage && timelineTouchVersion == initialTouchVersion) forceScrollToLatest = true
                    renderConversation()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent()) {
                    cachedRefreshFailed = true
                    if (displayedMessages.isEmpty()) renderStatus(error.localizedMessage ?: "Could not load this conversation.")
                    else renderConversation()
                }
            }
        }
    }

    private fun updatePolling() {
        if (!isVisible || !isResumed || pollingJob?.isActive == true) return
        pollingJob = scope.launch {
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                updateOfflineBanner()
                if (currentConversation == null) refreshInbox() else refreshMessages()
                retryQueuedMessages()
            }
        }
    }

    private suspend fun refreshPickupState(token: String, conversation: ChatConversation) {
        val latestTransactions = transactionRepository.conversation(token, conversation.id)
        if (transactions != latestTransactions) transactionUi.refreshOpenViews()
        transactions = latestTransactions
        pickupAppointments = try {
            repository.getPickups(token, conversation.id)
        } catch (error: ApiException) {
            if (error.statusCode != 404) throw error
            emptyList()
        }
        pickupLocations = try {
            repository.getPickupLocations(token, conversation.id)
        } catch (error: ApiException) {
            if (error.statusCode != 404) throw error
            emptyList()
        }
        decryptedPickupInstructions.clear()
        pickupAppointments.forEach { item ->
            runCatching {
                repository.decryptStructuredPayload(
                    token, currentUser.id, conversation.copy(id = item.conversationId), item.payloadId, item.creatorId,
                    item.senderKeyVersion, item.recipientKeyVersion, item.ciphertextForSender,
                    item.ciphertextForRecipient, item.signature, item.createdAt
                )
            }.getOrNull()?.let { decryptedPickupInstructions[item.id] = it }
        }
        decryptedPickupLocations.clear()
        pickupLocations.filter { it.status == "CURRENT" && it.payloadId != null &&
            it.senderKeyVersion != null && it.recipientKeyVersion != null && it.ciphertextForSender != null &&
            it.ciphertextForRecipient != null && it.signature != null
        }.forEach { item ->
            runCatching {
                repository.decryptStructuredPayload(
                    token, currentUser.id, conversation.copy(id = item.conversationId), item.payloadId!!, item.sellerId,
                    item.senderKeyVersion!!, item.recipientKeyVersion!!, item.ciphertextForSender!!,
                    item.ciphertextForRecipient!!, item.signature!!, item.createdAt
                )
            }.getOrNull()?.let { text ->
                runCatching { Json.decodeFromString<PrivatePickupPointContent>(text) }
                    .getOrNull()?.let { decryptedPickupLocations[item.id] = it }
            }
        }
        pickupExtensions = buildList {
            pickupAppointments.distinctBy { it.reservationId }.forEach { appointment ->
                runCatching { repository.getExtensions(token, appointment.conversationId, appointment.reservationId) }
                    .getOrNull()?.let(::addAll)
            }
            marketplaceEvents.mapNotNull { it.reservation }.distinctBy { it.id }.forEach { reservation ->
                if (none { it.reservationId == reservation.id }) {
                    runCatching { repository.getExtensions(token, reservation.conversationId, reservation.id) }
                        .getOrNull()?.let(::addAll)
                }
            }
        }
    }

    private suspend fun refreshLatestPreviews(token: String) {
        val keyCache = mutableMapOf<String, Map<Int, ChatPublicKey>>()
        val presentIds = conversations.mapTo(mutableSetOf()) { it.id }
        latestPreviews.keys.retainAll(presentIds)
        conversations.forEach { conversation ->
            val latest = conversation.latestMessage ?: run {
                latestPreviews.remove(conversation.id)
                return@forEach
            }
            runCatching {
                repository.decryptMessages(token, currentUser.id, conversation, listOf(latest), keyCache).firstOrNull()
            }.getOrNull()?.let { latestPreviews[conversation.id] = it }
        }
    }

    private fun updateUnreadCount() {
        onUnreadCountChanged(conversations.sumOf { it.unreadCount })
    }

    private fun updateConversationInInbox(updated: ChatConversation) {
        conversations = conversations.map { if (it.id == updated.id) updated else it }
            .sortedByDescending { it.updatedAt }
        updateUnreadCount()
    }

    private fun updateActiveConversation() {
        val id = currentConversation?.id
        HereBuyPush.setActiveConversation(activity, if (isVisible && isResumed) id else null)
    }

    private fun renderCurrentScreen() {
        if (currentConversation == null) renderConversationList() else renderConversation()
    }

    private fun renderConversationList() {
        renderedHeaderState = null
        val bar = toolbar ?: return
        if (!searchActive || currentSearchInput == null) {
            bar.removeAllViews()
            if (searchActive) {
                val input = EditText(activity).apply {
                    hint = "Search people, listings, messages"
                    textSize = 15f
                    setTextColor(INK)
                    setHintTextColor(MUTED)
                    background = outlined(Color.WHITE, dp(22), BORDER)
                    setPadding(dp(12), 0, dp(12), 0)
                    setSingleLine(true)
                    imeOptions = EditorInfo.IME_ACTION_SEARCH
                    setText(searchQuery)
                }
                currentSearchInput = input
                input.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        searchQuery = s?.toString().orEmpty()
                        renderConversationList()
                    }
                    override fun afterTextChanged(s: Editable?) = Unit
                })
                bar.addView(input, LinearLayout.LayoutParams(0, dp(46), 1f))
                bar.addView(label("×", 28f, INK).apply {
                    gravity = Gravity.CENTER
                    contentDescription = if (searchQuery.isBlank()) "Close search" else "Clear search"
                    setOnClickListener {
                        if (searchQuery.isNotBlank()) input.setText("") else {
                            searchActive = false
                            currentSearchInput = null
                            renderConversationList()
                        }
                    }
                }, LinearLayout.LayoutParams(dp(42), dp(48)))
                input.requestFocus()
                input.setSelection(input.text.length)
            } else {
                currentSearchInput = null
                bar.addView(label("Messages", 23f, Color.rgb(28, 42, 35), bold = true),
                    LinearLayout.LayoutParams(0, -2, 1f))
                bar.addView(label("⌕", 27f, INK).apply {
                    gravity = Gravity.CENTER
                    contentDescription = "Search conversations"
                    setOnClickListener {
                        searchActive = true
                        renderConversationList()
                        currentSearchInput?.let { field ->
                            field.requestFocus()
                            (activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                                ?.showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                        }
                    }
                }, LinearLayout.LayoutParams(dp(42), dp(48)))
            }
            bar.addView(label("⋮", 28f, INK).apply {
                gravity = Gravity.CENTER
                contentDescription = "Message and privacy settings"
                setOnClickListener { showInboxOptions(this) }
            }, LinearLayout.LayoutParams(dp(40), dp(48)))
        }
        composer?.visibility = View.GONE
        productReplyStrip?.visibility = View.GONE
        securityNotice?.visibility = View.GONE
        listingStrip?.visibility = View.GONE
        attachmentPreviewStrip?.visibility = View.GONE
        messagesScroll?.visibility = View.GONE

        val container = body ?: return
        container.removeAllViews()
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            setPadding(dp(16), dp(12), dp(16), dp(20))
        }
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        list.addView(renderConversationFilters(), LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(12) })
        val filtered = filteredConversations()
        if (conversations.isEmpty()) {
            val empty = emptyInboxCard(
                "No messages yet",
                "Explore nearby items and enquire with a seller to start a private conversation.",
                showExploreButton = true
            )
            list.addView(empty, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        } else if (filtered.isEmpty()) {
            val searching = searchQuery.isNotBlank()
            val empty = emptyInboxCard(
                if (searching) "No results found" else "No ${selectedFilter.label.lowercase()} chats",
                if (searching) "Try a different name, listing, or message." else "Your conversations will appear here."
            )
            if (searching) empty.addView(actionChip("Clear search") {
                currentSearchInput?.setText("")
            }, LinearLayout.LayoutParams(-2, dp(42)).apply { topMargin = dp(12) })
            list.addView(empty,
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        } else {
            filtered.forEach { conversation ->
                val card = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(13), dp(14), dp(13))
                    background = rounded(Color.WHITE, dp(18))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { openConversation(conversation) }
                }
                val titleRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                titleRow.addView(avatarWithPresence(conversation.peerDisplayName, 46, conversation.peerOnline), LinearLayout.LayoutParams(dp(46), dp(46)))
                val titleDetails = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                titleDetails.addView(label(conversation.peerDisplayName, 16f, INK, bold = true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                titleDetails.addView(label(inboxPreview(conversation), 13f, MUTED).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
                titleRow.addView(titleDetails, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(11) })
                val time = conversation.latestMessage?.createdAt ?: conversation.updatedAt
                titleRow.addView(label(formatInboxTime(time), 11f, MUTED))
                if (conversation.unreadCount > 0) {
                    titleRow.addView(label(if (conversation.unreadCount > 99) "99+" else conversation.unreadCount.toString(), 11f, Color.WHITE, true).apply {
                        gravity = Gravity.CENTER
                        minWidth = dp(22)
                        setPadding(dp(5), dp(4), dp(5), dp(4))
                        background = rounded(GREEN, dp(18))
                    }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(7) })
                }
                card.addView(titleRow)
                if (conversation.listingId != null) {
                    val listingRow = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(11), 0, 0)
                    }
                    listingRow.addView(inboxThumbnail(conversation), LinearLayout.LayoutParams(dp(48), dp(48)))
                    val listingDetails = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                    listingDetails.addView(label(conversation.listingTitle ?: "Marketplace listing", 13f, INK, true).apply {
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    val price = conversation.listingPrice?.let { "₹" + java.text.NumberFormat.getNumberInstance(Locale("en", "IN")).format(it) }
                        ?: "Price unavailable"
                    listingDetails.addView(label(price, 12f, GREEN, true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
                    listingRow.addView(listingDetails, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
                    val role = if (conversation.buyerId == currentUser.id) "Buying" else if (conversation.sellerId == currentUser.id) "Selling" else ""
                    if (role.isNotEmpty()) listingRow.addView(label(role, 11f, MUTED))
                    card.addView(listingRow)
                }
                list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            }
        }
        scroll.addView(list, FrameLayout.LayoutParams(-1, -2))
        container.addView(scroll, FrameLayout.LayoutParams(-1, -1))
    }

    private fun renderConversationFilters(): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        listOf(ConversationFilter.ALL, ConversationFilter.BUYING, ConversationFilter.SELLING).forEach { filter ->
            val selected = selectedFilter == filter
            val chip = label(filter.label, 13f, if (selected) Color.WHITE else INK, selected).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), 0, dp(16), 0)
                background = rounded(if (selected) GREEN else Color.WHITE, dp(20))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    selectedFilter = filter
                    renderConversationList()
                }
            }
            addView(chip, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                if (filter != ConversationFilter.ALL) marginStart = dp(8)
            })
        }
    }

    private fun filteredConversations(): List<ChatConversation> = conversations.filter { conversation ->
        val matchesFilter = when (selectedFilter) {
            ConversationFilter.ALL -> true
            ConversationFilter.BUYING -> conversation.buyerId == currentUser.id || conversation.listingEnquiries.any { it.enquirerId == currentUser.id }
            ConversationFilter.SELLING -> conversation.sellerId == currentUser.id || conversation.listingEnquiries.any { it.enquirerId != currentUser.id }
        }
        val query = searchQuery.trim().lowercase(Locale.ROOT)
        matchesFilter && (query.isBlank() || listOfNotNull(
            conversation.peerDisplayName,
            conversation.peerUsername,
            conversation.listingTitle,
            latestPreviews[conversation.id]?.text,
            conversation.listingEnquiries.joinToString(" ") { it.listingTitle }
        ).any { it.lowercase(Locale.ROOT).contains(query) })
    }

    private fun emptyInboxCard(title: String, description: String, showExploreButton: Boolean = false): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(30), dp(24), dp(30))
            background = rounded(Color.WHITE, dp(18))
            addView(label(title, 19f, Color.rgb(35, 51, 42), bold = true))
            addView(label(description, 14f, MUTED).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            if (showExploreButton) {
                addView(actionChip("Explore map") { onExploreMap() },
                    LinearLayout.LayoutParams(-2, dp(44)).apply { topMargin = dp(16) })
            }
        }

    private fun inboxPreview(conversation: ChatConversation): String {
        if (conversation.peerTyping) return "Typing…"
        val latest = conversation.latestMessage ?: return "Start your enquiry"
        val decrypted = latestPreviews[conversation.id]
            ?: return if (conversation.unreadCount > 0) "New encrypted message" else "Encrypted message"
        val text = decrypted.text
        return when {
            decrypted.untrustedIdentity -> "Verify chat security to preview"
            decrypted.verificationFailed -> "Message could not be verified"
            text == null -> "Message cannot be decrypted on this device"
            text.isBlank() && decrypted.attachmentIds.isNotEmpty() -> "Photo"
            decrypted.attachmentIds.isNotEmpty() -> (if (latest.senderId == currentUser.id) "You: " else "") + "Photo · " + text.replace('\n', ' ')
            else -> (if (latest.senderId == currentUser.id) "You: " else "") + text.replace('\n', ' ')
        }
    }

    private fun formatInboxTime(value: String): String {
        val dateTime = messageTime(value) ?: return ""
        return when (dateTime.toLocalDate()) {
            java.time.LocalDate.now() -> dateTime.format(DateTimeFormatter.ofPattern("h:mm a"))
            java.time.LocalDate.now().minusDays(1) -> "Yesterday"
            else -> dateTime.format(DateTimeFormatter.ofPattern("d MMM"))
        }
    }

    private fun inboxThumbnail(conversation: ChatConversation): View {
        val id = conversation.listingId
        val existing = id?.let { thumbnailCache[it] }
        val image = android.widget.ImageView(activity).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = rounded(PALE_GREEN, dp(12))
            clipToOutline = true
            contentDescription = conversation.listingTitle ?: "Listing photo"
            existing?.let(::setImageBitmap)
        }
        if (id != null && !thumbnailCache.containsKey(id) && !conversation.listingThumbnail.isNullOrBlank()) {
            scope.launch {
                thumbnailCache[id] = decodeThumbnail(conversation.listingThumbnail)
                if (isVisible && currentConversation == null && root != null) renderConversationList()
            }
        }
        return image
    }

    private fun showInboxOptions(anchor: View) {
        val menu = android.widget.PopupMenu(activity, anchor)
        val showPreviews = notificationPreferences.getBoolean(SHOW_CHAT_PREVIEWS, false)
        menu.menu.add(if (showPreviews) "Hide names and item in notifications" else "Show names and item in notifications")
            .setOnMenuItemClickListener {
                notificationPreferences.edit().putBoolean(SHOW_CHAT_PREVIEWS, !showPreviews).apply()
                onChatPreviewPreferenceChanged()
                true
            }
        val hidden = chatPreferences.getBoolean("hide_presence:${currentUser.id}", false)
        menu.menu.add(if (hidden) "Show online and last-seen status" else "Hide online and last-seen status")
            .setOnMenuItemClickListener {
                val token = accessToken
                if (token != null) scope.launch {
                    try {
                        repository.setPresenceHidden(token, !hidden)
                        chatPreferences.edit().putBoolean("hide_presence:${currentUser.id}", !hidden).apply()
                    } catch (cancelled: CancellationException) { throw cancelled
                    } catch (error: Exception) {
                        Toast.makeText(activity, error.localizedMessage ?: "Could not update presence privacy.", Toast.LENGTH_LONG).show()
                    }
                }
                true
            }
        menu.show()
    }

    private fun openConversation(conversation: ChatConversation, productReply: ChatProductReply? = null) {
        val token = accessToken ?: return
        openingConversationJob?.cancel()
        resetMessageHistory()
        val generation = messagePagination.generation
        currentConversation?.let { old -> if (old.id != conversation.id) draftImages[old.id] = selectedImages.toMutableList() }
        currentConversation = conversation
        activeProductReply = productReply ?: draftProductReplies[conversation.id]
        activeProductReply?.let { draftProductReplies[conversation.id] = it }
        if (productReply != null) schedulePersistOutbox()
        marketplaceEvents = emptyList()
        transactions = emptyList()
        pickupAppointments = emptyList()
        pickupLocations = emptyList()
        pickupExtensions = emptyList()
        decryptedPickupInstructions.clear()
        decryptedPickupLocations.clear()
        typingDebounceJob?.cancel()
        lastTypingSentAt = 0L
        selectedImages.clear()
        selectedImages.addAll(draftImages[conversation.id].orEmpty())
        suppressTypingChanges = true
        messageInput?.setText(drafts[conversation.id].orEmpty())
        suppressTypingChanges = false
        renderAttachmentPreviews()
        activeSafetyNumber = null
        peerKeyChanged = false
        peerKeyCheckUnavailable = true
        peerKeysPending = false
        peerKeyError = null
        updateActiveConversation()
        renderConversation()
        cachedMessagesJob = scope.launch {
            val saved = repository.getCachedMessages(currentUser.id, conversation,
                safetyPreferences.getString(safetyPreferenceKey(conversation), null)) ?: return@launch
            if (currentConversation?.id != conversation.id || messagePagination.generation != generation ||
                messagePagination.initialized || peerKeyChanged || displayedMessages.isNotEmpty()) return@launch
            displayedMessages = saved.toMutableList()
            showingCachedMessages = saved.isNotEmpty()
            forceScrollToLatest = true
            renderConversation()
        }
        // Product details do not delay either cached history or the latest message request.
        scope.launch {
            conversation.listingId?.let { listingId ->
                try {
                    val listing = repository.getListing(token, listingId)
                    if (currentConversation?.id != conversation.id || messagePagination.generation != generation) return@launch
                    listingCache[listingId] = listing
                    loadThumbnail(listing)
                    renderConversation()
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (_: Exception) {
                    if (currentConversation?.id == conversation.id && messagePagination.generation == generation)
                        loadThumbnail(listingId, conversation.listingThumbnail)
                }
            }
        }
        openingConversationJob = scope.launch {
            try {
                identity = repository.ensureIdentity(token, currentUser.id)
                if (currentConversation?.id != conversation.id || messagePagination.generation != generation) return@launch
                while (isRefreshing) delay(50)
                if (currentConversation?.id != conversation.id || messagePagination.generation != generation) return@launch
                refreshMessages(token)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = error.localizedMessage ?: "Could not open this chat."
                cachedRefreshFailed = true
                Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                if (displayedMessages.isEmpty()) renderStatus(message) else renderConversation()
            }
        }
    }

    private fun renderConversation() {
        val conversation = currentConversation ?: return
        val bar = toolbar ?: return
        val headerState = listOf(conversation, peerKeyChanged, peerKeyCheckUnavailable, peerKeysPending,
            conversation.listingId?.let(listingCache::get), conversation.listingId?.let(thumbnailCache::get))
        if (renderedHeaderState != headerState || bar.childCount == 0) {
            renderedHeaderState = headerState
            bar.removeAllViews()
            bar.addView(iconButton(ChatIcon.BACK, "Back to messages") { handleBackPressed() }.apply {
                setPadding(dp(4), dp(12), dp(4), dp(12))
            },
                LinearLayout.LayoutParams(dp(32), dp(48)))
            bar.addView(avatarWithPresence(conversation.peerDisplayName, 48, conversation.peerOnline),
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) })
            val title = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            title.addView(label(conversation.peerUsername?.takeIf { it.isNotBlank() } ?: conversation.peerDisplayName, 17f, INK, true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val securityText = when {
                peerKeyChanged -> "Security key changed"
                peerKeysPending -> "Secure messaging"
                peerKeyCheckUnavailable -> "Checking chat security"
                else -> "End-to-end encrypted"
            }
            val securityColor = if (peerKeyChanged) Color.rgb(185, 65, 45) else GREEN
            title.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(activity).apply {
                    setImageDrawable(ChatIconDrawable(ChatIcon.LOCK, securityColor))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(10), dp(12)))
                addView(label(securityText, 11.5f, securityColor, true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    contentDescription = securityText
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
            typingAnimator?.cancel()
            typingAnimator = null
            val liveStatus = when {
                conversation.peerTyping -> "${conversation.peerDisplayName} is typing  • • •"
                conversation.peerOnline -> "Online"
                else -> formatLastSeen(conversation.peerLastSeenAt)
            }
            if (liveStatus.isNotBlank()) {
                val status = label(liveStatus, 12f, if (conversation.peerTyping) GREEN else INK).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                title.addView(status)
                if (conversation.peerTyping) {
                    typingAnimator = ObjectAnimator.ofFloat(status, View.ALPHA, 0.42f, 1f).apply {
                        duration = 700
                        repeatCount = ObjectAnimator.INFINITE
                        repeatMode = ObjectAnimator.REVERSE
                        start()
                    }
                }
            }
            bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
            listOf(ChatIcon.PHONE to "Voice calling unavailable", ChatIcon.VIDEO to "Video calling unavailable").forEach { (icon, description) ->
                bar.addView(iconButton(icon, description).apply {
                    isEnabled = false
                    alpha = 0.4f
                }, LinearLayout.LayoutParams(dp(36), dp(48)))
            }
            bar.addView(iconButton(ChatIcon.MORE, "Chat options").apply {
                setPadding(dp(4), dp(14), dp(4), dp(14))
                setOnClickListener {
                    android.widget.PopupMenu(activity, this).apply {
                        menu.add("Verify safety number").setOnMenuItemClickListener { showSafetyNumber(conversation); true }
                        menu.add(if (conversation.blockedByMe) "Unblock user" else "Block user").setOnMenuItemClickListener {
                            val token = accessToken
                            if (token != null) scope.launch {
                                try {
                                    val updated = repository.setBlocked(token, conversation.id, !conversation.blockedByMe)
                                    if (currentConversation?.id == conversation.id) { currentConversation = updated; renderConversation() }
                                } catch (cancelled: CancellationException) { throw cancelled
                                } catch (error: Exception) { Toast.makeText(activity, error.localizedMessage ?: "Could not update blocking.", Toast.LENGTH_LONG).show() }
                            }
                            true
                        }
                        menu.add("Back to messages").setOnMenuItemClickListener { handleBackPressed(); true }
                        show()
                    }
                }
            }, LinearLayout.LayoutParams(dp(28), dp(48)))
            renderListingCard(conversation)
        }
        messagesScroll?.visibility = View.VISIBLE
        composer?.visibility = View.VISIBLE
        renderProductReplyPreview()
        attachmentPreviewStrip?.visibility = if (selectedImages.isEmpty()) View.GONE else View.VISIBLE
        renderAttachmentPreviews()
        sendButton?.isEnabled = !isSending && !conversation.messagingBlocked
        securityNotice?.apply {
            text = when {
                peerKeyChanged -> "Security key changed. Tap here to verify the safety number before sending."
                showingCachedMessages -> when {
                    !isNetworkConnected() -> "Saved messages \u2022 Offline"
                    cachedRefreshFailed -> "Saved messages \u2022 Could not refresh. Tap to retry."
                    else -> "Saved messages \u2022 Updating conversation\u2026"
                }
                peerKeyCheckUnavailable && !peerKeysPending -> peerKeyError ?: "Checking chat security."
                else -> ""
            }
            visibility = if (text.isNotBlank()) View.VISIBLE else View.GONE
        }
        attachmentButton?.isEnabled = !conversation.messagingBlocked
        attachmentButton?.alpha = if (conversation.messagingBlocked) 0.4f else 1f
        listOf(galleryButton, cameraButton).forEach { button ->
            button?.isEnabled = !conversation.messagingBlocked
            button?.alpha = if (conversation.messagingBlocked) 0.4f else 1f
        }
        messageInput?.isEnabled = !conversation.messagingBlocked
        messageInput?.hint = if (conversation.messagingBlocked) "Messaging is blocked" else "Type a message\u2026"
        body?.let { container ->
            if (messagesScroll?.parent != container) {
                container.removeAllViews()
                messagesScroll?.let { container.addView(it, FrameLayout.LayoutParams(-1, -1)) }
            }
        }
        renderMessageBubbles()
    }

    private fun productReplyFor(conversation: ChatConversation, listingId: String): ChatProductReply {
        val enquiry = conversation.listingEnquiries.lastOrNull { it.listingId == listingId }
        val listing = listingCache[listingId]
        val isCurrentListing = conversation.listingId == listingId
        val exponent = listing?.currencyExponent ?: conversation.listingCurrencyExponent.takeIf { isCurrentListing } ?: 2
        return ChatProductReply(
            listingId = listingId,
            title = enquiry?.listingTitle ?: listing?.title ?: conversation.listingTitle.takeIf { isCurrentListing } ?: "Product",
            enquiryId = enquiry?.id,
            priceMinorUnits = MarketplaceMoney.resolveMinorUnits(
                listing?.priceMinorUnits ?: conversation.listingPriceMinorUnits.takeIf { isCurrentListing },
                listing?.price ?: conversation.listingPrice.takeIf { isCurrentListing }, exponent
            ),
            currencyCode = listing?.currencyCode ?: conversation.listingCurrencyCode.takeIf { isCurrentListing } ?: "INR",
            currencyExponent = exponent
        )
    }

    private fun selectProductReply(reply: ChatProductReply?) {
        val conversation = currentConversation ?: return
        activeProductReply = reply
        if (reply == null) draftProductReplies.remove(conversation.id) else draftProductReplies[conversation.id] = reply
        renderProductReplyPreview()
        schedulePersistOutbox()
        if (reply != null) messageInput?.requestFocus()
    }

    private fun renderProductReplyPreview() {
        val strip = productReplyStrip ?: return
        val reply = activeProductReply
        strip.visibility = if (currentConversation != null && reply != null) View.VISIBLE else View.GONE
        if (reply == null) {
            renderedProductReply = null
            strip.removeAllViews()
            return
        }
        val state = listOf(reply, thumbnailCache[reply.listingId], listingCache[reply.listingId])
        if (state == renderedProductReply) return
        renderedProductReply = state
        strip.removeAllViews()
        strip.addView(productQuoteView(reply) { scrollToProductEnquiry(reply) }, LinearLayout.LayoutParams(0, -2, 1f))
        strip.addView(label("\u00d7", 24f, MUTED).apply {
            gravity = Gravity.CENTER
            contentDescription = "Cancel product reply"
            setOnClickListener { selectProductReply(null) }
        }, LinearLayout.LayoutParams(dp(44), dp(52)))
    }

    private fun productQuoteView(reply: ChatProductReply, onClick: (() -> Unit)? = null): View {
        requestProductPreview(reply.listingId)
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.rgb(242, 250, 242), Color.rgb(225, 241, 227))).apply { cornerRadius = dp(10).toFloat() }
            setPadding(dp(1), dp(8), dp(10), dp(8))
            contentDescription = "Reply about ${reply.title}"
            if (onClick != null) setOnClickListener { onClick() }
        }
        container.addView(View(activity).apply { background = rounded(GREEN, dp(2)) },
            LinearLayout.LayoutParams(dp(3), dp(46)))
        container.addView(productThumbnail(reply.listingId, reply.title, 48),
            LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(10) })
        val details = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        details.addView(label("Product enquiry", 12f, GREEN, true))
        details.addView(label(reply.title, 15f, INK, true).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        reply.priceMinorUnits?.let { price ->
            details.addView(label(MarketplaceMoney.formatMinor(price, reply.currencyCode, reply.currencyExponent), 13f, MUTED),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        }
        container.addView(details, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
        return container
    }

    private fun productThumbnail(listingId: String, title: String, size: Int): View = ImageView(activity).apply {
        val bitmap = thumbnailCache[listingId]
        if (bitmap != null) {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.CENTER_CROP
        } else {
            setImageDrawable(ChatIconDrawable(ChatIcon.PHOTO, GREEN))
            setPadding(dp(size / 4), dp(size / 4), dp(size / 4), dp(size / 4))
        }
        background = rounded(Color.rgb(234, 246, 230), dp(10))
        clipToOutline = true
        contentDescription = title
    }

    private fun renderProductEnquiry(enquiry: ChatListingEnquiry): View {
        val conversation = currentConversation ?: return View(activity)
        val reply = productReplyFor(conversation, enquiry.listingId).copy(enquiryId = enquiry.id, title = enquiry.listingTitle)
        val own = enquiry.enquirerId == currentUser.id
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), dp(10), dp(11), dp(11))
            background = messageBubbleBackground(false)
            elevation = dp(1).toFloat()
            setOnClickListener { selectProductReply(reply) }
        }
        card.addView(label(if (own) "You enquired about:" else "${conversation.peerUsername ?: conversation.peerDisplayName} enquired about:", 11.5f, MUTED, true))
        card.addView(productQuoteView(reply) { selectProductReply(reply) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        card.addView(label("Tap to reply about this product", 12f, GREEN, true),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(9) })
        return LinearLayout(activity).apply {
            gravity = if (own) Gravity.END else Gravity.START
            addView(card, LinearLayout.LayoutParams(minOf(dp(304), activity.resources.displayMetrics.widthPixels - dp(36)), -2))
        }
    }

    private fun scrollToProductEnquiry(reply: ChatProductReply) {
        val conversation = currentConversation ?: return
        val enquiry = conversation.listingEnquiries.firstOrNull { it.id == reply.enquiryId && it.listingId == reply.listingId }
            ?: conversation.listingEnquiries.firstOrNull { it.listingId == reply.listingId } ?: return
        val target = timelineRows["item:${enquiry.id}"]?.view ?: return
        messagesScroll?.stopFollowingLatest()
        messagesScroll?.smoothScrollTo(0, (target.top - dp(8)).coerceAtLeast(0))
    }

    private fun requestProductPreview(listingId: String) {
        if (thumbnailCache.containsKey(listingId) || !requestedProductPreviews.add(listingId)) return
        val token = accessToken ?: return
        scope.launch {
            try {
                val listing = listingCache[listingId] ?: repository.getListing(token, listingId).also { listingCache[listingId] = it }
                loadThumbnail(listing)
                if (currentConversation != null) {
                    renderProductReplyPreview()
                    renderMessageBubbles()
                }
            } catch (cancelled: CancellationException) {
                requestedProductPreviews.remove(listingId)
                throw cancelled
            } catch (_: Exception) {
                // The encrypted title snapshot stays usable when a product is removed.
            }
        }
    }

    private fun renderListingCard(conversation: ChatConversation) {
        val strip = listingStrip ?: return
        strip.removeAllViews()
        val listingId = conversation.listingId
        strip.visibility = if (listingId == null) View.GONE else View.VISIBLE
        if (listingId == null) return
        val listing = listingCache[listingId]
        if (!thumbnailCache.containsKey(listingId)) {
            scope.launch {
                loadThumbnail(listingId, listing?.photoUrls?.firstOrNull() ?: conversation.listingThumbnail)
                if (currentConversation?.listingId == listingId) renderListingCard(currentConversation ?: conversation)
            }
        }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = outlined(Color.rgb(251, 254, 251), dp(16), Color.rgb(195, 222, 199))
            elevation = dp(1).toFloat()
        }
        val summary = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        summary.addView(productThumbnail(listingId, conversation.listingTitle ?: listing?.title ?: "Listing photo", 56),
            LinearLayout.LayoutParams(dp(56), dp(56)))
        val info = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        info.addView(label(conversation.listingTitle ?: listing?.title ?: "Listing", 15f, INK, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val currency = conversation.listingCurrencyCode ?: listing?.currencyCode ?: "INR"
        val exponent = conversation.listingCurrencyExponent ?: listing?.currencyExponent ?: 2
        val minorPrice = MarketplaceMoney.resolveMinorUnits(
            conversation.listingPriceMinorUnits ?: listing?.priceMinorUnits,
            conversation.listingPrice ?: listing?.price,
            exponent
        ) ?: 0L
        val unit = conversation.listingQuantityUnit ?: listing?.quantityUnit ?: "piece"
        val available = conversation.listingAvailableQuantity ?: listing?.availableQuantity ?: "0"
        val status = conversation.listingStatus ?: listing?.status ?: "unavailable"
        val availability = when (status.lowercase()) {
            "reserved" -> "Reserved"
            "unavailable" -> "Currently unavailable"
            "sold" -> "Sold"
            else -> "${MarketplaceMoney.formatQuantity(available, unit)} available"
        }
        info.addView(label("${MarketplaceMoney.formatMinor(minorPrice, currency, exponent)}/$unit", 12.5f, GREEN, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
        info.addView(label(availability, 11.5f, MUTED).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        summary.addView(info, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(9) })
        val actions = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END }
        if (status.lowercase() == "available") {
            actions.addView(actionChip("Offer") { showOfferSheet() }.apply {
                textSize = 12f
                setPadding(dp(12), 0, dp(12), 0)
                background = outlined(Color.WHITE, dp(22), GREEN)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }, LinearLayout.LayoutParams(dp(58), dp(34)))
        }
        actions.addView(actionChip("View Listing") { showListing(conversation) }.apply {
            textSize = 12f
            setPadding(dp(10), 0, dp(10), 0)
            setTextColor(Color.WHITE)
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.rgb(9, 137, 40), Color.rgb(0, 100, 26))).apply { cornerRadius = dp(22).toFloat() }
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(dp(90), dp(34)).apply { marginStart = dp(7) })
        val stackActions = activity.resources.configuration.screenWidthDp < 360 || activity.resources.configuration.fontScale > 1.2f
        if (!stackActions) summary.addView(actions, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        card.addView(summary, LinearLayout.LayoutParams(-1, -2))
        if (stackActions) card.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        strip.addView(card, LinearLayout.LayoutParams(-1, -2))
    }

    private fun quickReplies(conversation: ChatConversation): List<String> =
        if (conversation.buyerId == currentUser.id) listOf(
            "Is this still available?", "Is the price negotiable?", "Can I see more photos?", "What quantity is available?"
        ) else listOf(
            "Yes, it is available.", "The price is fixed.", "How much do you need?", "Only limited stock is available."
        )

    private fun renderMarketplaceEvent(event: MarketplaceEvent): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = outlined(Color.WHITE, dp(18), Color.rgb(191, 220, 198))
            elevation = dp(1).toFloat()
        }
        fun addLine(value: String, size: Float = 13f, color: Int = INK, bold: Boolean = false) {
            card.addView(label(value, size, color, bold), LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(4)
            })
        }
        val offer = event.offer
        if (offer != null) {
            val statusLabel = when (offer.status) {
                "PENDING" -> "Pending response"
                "ACCEPTED" -> "Accepted"
                "DECLINED" -> "Declined"
                "WITHDRAWN" -> "Withdrawn"
                "COUNTERED" -> "Countered"
                "EXPIRED" -> "Expired"
                else -> offer.status.lowercase().replaceFirstChar { it.uppercase() }
            }
            addLine("PRICE OFFER  ·  $statusLabel", 11f, if (offer.status == "ACCEPTED") GREEN else MUTED, true)
            addLine(offer.listingTitleSnapshot, 16f, INK, true)
            addLine("${MarketplaceMoney.formatQuantity(offer.quantity, offer.quantityUnit)} requested")
            addLine("Listing price: ${MarketplaceMoney.formatMinor(offer.originalUnitPriceMinor, offer.currencyCode, offer.currencyExponent)}/${offer.quantityUnit}")
            addLine("Original total: ${MarketplaceMoney.formatMinor(offer.originalTotalMinor, offer.currencyCode, offer.currencyExponent)}")
            addLine("Proposed total: ${MarketplaceMoney.formatMinor(offer.proposedTotalMinor, offer.currencyCode, offer.currencyExponent)}", 15f, GREEN, true)
            val previous = offer.predecessorId?.let { id -> marketplaceEvents.firstNotNullOfOrNull { it.offer?.takeIf { item -> item.id == id } } }
            previous?.let {
                addLine("Previous offer: ${MarketplaceMoney.formatMinor(it.proposedTotalMinor, it.currencyCode, it.currencyExponent)}", 12f, MUTED)
            }
            addLine("From ${offer.creatorDisplayName}  ·  ${formatEventDate(offer.createdAt)}", 11f, MUTED)
            if (offer.status == "PENDING") addLine("Expires ${formatEventDate(offer.expiresAt)}", 11f, MUTED)
            val actionKey = "offer:${offer.id}"
            if (offer.status == "PENDING" && isTimestampFuture(offer.expiresAt)) {
                val actions = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                if (offer.recipientId == currentUser.id) {
                    actions.addView(marketplaceActionButton("Accept", actionKey, !marketplaceActionsInFlight.contains(actionKey)) {
                        runMarketplaceAction(actionKey) { token, id -> repository.acceptOffer(token, id, offer.id, stableActionKey(offer.id, "accept")) }
                    }, LinearLayout.LayoutParams(0, dp(44), 1f))
                    actions.addView(marketplaceActionButton("Counter", actionKey, !marketplaceActionsInFlight.contains(actionKey)) {
                        showOfferSheet(offer)
                    }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(6) })
                    actions.addView(marketplaceActionButton("Decline", actionKey, !marketplaceActionsInFlight.contains(actionKey)) {
                        runMarketplaceAction(actionKey) { token, id -> repository.declineOffer(token, id, offer.id, stableActionKey(offer.id, "decline")) }
                    }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(6) })
                } else if (offer.creatorId == currentUser.id) {
                    actions.addView(marketplaceActionButton("Withdraw offer", actionKey, !marketplaceActionsInFlight.contains(actionKey)) {
                        runMarketplaceAction(actionKey) { token, id -> repository.withdrawOffer(token, id, offer.id, stableActionKey(offer.id, "withdraw")) }
                    }, LinearLayout.LayoutParams(-1, dp(44)))
                }
                if (actions.childCount > 0) card.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            }
        } else {
            val reservation = event.reservation ?: return card
            val statusLabel = when (reservation.status) {
                "ACTIVE" -> "Reserved"
                "FULFILLED" -> "Reservation fulfilled"
                "CANCELLED" -> "Reservation cancelled"
                "EXPIRED" -> "Reservation expired"
                else -> reservation.status.lowercase().replaceFirstChar { it.uppercase() }
            }
            addLine("${if (reservation.status == "ACTIVE") "✓ " else ""}RESERVATION  ·  $statusLabel",
                11f, if (reservation.status == "ACTIVE") GREEN else MUTED, true)
            addLine(reservation.listingTitleSnapshot, 16f, INK, true)
            addLine("${MarketplaceMoney.formatQuantity(reservation.quantity, reservation.quantityUnit)} reserved")
            addLine("Agreed total: ${MarketplaceMoney.formatMinor(reservation.agreedTotalMinor, reservation.currencyCode, reservation.currencyExponent)}", 15f, GREEN, true)
            if (reservation.status == "ACTIVE") addLine("Expires ${formatEventDate(reservation.expiresAt)}", 11f, MUTED)
            if (reservation.status == "CANCELLED") addLine("Cancelled ${formatEventDate(reservation.cancelledAt)}", 11f, MUTED)
            if (reservation.status == "ACTIVE") {
                val actionKey = "reservation:${reservation.id}"
                val confirmedPickup = pickupAppointments.firstOrNull {
                    it.reservationId == reservation.id && it.status == "CONFIRMED"
                }
                card.addView(marketplaceActionButton(
                    if (confirmedPickup == null) "Schedule pickup" else "Request reschedule",
                    "pickup-schedule:${reservation.id}", true
                ) { showPickupScheduleSheet(reservation, confirmedPickup?.id) },
                    LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
                if (reservation.sellerId == currentUser.id) {
                    val currentLocation = pickupLocations.firstOrNull {
                        it.reservationId == reservation.id && it.status == "CURRENT"
                    }
                    card.addView(marketplaceActionButton(
                        if (currentLocation == null) "Share pickup location" else "Update pickup location",
                        "pickup-location:${reservation.id}", true
                    ) { showPickupLocationOptions(reservation) },
                        LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })
                }
                val extension = pickupExtensions.lastOrNull { it.reservationId == reservation.id && it.status == "PENDING" }
                extension?.let {
                    addLine("Reservation extension requested until ${formatEventDate(it.requestedExpiresAt)}", 12f, MUTED, true)
                    if (it.sellerId == currentUser.id) {
                        val extensionActions = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                        extensionActions.addView(marketplaceActionButton("Approve extension", "extension:${it.id}", true) {
                            runMarketplaceAction("extension:${it.id}") { token, id ->
                                repository.respondExtension(token, id, it.id, true, stableActionKey(it.id, "approve"))
                            }
                        }, LinearLayout.LayoutParams(0, dp(42), 1f))
                        extensionActions.addView(marketplaceActionButton("Decline", "extension:${it.id}", true) {
                            runMarketplaceAction("extension:${it.id}") { token, id ->
                                repository.respondExtension(token, id, it.id, false, stableActionKey(it.id, "decline"))
                            }
                        }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(6) })
                        card.addView(extensionActions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
                    } else addLine("Waiting for seller approval", 12f, MUTED)
                }
                if (transactions.none { it.reservationId == reservation.id }) card.addView(marketplaceActionButton(
                    if (marketplaceActionsInFlight.contains(actionKey)) "Cancelling…" else "Cancel reservation",
                    actionKey, !marketplaceActionsInFlight.contains(actionKey)
                ) {
                    val transaction = transactions.firstOrNull { it.reservationId == reservation.id }
                    if (transaction != null) transactionUi.details(transaction.id)
                    else AlertDialog.Builder(activity).setTitle("Cancel reservation?")
                        .setMessage("This releases the reserved stock and cancels the pickup.")
                        .setNegativeButton("Keep reservation", null).setPositiveButton("Cancel reservation") { _, _ ->
                            runMarketplaceAction(actionKey) { token, id ->
                                repository.cancelReservation(token, id, reservation.id, stableActionKey(reservation.id, "cancel"))
                            }
                        }.show()
                }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
            }
        }
        return card
    }

    private fun renderPickupAppointment(item: PickupAppointment): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = outlined(Color.WHITE, dp(18), Color.rgb(191, 220, 198))
            elevation = dp(1).toFloat()
        }
        fun addLine(value: String, size: Float = 13f, color: Int = INK, bold: Boolean = false) {
            card.addView(label(value, size, color, bold), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        val state = item.status.lowercase().replaceFirstChar { it.uppercase() }
        addLine("PICKUP  ·  $state", 11f, if (item.status == "CONFIRMED") GREEN else MUTED, true)
        addLine(item.listingTitleSnapshot, 16f, INK, true)
        addLine("${MarketplaceMoney.formatQuantity(item.quantity, item.quantityUnit)} reserved · ${MarketplaceMoney.formatMinor(item.agreedTotalMinor, item.currencyCode, item.currencyExponent)}")
        addLine(formatEventDate(item.scheduledAt), 15f, INK, true)
        addLine("Proposed by ${item.creatorDisplayName}", 12f, MUTED)
        decryptedPickupInstructions[item.id]?.takeIf { it.isNotBlank() }?.let { addLine("Instructions: $it", 12f, MUTED) }
        if (item.status == "PENDING" && item.recipientId == currentUser.id) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(marketplaceActionButton("Confirm", "pickup:${item.id}", true) {
                runMarketplaceAction("pickup:${item.id}") { token, id ->
                    repository.pickupAction(token, id, item.id, "confirm", stableActionKey(item.id, "confirm"))
                }
            }, LinearLayout.LayoutParams(0, dp(42), 1f))
            row.addView(marketplaceActionButton("Reschedule", "pickup:${item.id}", true) {
                reschedulePendingPickup(item)
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(5) })
            row.addView(marketplaceActionButton("Decline", "pickup:${item.id}", true) {
                runMarketplaceAction("pickup:${item.id}") { token, id ->
                    repository.pickupAction(token, id, item.id, "decline", stableActionKey(item.id, "decline"))
                }
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(5) })
            card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        } else if (item.status == "PENDING" && item.creatorId == currentUser.id) {
            card.addView(marketplaceActionButton("Withdraw proposal", "pickup:${item.id}", true) {
                runMarketplaceAction("pickup:${item.id}") { token, id ->
                    repository.pickupAction(token, id, item.id, "withdraw", stableActionKey(item.id, "withdraw"))
                }
            }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })
        } else if (item.status == "CONFIRMED") {
            addLine("Confirmed by both participants. Pickup does not complete the transaction.", 12f, MUTED)
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(marketplaceActionButton("Request reschedule", "pickup:${item.id}", true) {
                val reservation = marketplaceEvents.firstNotNullOfOrNull { it.reservation?.takeIf { value -> value.id == item.reservationId } }
                if (reservation != null) showPickupScheduleSheet(reservation, item.id)
            }, LinearLayout.LayoutParams(0, dp(42), 1f))
            row.addView(marketplaceActionButton("Cancel pickup", "pickup:${item.id}", true) {
                AlertDialog.Builder(activity).setTitle("Cancel pickup appointment?")
                    .setMessage("This cancels the appointment only. The product reservation stays active.")
                    .setNegativeButton("Keep pickup", null)
                    .setPositiveButton("Cancel pickup") { _, _ ->
                        runMarketplaceAction("pickup:${item.id}") { token, id ->
                            repository.pickupAction(token, id, item.id, "cancel", stableActionKey(item.id, "cancel"))
                        }
                    }.show()
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(6) })
            card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            pickupLocations.firstOrNull { it.reservationId == item.reservationId && it.status == "CURRENT" }
                ?.let { location ->
                    card.addView(marketplaceActionButton("View pickup location", "pickup-view:${location.id}", true) {
                        decryptedPickupLocations[location.id]?.let(::openPickupMap)
                            ?: Toast.makeText(activity, "Verify chat security to open this location.", Toast.LENGTH_LONG).show()
                    }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(6) })
                }
        }
        return card
    }

    private fun renderPickupLocation(item: SharedPickupLocation): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = outlined(Color.WHITE, dp(18), Color.rgb(191, 220, 198))
            elevation = dp(1).toFloat()
        }
        fun addLine(value: String, size: Float = 13f, color: Int = INK, bold: Boolean = false) {
            card.addView(label(value, size, color, bold), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        addLine("PICKUP LOCATION  ·  ${item.status.lowercase().replaceFirstChar { it.uppercase() }} · v${item.version}",
            11f, if (item.status == "CURRENT") GREEN else MUTED, true)
        val details = decryptedPickupLocations[item.id]
        if (details != null && item.status == "CURRENT") {
            card.addView(MiniMapPreview(), LinearLayout.LayoutParams(-1, dp(94)).apply { topMargin = dp(8) })
            addLine(details.title.ifBlank { "Pickup point" }, 15f, INK, true)
            details.address.takeIf { it.isNotBlank() }?.let { addLine(it, 12f, MUTED) }
            details.instructions.takeIf { it.isNotBlank() }?.let { addLine("Instructions: $it", 12f, MUTED) }
            addLine("Shared ${formatEventDate(item.createdAt)} · privately in this chat", 11f, MUTED)
            val actions = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(marketplaceActionButton("View map", "pickup-location:${item.id}", true) {
                openPickupMap(details)
            }, LinearLayout.LayoutParams(0, dp(42), 1f))
            actions.addView(marketplaceActionButton("Get directions", "pickup-location:${item.id}", true) {
                startExternalDirections(details)
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(6) })
            card.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            if (item.sellerId == currentUser.id) card.addView(marketplaceActionButton("Revoke location access", "pickup-location:${item.id}", true) {
                AlertDialog.Builder(activity).setTitle("Revoke this pickup location?")
                    .setMessage("NearNest will stop returning this encrypted location. The buyer may already have viewed, saved, or copied it.")
                    .setNegativeButton("Keep shared", null)
                    .setPositiveButton("Revoke") { _, _ ->
                        runMarketplaceAction("pickup-location:${item.id}") { token, id ->
                            repository.revokePickupLocation(token, id, item.id, stableActionKey(item.id, "revoke"))
                        }
                    }.show()
            }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(5) })
        } else {
            addLine(if (item.status == "REVOKED") "The seller revoked this location. Previously viewed copies cannot be erased." else "This location version has been replaced.", 12f, MUTED)
            addLine("Shared ${formatEventDate(item.createdAt)}", 11f, MUTED)
        }
        return card
    }

    private fun reschedulePendingPickup(item: PickupAppointment) {
        val conversation = currentConversation ?: return
        val reservation = marketplaceEvents.firstNotNullOfOrNull { it.reservation?.takeIf { value -> value.id == item.reservationId } }
        if (reservation == null) {
            Toast.makeText(activity, "Reservation details are unavailable. Refresh and try again.", Toast.LENGTH_LONG).show()
            return
        }
        runMarketplaceAction("pickup:${item.id}") { token, id ->
            repository.pickupAction(token, id, item.id, "decline", stableActionKey(item.id, "reschedule-decline"))
            val confirmed = pickupAppointments.firstOrNull { it.reservationId == item.reservationId && it.status == "CONFIRMED" }
            showPickupScheduleSheet(reservation, confirmed?.id)
        }
    }

    private fun showPickupScheduleSheet(reservation: ProductReservation, rescheduleOfId: String?) {
        val conversation = currentConversation?.copy(id = reservation.conversationId) ?: return
        if (reservation.status != "ACTIVE") {
            Toast.makeText(activity, "Pickup scheduling requires an active reservation.", Toast.LENGTH_LONG).show()
            return
        }
        val now = LocalDateTime.now()
        var selectedDate = now.plusHours(2).toLocalDate()
        var selectedTime = now.plusHours(2).withMinute(0).withSecond(0).withNano(0).toLocalTime()
        var submitting = false
        val dialog = Dialog(activity)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = rounded(Color.WHITE, dp(22))
        }
        content.addView(label(if (rescheduleOfId == null) "Schedule pickup" else "Request a new pickup time", 20f, INK, true))
        val listingImage = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Reserved product thumbnail"
            setImageResource(android.R.drawable.ic_menu_gallery)
        }
        reservation.listingId?.let { id ->
            thumbnailCache[id]?.let(listingImage::setImageBitmap)
            listingCache[id]?.let { listing ->
                if (thumbnailCache[id] == null) scope.launch { loadThumbnail(listing) }
            }
        }
        val summary = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(listingImage, LinearLayout.LayoutParams(dp(68), dp(68)))
            val textColumn = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            textColumn.addView(label(reservation.listingTitleSnapshot, 15f, INK, true))
            textColumn.addView(label("${MarketplaceMoney.formatQuantity(reservation.quantity, reservation.quantityUnit)} · ${MarketplaceMoney.formatMinor(reservation.agreedTotalMinor, reservation.currencyCode, reservation.currencyExponent)}", 12f, MUTED))
            addView(textColumn, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
        }
        content.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        content.addView(label("Reservations are held until ${formatEventDate(reservation.expiresAt)}. Times are shown in your local timezone.", 12f, MUTED),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        val dateButton = Button(activity).apply { isAllCaps = false; setTextColor(GREEN) }
        val timeButton = Button(activity).apply { isAllCaps = false; setTextColor(GREEN) }
        fun updateLabels() {
            dateButton.text = selectedDate.format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy"))
            timeButton.text = selectedTime.format(DateTimeFormatter.ofPattern("h:mm a"))
        }
        content.addView(dateButton, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(10) })
        content.addView(timeButton, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(4) })
        dateButton.setOnClickListener {
            val picker = DatePickerDialog(activity, { _, year, month, day ->
                selectedDate = LocalDate.of(year, month + 1, day)
                updateLabels()
            }, selectedDate.year, selectedDate.monthValue - 1, selectedDate.dayOfMonth)
            picker.datePicker.minDate = System.currentTimeMillis()
            val expiry = parseInstant(reservation.expiresAt)?.toEpochMilli() ?: System.currentTimeMillis() + 30L * 86_400_000
            picker.datePicker.maxDate = expiry + 72L * 60 * 60 * 1000
            picker.show()
        }
        timeButton.setOnClickListener {
            TimePickerDialog(activity, { _, hour, minute ->
                selectedTime = LocalTime.of(hour, minute)
                updateLabels()
            }, selectedTime.hour, selectedTime.minute, false).show()
        }
        updateLabels()
        val instructions = EditText(activity).apply {
            hint = "Optional pickup instructions (end-to-end encrypted)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            maxLines = 4
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = outlined(Color.WHITE, dp(12), BORDER)
        }
        content.addView(instructions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        val error = label("", 12f, Color.rgb(178, 55, 39))
        content.addView(error, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        val submit = Button(activity).apply {
            text = "Propose pickup"
            isAllCaps = false
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(GREEN)
        }
        content.addView(submit, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })
        submit.setOnClickListener {
            if (submitting) return@setOnClickListener
            val selected = selectedDate.atTime(selectedTime).atZone(ZoneId.systemDefault()).toInstant()
            val expires = parseInstant(reservation.expiresAt)
            val policyResult = expires?.let { PickupSchedulingPolicy.validate(selected, it) }
                ?: if (selected.isAfter(Instant.now())) PickupSchedulingPolicy.Result.VALID else PickupSchedulingPolicy.Result.PAST
            if (policyResult == PickupSchedulingPolicy.Result.PAST) {
                error.text = "Choose a pickup time in the future."
                return@setOnClickListener
            }
            if (policyResult == PickupSchedulingPolicy.Result.AFTER_RESERVATION_EXPIRY) {
                val expiry = expires!!
                if (currentUser.id != reservation.buyerId) {
                    error.text = "This time is after the reservation expires. Ask the buyer to request a seller-approved extension."
                    return@setOnClickListener
                }
                val hours = PickupSchedulingPolicy.extensionHours(selected, expiry)
                AlertDialog.Builder(activity).setTitle("Request reservation extension?")
                    .setMessage("This pickup is after the current reservation expiry. The seller must approve an extension of at least $hours hours before this time can be proposed.")
                    .setNegativeButton("Choose another time", null)
                    .setPositiveButton("Request approval") { _, _ ->
                        val token = accessToken ?: return@setPositiveButton
                        scope.launch {
                            runCatching { repository.requestExtension(token, conversation.id, reservation.id, hours, java.util.UUID.randomUUID().toString()) }
                                .onSuccess {
                                    refreshPickupState(token, conversation)
                                    renderConversation()
                                    Toast.makeText(activity, "Extension request sent. Propose this time after the seller approves it.", Toast.LENGTH_LONG).show()
                                    dialog.dismiss()
                                }
                                .onFailure { error.text = it.localizedMessage ?: "Could not request the reservation extension." }
                        }
                    }.show()
                return@setOnClickListener
            }
            val token = accessToken ?: run { error.text = "Sign in again to schedule a pickup."; return@setOnClickListener }
            val activeIdentity = identity ?: run { error.text = "Chat encryption is still setting up."; return@setOnClickListener }
            val safety = activeSafetyNumber
            if (safety.isNullOrBlank() || peerKeyChanged || peerKeyCheckUnavailable || conversation.messagingBlocked) {
                error.text = "Verify chat security before scheduling encrypted pickup instructions."
                return@setOnClickListener
            }
            submitting = true
            submit.isEnabled = false
            submit.text = "Sending…"
            scope.launch {
                try {
                    val envelope = repository.prepareText(token, currentUser.id, activeIdentity, conversation,
                        instructions.text.toString().trim(), safety)
                    repository.proposePickup(token, conversation.id, reservation.id,
                        java.util.UUID.randomUUID().toString(), selected.toString(), envelope, rescheduleOfId)
                    marketplaceEvents = repository.getMarketplaceEvents(token, conversation.id)
                    refreshPickupState(token, conversation)
                    renderConversation()
                    dialog.dismiss()
                    Toast.makeText(activity, "Pickup proposal sent.", Toast.LENGTH_SHORT).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error.text = failure.localizedMessage ?: "Could not propose this pickup. Check the reservation and try again."
                    submitting = false
                    submit.isEnabled = true
                    submit.text = "Propose pickup"
                }
            }
        }
        val scroll = ScrollView(activity).apply { addView(content) }
        dialog.setContentView(scroll)
        dialog.setOnDismissListener { if (activePickupDialog === dialog) activePickupDialog = null }
        dialog.show()
        activePickupDialog = dialog
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(-1, (activity.resources.displayMetrics.heightPixels * 0.82f).toInt())
            setGravity(Gravity.BOTTOM)
        }
    }

    private fun showPickupLocationOptions(reservation: ProductReservation) {
        val choices = arrayOf("Share saved listing pickup point", "Choose a spot on the map", "Choose an alternative meeting point")
        AlertDialog.Builder(activity).setTitle("Share a pickup location")
            .setItems(choices) { _, which ->
                val token = accessToken ?: return@setItems
                if (which == 0) {
                    val listingId = reservation.listingId
                    if (listingId == null) {
                        Toast.makeText(activity, "The saved listing pickup point is unavailable.", Toast.LENGTH_LONG).show()
                        return@setItems
                    }
                    scope.launch {
                        try {
                            val saved = repository.getPrivatePickupPoint(token, listingId)
                            beginSharePickupLocation(reservation, PickupPoint(saved.latitude, saved.longitude),
                                saved.pickupArea.ifBlank { "Listing pickup point" }, "SAVED")
                        } catch (failure: Exception) {
                            Toast.makeText(activity, failure.localizedMessage ?: "Could not load the seller's private pickup point.", Toast.LENGTH_LONG).show()
                        }
                    }
                } else {
                    scope.launch {
                        val start = reservation.listingId?.let { listingCache[it] }
                        openPickupMapPicker(reservation, start?.let { PickupPoint(it.latitude, it.longitude) },
                            if (which == 1) "MAP" else "ALTERNATIVE")
                    }
                }
            }.show()
    }

    private fun openPickupMapPicker(reservation: ProductReservation, initial: PickupPoint?, source: String) {
        val mapDialog = Dialog(activity)
        val picker = PickupLocationPicker(
            activity, initial,
            onSelected = { point ->
                mapDialog.dismiss()
                beginSharePickupLocation(reservation, point, "Meeting point", source)
            },
            onCancel = { mapDialog.dismiss() }
        )
        activePickupPicker = picker
        mapDialog.setContentView(picker.createView())
        mapDialog.setOnDismissListener {
            picker.onPause(); picker.onStop(); picker.onDestroy()
            if (activePickupPicker === picker) activePickupPicker = null
        }
        mapDialog.show()
        mapDialog.window?.apply { setBackgroundDrawableResource(android.R.color.transparent); setLayout(-1, -1) }
        picker.onStart(); picker.onResume()
    }

    private fun beginSharePickupLocation(reservation: ProductReservation, point: PickupPoint, defaultTitle: String, source: String) {
        val form = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(6), dp(16), 0) }
        val title = EditText(activity).apply { hint = "Location title"; setText(defaultTitle); setSingleLine(true) }
        val address = EditText(activity).apply { hint = "Optional address or landmark"; setSingleLine(true) }
        val instructions = EditText(activity).apply { hint = "Optional pickup instructions (encrypted)"; minLines = 2; maxLines = 3 }
        form.addView(title); form.addView(address); form.addView(instructions)
        AlertDialog.Builder(activity).setTitle("Location details")
            .setMessage("Coordinates and details stay private in this conversation.")
            .setView(form)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Review sharing") { _, _ ->
                val details = PrivatePickupPointContent(
                    latitude = point.latitude, longitude = point.longitude,
                    title = title.text.toString().trim().ifBlank { defaultTitle },
                    address = address.text.toString().trim(),
                    instructions = instructions.text.toString().trim()
                )
                AlertDialog.Builder(activity).setTitle("Share this location privately?")
                    .setMessage("The selected coordinates, address, title, and instructions will be encrypted end to end and shared with the buyer in this chat. They may save or copy it; revocation cannot erase copies already seen.")
                    .setNegativeButton("Go back", null)
                    .setPositiveButton("Confirm and share") { _, _ -> submitPickupLocation(reservation, details, source) }
                    .show()
            }.show()
    }

    private fun submitPickupLocation(reservation: ProductReservation, details: PrivatePickupPointContent, source: String) {
        val conversation = currentConversation?.copy(id = reservation.conversationId) ?: return
        val token = accessToken ?: return
        val activeIdentity = identity ?: return
        val safety = activeSafetyNumber
        if (!PickupLocationPolicy.hasValidCoordinates(details.latitude, details.longitude)) {
            Toast.makeText(activity, "Choose a valid map location before sharing.", Toast.LENGTH_LONG).show()
            return
        }
        if (reservation.sellerId != currentUser.id || safety.isNullOrBlank() || peerKeyChanged || peerKeyCheckUnavailable || conversation.messagingBlocked) {
            Toast.makeText(activity, "Verify chat security before sharing this location.", Toast.LENGTH_LONG).show()
            return
        }
        scope.launch {
            try {
                val prepared = repository.prepareText(token, currentUser.id, activeIdentity, conversation,
                    Json.encodeToString(details), safety)
                repository.sharePickupLocation(token, conversation.id, reservation.id, source,
                    java.util.UUID.randomUUID().toString(), prepared)
                refreshPickupState(token, conversation)
                renderConversation()
                Toast.makeText(activity, "Pickup location shared privately.", Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (failure: Exception) {
                Toast.makeText(activity, failure.localizedMessage ?: "Could not share this pickup location.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openPickupMap(details: PrivatePickupPointContent) {
        val dialog = Dialog(activity)
        val viewer = PickupLocationViewer(activity, PickupPoint(details.latitude, details.longitude),
            details.title.ifBlank { "Pickup point" }, details.address) { dialog.dismiss() }
        activePickupViewer = viewer
        dialog.setContentView(viewer.createView())
        dialog.setOnDismissListener {
            viewer.onPause(); viewer.onStop(); viewer.onDestroy()
            if (activePickupViewer === viewer) activePickupViewer = null
        }
        dialog.show()
        dialog.window?.apply { setBackgroundDrawableResource(android.R.color.transparent); setLayout(-1, -1) }
        viewer.onStart(); viewer.onResume()
    }

    private fun startExternalDirections(details: PrivatePickupPointContent) {
        if (!PickupLocationPolicy.hasValidCoordinates(details.latitude, details.longitude)) {
            Toast.makeText(activity, "This shared location has invalid coordinates.", Toast.LENGTH_LONG).show()
            return
        }
        val coords = PickupLocationPolicy.coordinateText(details.latitude, details.longitude)
        val google = Intent(Intent.ACTION_VIEW, Uri.parse(PickupLocationPolicy.googleNavigationUri(details.latitude, details.longitude)))
            .setPackage("com.google.android.apps.maps")
        val generic = Intent(Intent.ACTION_VIEW, Uri.parse(PickupLocationPolicy.genericMapUri(details.latitude, details.longitude)))
        try {
            when {
                google.resolveActivity(activity.packageManager) != null -> activity.startActivity(Intent.createChooser(google, "Get directions with"))
                generic.resolveActivity(activity.packageManager) != null -> activity.startActivity(Intent.createChooser(generic, "Get directions with"))
                else -> {
                    val clipboard = activity.getSystemService(Activity.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Pickup coordinates", coords))
                    Toast.makeText(activity, "No navigation app is installed. Coordinates copied.", Toast.LENGTH_LONG).show()
                }
            }
        } catch (_: Exception) {
            val clipboard = activity.getSystemService(Activity.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Pickup coordinates", coords))
            Toast.makeText(activity, "No navigation app is available. Coordinates copied.", Toast.LENGTH_LONG).show()
        }
    }

    fun onRequestPermissionsResult(requestCode: Int, grantResults: IntArray) {
        activePickupPicker?.onRequestPermissionsResult(requestCode, grantResults)
    }

    private fun parseInstant(value: String): Instant? = runCatching { OffsetDateTime.parse(value).toInstant() }
        .getOrElse { runCatching { Instant.parse(value) }.getOrNull() }

    private fun marketplaceActionButton(title: String, key: String, enabled: Boolean, action: () -> Unit) =
        Button(activity).apply {
            text = if (marketplaceActionsInFlight.contains(key)) "Working…" else title
            isAllCaps = false
            isEnabled = enabled
            textSize = 12f
            setTextColor(if (title == "Accept") Color.WHITE else GREEN)
            backgroundTintList = android.content.res.ColorStateList.valueOf(if (title == "Accept") GREEN else PALE_GREEN)
            setOnClickListener { action() }
        }

    private fun runMarketplaceAction(key: String, action: suspend (String, String) -> Any) {
        if (!isNetworkConnected()) {
            Toast.makeText(activity, "Connect to the internet to update this offer or reservation.", Toast.LENGTH_LONG).show()
            return
        }
        val conversation = currentConversation ?: return
        val entityId = key.substringAfter(':')
        val actionConversationId = marketplaceEvents.firstNotNullOfOrNull { event ->
            event.offer?.takeIf { it.id == entityId }?.conversationId
                ?: event.reservation?.takeIf { it.id == entityId }?.conversationId
        } ?: pickupAppointments.firstOrNull { it.id == entityId }?.conversationId
            ?: pickupLocations.firstOrNull { it.id == entityId }?.conversationId
            ?: pickupExtensions.firstOrNull { it.id == entityId }?.conversationId
            ?: conversation.id
        val token = accessToken ?: return
        if (!marketplaceActionsInFlight.add(key)) return
        renderMessageBubbles()
        scope.launch {
            try {
                action(token, actionConversationId)
                marketplaceEvents = repository.getMarketplaceEvents(token, conversation.id)
                refreshPickupState(token, conversation)
                val updated = repository.getConversation(token, conversation.id)
                if (currentConversation?.id == conversation.id) {
                    currentConversation = updated
                    updateConversationInInbox(updated)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                runCatching { marketplaceEvents = repository.getMarketplaceEvents(token, conversation.id) }
                runCatching {
                    val updated = repository.getConversation(token, conversation.id)
                    if (currentConversation?.id == conversation.id) currentConversation = updated
                }
                Toast.makeText(activity, error.localizedMessage ?: "Could not update this offer.", Toast.LENGTH_LONG).show()
            } finally {
                marketplaceActionsInFlight.remove(key)
                if (currentConversation?.id == conversation.id) renderConversation()
            }
        }
    }

    private fun stableActionKey(entityId: String, action: String): String = java.util.UUID.nameUUIDFromBytes(
        "${currentUser.id}:$entityId:$action".toByteArray(Charsets.UTF_8)
    ).toString()

    private fun formatEventDate(value: String?): String {
        if (value.isNullOrBlank()) return ""
        val time = messageTime(value) ?: return value
        return time.format(DateTimeFormatter.ofPattern("d MMM, h:mm a"))
    }

    private fun isTimestampFuture(value: String): Boolean = runCatching {
        OffsetDateTime.parse(value).toInstant().isAfter(java.time.Instant.now())
    }.getOrDefault(false)

    private fun renderMessageBubbles(preserveScrollPosition: Boolean = false) {
        val column = messagesColumn ?: return
        val scroll = messagesScroll
        val wasAtLatest = forceScrollToLatest || scroll == null || scroll.childCount == 0 ||
            scroll.getChildAt(0).height - scroll.height + scroll.paddingTop + scroll.paddingBottom - scroll.scrollY < dp(80)
        val conversationId = currentConversation?.id
        if (timelineConversationId != conversationId) {
            timelineConversationId = conversationId
            timelineRows.clear()
            timelineTailId = null
            column.removeAllViews()
        }
        val previousScrollY = scroll?.scrollY ?: 0
        val anchor = timelineRows.entries.firstOrNull {
            it.key.startsWith("item:") && it.value.view.bottom > previousScrollY
        } ?: timelineRows.entries.firstOrNull { it.key != "earlier" && it.value.view.bottom > previousScrollY }
        val anchorKey = anchor?.key
        val anchorOffset = (anchor?.value?.view?.top ?: 0) - previousScrollY
        val desiredViews = mutableListOf<View>()
        val nextRows = linkedMapOf<String, RenderedTimelineRow>()
        fun reuseRow(key: String, state: Any?): Boolean {
            val cached = timelineRows[key] ?: return false
            if (cached.state != state) return false
            nextRows[key] = cached
            desiredViews.add(cached.view)
            return true
        }
        fun addRow(key: String, state: Any?, view: View, params: LinearLayout.LayoutParams) {
            view.layoutParams = params
            nextRows[key] = RenderedTimelineRow(state, view)
            desiredViews.add(view)
        }
        val pending = currentConversation?.let { conversation ->
            pendingMessages.filterKeys { conversation.containsHistory(it) }.values.flatten()
        }.orEmpty()
        if (messagePagination.hasEarlier) {
            val state = listOf(conversationId, isLoadingEarlierMessages, earlierMessagesFailed)
            if (!reuseRow("earlier", state)) addRow("earlier", state,
                actionChip(when {
                    isLoadingEarlierMessages -> "Loading earlier messages…"
                    earlierMessagesFailed -> "Try loading earlier messages"
                    else -> "Load earlier messages"
                }) { loadEarlierMessages() }.apply { isEnabled = !isLoadingEarlierMessages },
                LinearLayout.LayoutParams(-1, dp(42)))
        }
        if (displayedMessages.isEmpty() && pending.isEmpty() && marketplaceEvents.isEmpty() && pickupAppointments.isEmpty() && pickupLocations.isEmpty() && currentConversation?.listingEnquiries.isNullOrEmpty()) {
            if (!reuseRow("empty", conversationId)) addRow("empty", conversationId, label("Your conversation starts here.\nMessages are end-to-end encrypted.", 13f, MUTED).apply {
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(32), dp(24), dp(32))
            }, LinearLayout.LayoutParams(-1, -2))
            reconcileTimeline(desiredViews, nextRows, forceScrollToLatest, anchorKey, anchorOffset, previousScrollY)
            forceScrollToLatest = false
            return
        }
        val rows = displayedMessages.map { item ->
            val own = item.message.senderId == currentUser.id
            val text = item.text
            BubbleMessage(
                id = item.message.id,
                own = own,
                text = when {
                    item.untrustedIdentity -> "Message hidden until chat security is verified."
                    item.verificationFailed -> "Message signature could not be verified."
                    text == null -> "This message cannot be decrypted on this device."
                    else -> text
                },
                createdAt = item.message.createdAt,
                verificationFailed = item.verificationFailed,
                untrustedIdentity = item.untrustedIdentity,
                status = if (own) messageReceiptStatus(item.message) else null,
                attachmentIds = item.attachmentIds,
                productReply = if (item.verificationFailed || item.untrustedIdentity) null else item.productReply
            )
        } + pending.map { item ->
            val uploadLabel = if (item.images.isNotEmpty() && item.delivery == DeliveryState.SENDING) {
                "Uploading ${item.uploadingImageNumber.coerceAtLeast(1)} of ${item.images.size}"
            } else null
            item.images.forEach { image -> putImageInCache(image.id, image.bitmap) }
            BubbleMessage(item.id, true, item.text, item.createdAt,
                delivery = if (item.delivery == DeliveryState.WAITING) DeliveryState.SENDING else item.delivery,
                attachmentIds = item.images.map { it.id }, pendingUpload = uploadLabel, productReply = item.productReply)
        } + marketplaceEvents.mapNotNull { event ->
            val offer = event.offer
            val reservation = event.reservation
            when {
                offer != null -> BubbleMessage(event.id, offer.creatorId == currentUser.id, "", event.createdAt,
                    marketplaceEvent = event)
                reservation != null -> BubbleMessage(event.id, reservation.buyerId == currentUser.id, "", event.createdAt,
                    marketplaceEvent = event)
                else -> null
            }
        } + transactions.map { item ->
            BubbleMessage("transaction:${item.id}", item.buyerId == currentUser.id, "", item.completedAt ?: item.createdAt, transaction = item)
        } + pickupAppointments.map { item ->
            BubbleMessage(item.id, item.creatorId == currentUser.id, "", item.createdAt, pickupAppointment = item)
        } + pickupLocations.map { item ->
            BubbleMessage(item.id, item.sellerId == currentUser.id, "", item.createdAt, pickupLocation = item)
        } + currentConversation?.listingEnquiries.orEmpty().map { item ->
            BubbleMessage(item.id, item.enquirerId == currentUser.id, "", item.createdAt, listingEnquiry = item)
        }
        var previousDay: java.time.LocalDate? = null
        val sortedRows = rows.sortedWith(compareBy<BubbleMessage> { messageTime(it.createdAt) ?: LocalDateTime.MIN }.thenBy { it.id })
        sortedRows.forEach { item ->
            val timestamp = messageTime(item.createdAt)
            if (timestamp != null && timestamp.toLocalDate() != previousDay) {
                previousDay = timestamp.toLocalDate()
                val dayText = when (previousDay) {
                    java.time.LocalDate.now() -> "Today"
                    java.time.LocalDate.now().minusDays(1) -> "Yesterday"
                    else -> timestamp.format(DateTimeFormatter.ofPattern("d MMM yyyy"))
                }
                val dayKey = "day:$previousDay"
                if (!reuseRow(dayKey, dayText)) {
                val day = label(dayText, 12.5f, Color.rgb(66, 74, 84)).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(13), dp(6), dp(13), dp(6))
                    background = rounded(Color.rgb(248, 251, 248), dp(18))
                    elevation = dp(2).toFloat()
                }
                val holder = LinearLayout(activity).apply { gravity = Gravity.CENTER; addView(day) }
                addRow(dayKey, dayText, holder, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(18) })
                }
            }
            val rowKey = "item:${item.id}"
            val businessState = if (item.transaction != null || item.marketplaceEvent != null || item.pickupAppointment != null || item.pickupLocation != null) {
                listOf(transactions.toList(), marketplaceEvents.toList(), pickupAppointments.toList(), pickupLocations.toList(),
                    pickupExtensions.toList(), decryptedPickupInstructions.toMap(), decryptedPickupLocations.toMap(),
                    marketplaceActionsInFlight.toSet(), peerKeyChanged, peerKeyCheckUnavailable,
                    currentConversation?.messagingBlocked, item.marketplaceEvent?.offer?.let { isTimestampFuture(it.expiresAt) })
            } else null
            val productId = item.productReply?.listingId ?: item.listingEnquiry?.listingId
            val rowState = listOf(item, item.attachmentIds.map { imageBitmapCache[it] },
                productId?.let(thumbnailCache::get), productId?.let(listingCache::get),
                pending.firstOrNull { it.id == item.id }?.uploadProgressPercent, businessState)
            if (reuseRow(rowKey, rowState)) return@forEach
            fun addMessageView(view: View, params: LinearLayout.LayoutParams) = addRow(rowKey, rowState, view, params)
            item.transaction?.let { transaction ->
                addMessageView(transactionUi.card(transaction), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
                return@forEach
            }
            item.listingEnquiry?.let { enquiry ->
                addMessageView(renderProductEnquiry(enquiry), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
                return@forEach
            }
            item.marketplaceEvent?.let { event ->
                addMessageView(renderMarketplaceEvent(event), LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(14)
                })
                return@forEach
            }
            item.pickupAppointment?.let { appointment ->
                addMessageView(renderPickupAppointment(appointment), LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(14)
                })
                return@forEach
            }
            item.pickupLocation?.let { location ->
                addMessageView(renderPickupLocation(location), LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(14)
                })
                return@forEach
            }
            val messageText = when {
                item.untrustedIdentity -> item.text
                item.verificationFailed -> item.text
                else -> item.text
            }
            val bubble = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(9), dp(12), dp(8))
                background = messageBubbleBackground(item.own)
                elevation = if (item.own) 0f else dp(1).toFloat()
            }
            val inlineAvatar = !item.own && item.productReply == null
            val maxBubbleWidth = minOf(dp(300), activity.resources.displayMetrics.widthPixels - dp(if (inlineAvatar) 90 else 54))
            item.productReply?.let { reply ->
                bubble.addView(productQuoteView(reply) { scrollToProductEnquiry(reply) },
                    LinearLayout.LayoutParams(minOf(dp(274), maxBubbleWidth), -2).apply { bottomMargin = dp(9) })
            }
            if (messageText.isNotBlank() || item.attachmentIds.isEmpty()) {
                bubble.addView(label(messageText, 16f, INK).apply {
                    maxWidth = maxBubbleWidth
                    setTextIsSelectable(true)
                    if (!item.verificationFailed && !item.untrustedIdentity && item.delivery == null) {
                        autoLinkMask = android.text.util.Linkify.WEB_URLS
                        linksClickable = true
                        setLinkTextColor(GREEN)
                    }
                })
            }
            item.attachmentIds.forEachIndexed { index, attachmentId ->
                val image = imageBitmapCache[attachmentId]
                val imageView: View = if (image != null) ImageView(activity).apply {
                    setImageBitmap(image)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = rounded(Color.WHITE, dp(14))
                    clipToOutline = true
                    contentDescription = "Open attached photo"
                    setOnClickListener { openImageViewer(item.attachmentIds, index) }
                } else label("Tap to load image", 12f, MUTED).apply {
                    gravity = Gravity.CENTER
                    background = rounded(Color.rgb(239, 243, 239), dp(14))
                    contentDescription = "Load attached photo"
                    setOnClickListener { loadAttachmentImage(attachmentId) }
                }
                bubble.addView(imageView, LinearLayout.LayoutParams(minOf(dp(240), maxBubbleWidth), dp(176)).apply { topMargin = dp(5) })
            }
            item.pendingUpload?.let { progressText ->
                val uploadPercent = pending.firstOrNull { it.id == item.id }?.uploadProgressPercent
                val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    isIndeterminate = uploadPercent == null
                    if (uploadPercent != null) progress = uploadPercent
                    progressTintList = android.content.res.ColorStateList.valueOf(GREEN)
                }
                bubble.addView(progress, LinearLayout.LayoutParams(-1, dp(5)).apply { topMargin = dp(6) })
                val progressLabel = listOfNotNull(progressText, uploadPercent?.let { "$it%" }, "Cancel").joinToString("  ·  ")
                bubble.addView(label(progressLabel, 11f, MUTED).apply {
                    contentDescription = "Cancel image upload"
                    setOnClickListener { cancelPendingSend(item.id) }
                })
            }
            val timestampText = timestamp?.format(DateTimeFormatter.ofPattern("h:mm a"))?.lowercase(Locale.getDefault())
            if (timestampText != null || item.delivery != null || item.status != null) {
                val delivery = item.delivery ?: item.status
                val receiptRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                }
                timestampText?.let { receiptRow.addView(label(it, 11f, MUTED)) }
                if (delivery != null) {
                    val receipt: View = if (delivery == DeliveryState.FAILED) label("!", 12f, Color.rgb(186, 52, 52), true)
                    else ImageView(activity).apply {
                        setImageDrawable(ChatIconDrawable(when (delivery) {
                            DeliveryState.WAITING, DeliveryState.SENDING -> ChatIcon.CLOCK
                            DeliveryState.SENT -> ChatIcon.CHECK
                            else -> ChatIcon.DOUBLE_CHECK
                        }, if (delivery == DeliveryState.READ) GREEN else MUTED))
                    }
                    receipt.contentDescription = when (delivery) {
                        DeliveryState.WAITING, DeliveryState.SENDING -> "Pending"
                        DeliveryState.SENT -> "Sent"
                        DeliveryState.DELIVERED -> "Delivered"
                        DeliveryState.READ -> "Read"
                        DeliveryState.FAILED -> "Not sent"
                    }
                    receiptRow.addView(receipt, LinearLayout.LayoutParams(dp(18), dp(14)).apply { marginStart = dp(6) })
                }
                bubble.addView(receiptRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
            }
            val row = LinearLayout(activity).apply {
                orientation = if (inlineAvatar) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                gravity = if (item.own) Gravity.END else Gravity.START
                if (!item.own) addView(avatar(currentConversation?.peerDisplayName.orEmpty(), 28),
                    LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                        if (inlineAvatar) marginEnd = dp(8) else bottomMargin = dp(5)
                    })
                tag = item.attachmentIds
                addView(bubble, LinearLayout.LayoutParams(-2, -2))
            }
            addMessageView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }
        val tailId = sortedRows.lastOrNull()?.id
        val followNewMessage = !preserveScrollPosition &&
            (forceScrollToLatest || (wasAtLatest && timelineTailId != tailId))
        timelineTailId = tailId
        reconcileTimeline(desiredViews, nextRows, followNewMessage, anchorKey, anchorOffset, previousScrollY)
        forceScrollToLatest = false
    }

    /** Keeps unchanged message views attached and restores the visible row before drawing. */
    private fun reconcileTimeline(
        desiredViews: List<View>, nextRows: Map<String, RenderedTimelineRow>, followLatest: Boolean,
        anchorKey: String?, anchorOffset: Int, previousScrollY: Int
    ) {
        val column = messagesColumn ?: return
        val scroll = messagesScroll ?: return
        val changed = column.childCount != desiredViews.size || desiredViews.indices.any { column.getChildAt(it) !== desiredViews[it] }
        if (changed) {
            if (android.os.Build.VERSION.SDK_INT >= 29) column.suppressLayout(true)
            try {
                val retained = desiredViews.toSet()
                for (index in column.childCount - 1 downTo 0) {
                    if (column.getChildAt(index) !in retained) column.removeViewAt(index)
                }
                desiredViews.forEachIndexed { index, view ->
                    if (column.getChildAt(index) !== view) {
                        (view.parent as? ViewGroup)?.removeView(view)
                        column.addView(view, index)
                    }
                }
            } finally {
                if (android.os.Build.VERSION.SDK_INT >= 29) column.suppressLayout(false)
            }
        }
        timelineRows.clear()
        timelineRows.putAll(nextRows)
        if (!changed && !followLatest) return
        if (followLatest) {
            scroll.followLatest()
        } else if (changed) {
            scroll.preservePosition(anchorKey?.let { timelineRows[it]?.view }, anchorOffset, previousScrollY)
        }
        scheduleVisibleAttachmentLoads()
    }

    private fun messageTime(value: String): LocalDateTime? = runCatching {
        OffsetDateTime.parse(value).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()
    }.getOrElse {
        runCatching { LocalDateTime.parse(value).atOffset(java.time.ZoneOffset.UTC).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime() }.getOrNull()
    }

    private fun messageReceiptStatus(message: ChatMessage): DeliveryState {
        val conversation = currentConversation
        if (message.readAt != null || (conversation != null && cursorIncludes(
                message.id, message.createdAt, conversation.peerReadMessageId, conversation.peerReadMessageCreatedAt
            ))) return DeliveryState.READ
        if (message.deliveredAt != null || (conversation != null && cursorIncludes(
                message.id, message.createdAt, conversation.peerDeliveredMessageId, conversation.peerDeliveredMessageCreatedAt
            ))) return DeliveryState.DELIVERED
        return DeliveryState.SENT
    }

    private fun cursorIncludes(messageId: String, messageCreatedAt: String, cursorId: String?, cursorCreatedAt: String?): Boolean {
        if (cursorId == null) return false
        val messageTime = messageTime(messageCreatedAt) ?: return messageId == cursorId
        val cursorTime = cursorCreatedAt?.let(::messageTime) ?: return messageId == cursorId
        return messageTime < cursorTime || (messageTime == cursorTime && messageId <= cursorId)
    }

    private fun scheduleVisibleAttachmentLoads() {
        val scroll = messagesScroll ?: return
        val column = messagesColumn ?: return
        if (currentConversation == null || attachmentLoadsScheduled) return
        attachmentLoadsScheduled = true
        scroll.postOnAnimation {
            attachmentLoadsScheduled = false
            val top = scroll.scrollY - dp(280)
            val bottom = scroll.scrollY + scroll.height + dp(280)
            for (index in 0 until column.childCount) {
                val row = column.getChildAt(index)
                if (row.bottom < top || row.top > bottom) continue
                (row.tag as? List<*>)?.filterIsInstance<String>()?.forEach(::loadAttachmentImage)
            }
        }
    }

    private fun loadAttachmentImage(attachmentId: String) {
        val token = accessToken ?: return
        if (imageBitmapCache.containsKey(attachmentId) || !loadingImageIds.add(attachmentId)) return
        val conversation = currentConversation ?: return
        scope.launch {
            try {
                val attachment = repository.getAttachment(token, conversation.id, attachmentId)
                val bytes = repository.decryptAttachment(token, currentUser.id, conversation, attachment)
                val bitmap = withContext(Dispatchers.IO) {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    var sample = 1
                    while (options.outWidth / sample > 1200 || options.outHeight / sample > 1200) sample *= 2
                    options.inJustDecodeBounds = false
                    options.inSampleSize = sample
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                }
                bytes.fill(0)
                if (bitmap != null && currentConversation?.id == conversation.id) {
                    putImageInCache(attachmentId, bitmap)
                    onViewerImageLoaded?.invoke(attachmentId, bitmap)
                    renderMessageBubbles()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (currentConversation?.id == conversation.id) {
                    Toast.makeText(activity, error.localizedMessage ?: "Could not load this image.", Toast.LENGTH_SHORT).show()
                }
            } finally {
                loadingImageIds.remove(attachmentId)
            }
        }
    }

    private fun putImageInCache(id: String, bitmap: Bitmap) {
        while (imageBitmapCache.size >= MAX_CACHED_CHAT_IMAGES && !imageBitmapCache.containsKey(id)) {
            val eldest = imageBitmapCache.entries.firstOrNull() ?: break
            imageBitmapCache.remove(eldest.key)
        }
        imageBitmapCache[id] = bitmap
    }

    private fun openImageViewer(attachmentIds: List<String>, initialIndex: Int) {
        if (attachmentIds.isEmpty()) return
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val frame = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) }
        val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.MATRIX }
        val hint = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
        }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        frame.addView(hint, FrameLayout.LayoutParams(-1, -1))
        frame.addView(label("×", 30f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(110, 0, 0, 0))
            contentDescription = "Close photo"
            setOnClickListener { dialog.dismiss() }
        }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { topMargin = dp(24); marginEnd = dp(12) })
        dialog.setContentView(frame)
        dialog.window?.setLayout(-1, -1)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        dialog.show()
        dialog.window?.setLayout(-1, -1)
        var index = initialIndex.coerceIn(attachmentIds.indices)
        var scale = 1f
        var translateX = 0f
        var translateY = 0f
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        var scaling = false
        var applyViewerMatrix: (() -> Unit)? = null
        val detector = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean { scaling = true; return true }
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                scale = (scale * detector.scaleFactor).coerceIn(1f, 5f)
                applyViewerMatrix?.invoke()
                return true
            }
            override fun onScaleEnd(detector: ScaleGestureDetector) { scaling = false }
        })
        fun showIndex() {
            scale = 1f; translateX = 0f; translateY = 0f
            val id = attachmentIds[index]
            val bitmap = imageBitmapCache[id]
            if (bitmap == null) {
                hint.visibility = View.VISIBLE
                hint.text = "Loading image…"
                image.setImageDrawable(null)
                loadAttachmentImage(id)
            } else {
                hint.visibility = View.GONE
                image.setImageBitmap(bitmap)
                image.post { applyViewerMatrix?.invoke() }
            }
        }
        fun setIndex(next: Int) {
            index = next.coerceIn(0, attachmentIds.lastIndex)
            showIndex()
        }
        applyViewerMatrix = {
            val drawable = image.drawable
            if (drawable != null) {
                val viewWidth = image.width.toFloat()
                val viewHeight = image.height.toFloat()
                if (viewWidth > 0 && viewHeight > 0) {
                    val base = minOf(viewWidth / drawable.intrinsicWidth.coerceAtLeast(1), viewHeight / drawable.intrinsicHeight.coerceAtLeast(1))
                    val matrix = Matrix().apply {
                        setScale(base * scale, base * scale)
                        postTranslate((viewWidth - drawable.intrinsicWidth * base * scale) / 2f + translateX,
                            (viewHeight - drawable.intrinsicHeight * base * scale) / 2f + translateY)
                    }
                    image.imageMatrix = matrix
                }
            }
        }
        onViewerImageLoaded = { id, bitmap ->
            if (attachmentIds[index] == id) {
                hint.visibility = View.GONE
                image.setImageBitmap(bitmap)
                image.post { applyViewerMatrix?.invoke() }
            }
        }
        image.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y; lastX = event.x; lastY = event.y; true }
                MotionEvent.ACTION_MOVE -> {
                    if (scale > 1f && event.pointerCount == 1 && !scaling) {
                        translateX += event.x - lastX
                        translateY += event.y - lastY
                        applyViewerMatrix()
                    }
                    lastX = event.x; lastY = event.y; true
                }
                MotionEvent.ACTION_UP -> {
                    val deltaX = event.x - downX
                    if (scale <= 1.05f && kotlin.math.abs(deltaX) > dp(72) && kotlin.math.abs(event.y - downY) < dp(90)) {
                        setIndex(index + if (deltaX < 0) 1 else -1)
                    }
                    true
                }
                else -> true
            }
        }
        showIndex()
        dialog.setOnDismissListener { onViewerImageLoaded = null }
    }

    private fun avatar(name: String, size: Int) = label(
        name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?",
        if (size > 40) 20f else if (size > 30) 17f else 13f, GREEN, size <= 30
    ).apply {
        gravity = Gravity.CENTER
        background = rounded(Color.rgb(230, 247, 226), dp(size))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun avatarWithPresence(name: String, size: Int, online: Boolean): View = FrameLayout(activity).apply {
        addView(avatar(name, size), FrameLayout.LayoutParams(-1, -1))
        if (online) {
            val dot = View(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(GREEN)
                    setStroke(dp(2), Color.WHITE)
                }
                contentDescription = "$name is online"
            }
            addView(dot, FrameLayout.LayoutParams(dp(14), dp(14), Gravity.END or Gravity.BOTTOM))
        }
        contentDescription = if (online) "$name, online" else name
    }

    private fun formatLastSeen(value: String?): String {
        val seen = value?.let(::messageTime) ?: return ""
        val day = seen.toLocalDate()
        val time = seen.format(DateTimeFormatter.ofPattern("h:mm a"))
        return when {
            day == java.time.LocalDate.now() -> "Last seen today at $time"
            day == java.time.LocalDate.now().minusDays(1) -> "Last seen yesterday at $time"
            else -> "Last seen ${seen.format(DateTimeFormatter.ofPattern("d MMM"))}"
        }
    }

    private fun actionChip(title: String, action: () -> Unit) = Button(activity).apply {
        text = title
        textSize = 12f
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(12), 0, dp(12), 0)
        setTextColor(GREEN)
        background = outlined(Color.WHITE, dp(24), BORDER)
        stateListAnimator = null
        setOnClickListener { action() }
    }

    private fun iconButton(icon: ChatIcon, description: String, tint: Int = INK, action: (() -> Unit)? = null) = ImageButton(activity).apply {
        setImageDrawable(ChatIconDrawable(icon, tint))
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = description
        setPadding(dp(8), dp(8), dp(8), dp(8))
        minimumWidth = 0
        minimumHeight = 0
        background = RippleDrawable(ColorStateList.valueOf(Color.argb(24, 0, 125, 34)), null,
            rounded(Color.WHITE, dp(28)))
        if (action != null) setOnClickListener { action() }
    }

    private fun greenActionBackground() = RippleDrawable(
        ColorStateList.valueOf(Color.argb(45, 255, 255, 255)),
        GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(57, 204, 54), Color.rgb(0, 139, 30))).apply { cornerRadius = dp(100).toFloat() }, null)

    private fun messageBubbleBackground(own: Boolean) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        if (own) intArrayOf(Color.rgb(226, 255, 207), Color.rgb(234, 255, 220))
        else intArrayOf(Color.WHITE, Color.rgb(253, 253, 254))
    ).apply {
        val radius = dp(20).toFloat()
        val tail = if (own) dp(3).toFloat() else radius
        cornerRadii = floatArrayOf(radius, radius, radius, radius, tail, tail, radius, radius)
        if (!own) setStroke(dp(1), BORDER)
    }

    private fun showListing(conversation: ChatConversation) {
        val listing = conversation.listingId?.let { listingCache[it] }
        val title = conversation.listingTitle ?: listing?.title ?: "Marketplace listing"
        val currency = conversation.listingCurrencyCode ?: listing?.currencyCode ?: "INR"
        val exponent = conversation.listingCurrencyExponent ?: listing?.currencyExponent ?: 2
        val minorPrice = MarketplaceMoney.resolveMinorUnits(
            conversation.listingPriceMinorUnits ?: listing?.priceMinorUnits,
            conversation.listingPrice ?: listing?.price,
            exponent
        ) ?: 0L
        val unit = conversation.listingQuantityUnit ?: listing?.quantityUnit ?: "piece"
        val quantity = conversation.listingAvailableQuantity ?: listing?.availableQuantity ?: "0"
        val status = conversation.listingStatus ?: listing?.status ?: "unavailable"
        val availability = when (status.lowercase()) {
            "reserved" -> "Reserved"
            "sold" -> "Sold"
            "unavailable" -> "Currently unavailable"
            else -> "${MarketplaceMoney.formatQuantity(quantity, unit)} available"
        }
        val details = listing?.description?.takeIf { it.isNotBlank() } ?: "Listing details are currently unavailable."
        val dialog = AlertDialog.Builder(activity).setTitle(title)
            .setMessage("${MarketplaceMoney.formatMinor(minorPrice, currency, exponent)} / $unit  ·  $availability\n\n$details")
            .setNegativeButton("Close", null)
        if (listing != null) dialog.setPositiveButton("View on map") { _, _ -> openMap(listing.latitude, listing.longitude) }
        dialog.show()
    }

    /** Loads authoritative stock and offer state before opening a business action sheet. */
    private fun showOfferSheet(previousOffer: MarketplaceOffer? = null) {
        val conversation = currentConversation ?: return
        if (conversation.messagingBlocked) {
            Toast.makeText(activity, "Offers are unavailable in this conversation.", Toast.LENGTH_LONG).show()
            return
        }
        if (!isNetworkConnected()) {
            Toast.makeText(activity, "Connect to the internet to check current availability.", Toast.LENGTH_LONG).show()
            return
        }
        if (activeOfferDialog?.isShowing == true) return
        val listingId = previousOffer?.listingId ?: conversation.listingId ?: return
        val token = accessToken ?: return
        val loadingContent = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(18), dp(24), dp(18))
            background = rounded(Color.WHITE, dp(18))
            addView(ProgressBar(activity), LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(label("Checking current availability…", 14f, INK), LinearLayout.LayoutParams(-2, -2).apply {
                marginStart = dp(12)
            })
        }
        val loadingDialog = Dialog(activity).apply { setContentView(loadingContent) }
        activeOfferDialog = loadingDialog
        loadingDialog.show()
        loadingDialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(-2, -2)
            setGravity(Gravity.CENTER)
        }
        scope.launch {
            try {
                val listing = repository.getListing(token, listingId)
                val events = repository.getMarketplaceEvents(token, conversation.id)
                val freshConversation = repository.getConversation(token, conversation.id)
                if (currentConversation?.id != conversation.id) return@launch
                listingCache[listingId] = listing
                marketplaceEvents = events
                currentConversation = freshConversation
                updateConversationInInbox(freshConversation)
                val available = listing.availableQuantity.toBigDecimalOrNull() ?: BigDecimal.ZERO
                if (listing.status != "available" || available <= BigDecimal.ZERO) {
                    renderConversation()
                    Toast.makeText(activity, "This listing has no available stock right now.", Toast.LENGTH_LONG).show()
                    return@launch
                }
                val pending = events.mapNotNull { it.offer }.firstOrNull { it.listingId == listingId && it.status == "PENDING" && isTimestampFuture(it.expiresAt) }
                if (previousOffer == null && pending != null) {
                    renderConversation()
                    Toast.makeText(activity, "There is already a pending offer in this conversation.", Toast.LENGTH_LONG).show()
                    return@launch
                }
                val currentPrevious = previousOffer?.let { wanted -> events.mapNotNull { it.offer }.firstOrNull { it.id == wanted.id } }
                if (previousOffer != null && (currentPrevious == null || currentPrevious.recipientId != currentUser.id ||
                        currentPrevious.status != "PENDING" || !isTimestampFuture(currentPrevious.expiresAt))) {
                    renderConversation()
                    Toast.makeText(activity, "This offer is no longer available to counter.", Toast.LENGTH_LONG).show()
                    return@launch
                }
                if (!thumbnailCache.containsKey(listingId)) {
                    loadThumbnail(listingId, listing.photoUrls.firstOrNull() ?: freshConversation.listingThumbnail)
                }
                loadingDialog.dismiss()
                if (activeOfferDialog === loadingDialog) activeOfferDialog = null
                openOfferDialog(freshConversation, listing, currentPrevious)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Toast.makeText(activity, error.localizedMessage ?: "Could not check listing availability.", Toast.LENGTH_LONG).show()
            } finally {
                loadingDialog.dismiss()
                if (activeOfferDialog === loadingDialog) activeOfferDialog = null
            }
        }
    }

    private fun openOfferDialog(conversation: ChatConversation, listing: ListingItem, previousOffer: MarketplaceOffer?) {
        val unit = listing.quantityUnit
        val available = listing.availableQuantity.toBigDecimalOrNull() ?: BigDecimal.ZERO
        val startingQuantity = previousOffer?.quantity?.toBigDecimalOrNull()?.takeIf { it <= available }
            ?: BigDecimal.ONE.min(available)
        val quantityField = EditText(activity).apply {
            hint = "Quantity"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSingleLine(true)
            setText(startingQuantity.stripTrailingZeros().toPlainString())
            textSize = 16f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = outlined(Color.WHITE, dp(12), BORDER)
            contentDescription = "Offer quantity in $unit"
        }
        val startingTotal = previousOffer?.proposedTotalMinor ?: runCatching {
            MarketplaceMoney.originalTotalMinor(listing.effectivePriceMinorUnits, startingQuantity)
        }.getOrDefault(listing.effectivePriceMinorUnits)
        val totalField = EditText(activity).apply {
            hint = "Your total offer"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSingleLine(true)
            setText(BigDecimal.valueOf(startingTotal, listing.currencyExponent).stripTrailingZeros().toPlainString())
            textSize = 16f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = outlined(Color.WHITE, dp(12), BORDER)
            contentDescription = "Total offer amount in ${listing.currencyCode}"
        }
        val noteField = EditText(activity).apply {
            hint = "Optional note (sent as an encrypted chat message)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            maxLines = 4
            filters = arrayOf(android.text.InputFilter.LengthFilter(MAX_MESSAGE_CHARS))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = outlined(Color.WHITE, dp(12), BORDER)
            contentDescription = "Optional encrypted message with offer"
        }
        val originalText = label("", 13f, MUTED)
        val comparisonText = label("", 12f, GREEN, true)
        val errorText = label("", 12f, Color.rgb(180, 48, 48)).apply { visibility = View.GONE }
        val titleText = label(listing.title, 18f, INK, true).apply { maxLines = 2 }
        val heading = if (previousOffer == null) "Make an offer" else "Counteroffer"
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            background = rounded(Color.WHITE, dp(24))
        }
        val form = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        form.addView(label(heading, 20f, INK, true), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        if (listing.photoUrls.isNotEmpty()) {
            val thumbnail = thumbnailCache[listing.id]
            val photoView: View = if (thumbnail != null) ImageView(activity).apply {
                setImageBitmap(thumbnail)
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(PALE_GREEN, dp(14))
                clipToOutline = true
                contentDescription = "${listing.title} photo"
            } else label("Listing photo", 12f, MUTED).apply {
                gravity = Gravity.CENTER
                background = rounded(PALE_GREEN, dp(14))
            }
            form.addView(photoView, LinearLayout.LayoutParams(-1, dp(120)).apply { bottomMargin = dp(10) })
        }
        form.addView(titleText, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        form.addView(label(
            "${MarketplaceMoney.formatMinor(listing.effectivePriceMinorUnits, listing.currencyCode, listing.currencyExponent)} per $unit  ·  ${MarketplaceMoney.formatQuantity(listing.availableQuantity, unit)} available",
            13f, GREEN, true
        ), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        previousOffer?.let {
            form.addView(label("Previous offer: ${MarketplaceMoney.formatMinor(it.proposedTotalMinor, it.currencyCode, it.currencyExponent)} total",
                13f, MUTED), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        form.addView(label("Quantity ($unit)", 13f, INK, true), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        form.addView(quantityField, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        form.addView(originalText, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(3) })
        form.addView(comparisonText, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        form.addView(label("Offer total (${listing.currencyCode})", 13f, INK, true), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        form.addView(totalField, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        form.addView(noteField, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        form.addView(label("Your note is sent separately using end-to-end encrypted chat.", 11f, MUTED), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        form.addView(errorText, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })

        fun updateTotals() {
            val quantity = runCatching { MarketplaceMoney.parseQuantity(quantityField.text.toString(), unit) }.getOrNull()
            if (quantity == null) {
                originalText.text = "Enter a valid quantity to calculate the listing total."
                comparisonText.text = ""
                return
            }
            val original = runCatching { MarketplaceMoney.originalTotalMinor(listing.effectivePriceMinorUnits, quantity) }.getOrNull()
            if (original == null) {
                originalText.text = "This quantity is too large to calculate."
                comparisonText.text = ""
                return
            }
            originalText.text = "Listing total: ${MarketplaceMoney.formatMinor(original, listing.currencyCode, listing.currencyExponent)}"
            val proposed = runCatching { MarketplaceMoney.majorToMinor(totalField.text.toString(), listing.currencyExponent) }.getOrNull()
            comparisonText.text = when {
                proposed == null -> "Enter an offer amount using ${listing.currencyCode} precision."
                original == 0L -> ""
                proposed == original -> "Same as the listing total"
                else -> {
                    val diff = BigDecimal.valueOf(original).subtract(BigDecimal.valueOf(proposed))
                    val percent = diff.multiply(BigDecimal("100")).divide(BigDecimal.valueOf(original), 1, RoundingMode.HALF_UP)
                    when {
                        proposed < original -> "${percent.stripTrailingZeros().toPlainString()}% below listing total"
                        else -> "${percent.abs().stripTrailingZeros().toPlainString()}% above listing total"
                    }
                }
            }
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updateTotals()
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        }
        quantityField.addTextChangedListener(watcher)
        totalField.addTextChangedListener(watcher)
        updateTotals()

        val scroll = ScrollView(activity).apply {
            isFillViewport = false
            addView(form, FrameLayout.LayoutParams(-1, -2))
        }
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        val cancel = actionChip("Cancel") { activeOfferDialog?.dismiss() }
        val submit = Button(activity).apply {
            text = if (previousOffer == null) "Send offer" else "Send counteroffer"
            isAllCaps = false
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(GREEN)
            contentDescription = text.toString()
        }
        footer.addView(cancel, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        footer.addView(submit, LinearLayout.LayoutParams(0, dp(48), 1.4f))
        panel.addView(footer, LinearLayout.LayoutParams(-1, -2))

        var idempotencyFingerprint: String? = null
        var idempotencyKey = java.util.UUID.randomUUID().toString()
        submit.setOnClickListener {
            if (!isNetworkConnected()) {
                errorText.text = "Connect to the internet before sending an offer."
                errorText.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val quantity = try {
                MarketplaceMoney.parseQuantity(quantityField.text.toString(), unit)
            } catch (error: Exception) {
                errorText.text = error.localizedMessage ?: "Enter a valid quantity."
                errorText.visibility = View.VISIBLE
                return@setOnClickListener
            }
            if (quantity > available) {
                errorText.text = "Requested quantity exceeds the available stock."
                errorText.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val proposedMinor = try {
                MarketplaceMoney.majorToMinor(totalField.text.toString(), listing.currencyExponent)
            } catch (error: Exception) {
                errorText.text = error.localizedMessage ?: "Enter a valid offer amount."
                errorText.visibility = View.VISIBLE
                return@setOnClickListener
            }
            if (proposedMinor <= 0L) {
                errorText.text = "Offer total must be greater than zero."
                errorText.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val note = noteField.text.toString().trim()
            val safetyNumber = activeSafetyNumber
            if (note.isNotEmpty() && (safetyNumber.isNullOrBlank() || peerKeyChanged || peerKeyCheckUnavailable || conversation.messagingBlocked)) {
                errorText.text = "Verify chat security before sending an encrypted note."
                errorText.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val quantityText = quantity.stripTrailingZeros().toPlainString()
            val fingerprint = "${listing.id}:$quantityText:$proposedMinor:${previousOffer?.id.orEmpty()}"
            if (fingerprint != idempotencyFingerprint) {
                idempotencyFingerprint = fingerprint
                idempotencyKey = java.util.UUID.randomUUID().toString()
            }
            errorText.visibility = View.GONE
            submit.isEnabled = false
            submit.text = "Sending…"
            val token = accessToken
            if (token == null) {
                submit.isEnabled = true
                submit.text = if (previousOffer == null) "Send offer" else "Send counteroffer"
                errorText.text = "Sign in again to send this offer."
                errorText.visibility = View.VISIBLE
                return@setOnClickListener
            }
            scope.launch {
                try {
                    val fresh = repository.getListing(token, listing.id)
                    val freshAvailable = fresh.availableQuantity.toBigDecimalOrNull() ?: BigDecimal.ZERO
                    if (fresh.status != "available" || quantity > freshAvailable) {
                        throw IllegalStateException("Available stock changed. Review the quantity and try again.")
                    }
                    val request = MarketplaceOfferCreateRequest(idempotencyKey, quantityText, proposedMinor, listing.id)
                    if (previousOffer == null) repository.createOffer(token, conversation.id, request)
                    else repository.counterOffer(token, previousOffer.conversationId, previousOffer.id, request)
                    activeOfferDialog?.dismiss()
                    if (!note.isNullOrBlank()) queueEncryptedMarketplaceNote(conversation, note, safetyNumber!!, idempotencyKey)
                    runCatching { repository.getMarketplaceEvents(token, conversation.id) }
                        .onSuccess { if (currentConversation?.id == conversation.id) marketplaceEvents = it }
                    runCatching { repository.getConversation(token, conversation.id) }
                        .onSuccess { updated ->
                            if (currentConversation?.id == conversation.id) {
                                currentConversation = updated
                                updateConversationInInbox(updated)
                            }
                        }
                    if (currentConversation?.id == conversation.id) renderConversation()
                    Toast.makeText(activity, if (previousOffer == null) "Offer sent." else "Counteroffer sent.", Toast.LENGTH_SHORT).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val latestEvents = runCatching { repository.getMarketplaceEvents(token, conversation.id) }.getOrNull()
                    val latestListing = runCatching { repository.getListing(token, listing.id) }.getOrNull()
                    val latestConversation = runCatching { repository.getConversation(token, conversation.id) }.getOrNull()
                    if (currentConversation?.id == conversation.id) {
                        latestEvents?.let { marketplaceEvents = it }
                        latestListing?.let { listingCache[listing.id] = it }
                        latestConversation?.let {
                            currentConversation = it
                            updateConversationInInbox(it)
                        }
                        renderConversation()
                    }
                    val staleState = error is IllegalStateException || (error as? ApiException)?.statusCode == 409
                    if (staleState && activeOfferDialog?.isShowing == true) {
                        activeOfferDialog?.dismiss()
                        Toast.makeText(activity, "Offer or stock changed. Latest listing state loaded; reopen the offer sheet.", Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    if (activeOfferDialog?.isShowing == true) {
                        submit.isEnabled = true
                        submit.text = if (previousOffer == null) "Send offer" else "Send counteroffer"
                        errorText.text = error.localizedMessage ?: "Could not send the offer. Refresh and try again."
                        errorText.visibility = View.VISIBLE
                    } else {
                        Toast.makeText(activity, error.localizedMessage ?: "Could not send the offer.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(panel)
        dialog.setOnDismissListener { if (activeOfferDialog === dialog) activeOfferDialog = null }
        activeOfferDialog = dialog
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(-1, (activity.resources.displayMetrics.heightPixels * 0.82f).toInt())
            setGravity(Gravity.BOTTOM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    /** Adds optional offer context to the same encrypted, signed outbox used by chat messages. */
    private fun queueEncryptedMarketplaceNote(conversation: ChatConversation, text: String, safetyNumber: String, idempotencyKey: String) {
        val messageId = java.util.UUID.nameUUIDFromBytes("marketplace-note:$idempotencyKey".toByteArray(Charsets.UTF_8)).toString()
        if (displayedMessages.any { it.message.id == messageId } || pendingMessages[conversation.id].orEmpty().any { it.id == messageId }) return
        val pending = OptimisticChatMessage(
            id = messageId,
            conversationId = conversation.id,
            text = text,
            createdAt = java.time.Instant.now().toString(),
            expectedSafetyNumber = safetyNumber
        )
        pendingMessages.getOrPut(conversation.id) { mutableListOf() }.add(pending)
        if (currentConversation?.id == conversation.id) {
            forceScrollToLatest = true
            renderMessageBubbles()
        }
        scope.launch {
            persistOutbox()
            deliverPendingMessage(conversation, pending)
        }
    }

    private suspend fun loadThumbnail(listing: ListingItem) {
        loadThumbnail(listing.id, listing.photoUrls.firstOrNull())
    }

    private suspend fun loadThumbnail(id: String, source: String?) {
        if (thumbnailCache.containsKey(id)) return
        thumbnailCache[id] = decodeThumbnail(source)
    }

    private suspend fun decodeThumbnail(source: String?): android.graphics.Bitmap? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (source.isNullOrBlank()) return@withContext null
        runCatching {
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
            val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            var sample = 1
            while (options.outWidth / sample > 192 && options.outHeight / sample > 192) sample *= 2
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }.getOrNull()
    }

    private fun openMap(latitude: Double, longitude: Double) {
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$latitude,$longitude?q=$latitude,$longitude")))
        }.onFailure {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/?q=$latitude,$longitude")))
        }
    }

    private fun sendCurrentMessage() {
        val conversation = currentConversation ?: return
        if (conversation.messagingBlocked) return
        if (peerKeyChanged) {
            showSafetyNumber(conversation)
            return
        }
        val activeIdentity = identity ?: run {
            refreshInbox()
            return
        }
        val token = accessToken ?: return
        val text = messageInput?.text?.toString()?.trim().orEmpty()
        if ((text.isBlank() && selectedImages.isEmpty()) || isSending) return
        if (text.length > MAX_MESSAGE_CHARS) {
            Toast.makeText(activity, "Messages can be up to $MAX_MESSAGE_CHARS characters.", Toast.LENGTH_SHORT).show()
            return
        }
        val expectedNumber = activeSafetyNumber ?: safetyPreferences.getString(safetyPreferenceKey(conversation), null)
        val pending = OptimisticChatMessage(
            id = java.util.UUID.randomUUID().toString(),
            conversationId = conversation.id,
            text = text,
            createdAt = java.time.Instant.now().toString(),
            expectedSafetyNumber = expectedNumber,
            productReply = activeProductReply,
            delivery = if (expectedNumber == null) DeliveryState.WAITING else DeliveryState.SENDING,
            images = selectedImages.toMutableList()
        )
        pendingMessages.getOrPut(conversation.id) { mutableListOf() }.add(pending)
        activeProductReply = null
        draftProductReplies.remove(conversation.id)
        renderProductReplyPreview()
        draftImages[conversation.id] = mutableListOf()
        selectedImages.clear()
        sendTyping(false)
        lastTypingSentAt = 0L
        messageInput?.setText("")
        renderAttachmentPreviews()
        forceScrollToLatest = true
        renderMessageBubbles()
        scope.launch {
            persistOutbox()
            deliverPendingMessage(conversation, pending)
        }
    }

    private fun cancelPendingSend(messageId: String) {
        val conversation = currentConversation ?: return
        val pending = pendingMessages.filterKeys { conversation.containsHistory(it) }.values.flatten().firstOrNull { it.id == messageId } ?: return
        pending.sendJob?.cancel()
        pending.delivery = DeliveryState.FAILED
        pending.nextRetryAtMillis = System.currentTimeMillis() + 30_000L
        schedulePersistOutbox()
        renderMessageBubbles()
    }

    private fun deliverPendingMessage(conversation: ChatConversation, pending: OptimisticChatMessage) {
        if (isSending || !isNetworkConnected()) {
            pending.delivery = DeliveryState.FAILED
            pending.nextRetryAtMillis = System.currentTimeMillis() + 10_000L
            schedulePersistOutbox()
            updateOfflineBanner()
            if (currentConversation?.containsHistory(conversation.id) == true) renderMessageBubbles()
            return
        }
        val activeIdentity = identity ?: run {
            pending.delivery = DeliveryState.FAILED
            renderMessageBubbles()
            return
        }
        val token = accessToken ?: run {
            pending.delivery = DeliveryState.FAILED
            renderMessageBubbles()
            return
        }
        isSending = true
        sendButton?.isEnabled = false
        pending.sendJob = scope.launch {
            try {
                val number = repository.getSafetyNumber(token, currentUser.id, activeIdentity, conversation.peerId)
                val expectedNumber = ChatProtocol.deliverySafetyNumber(
                    pending.expectedSafetyNumber,
                    safetyPreferences.getString(safetyPreferenceKey(conversation), null), number
                )
                repository.trustPeerIdentity(token, currentUser.id, activeIdentity, conversation.peerId, expectedNumber)
                safetyPreferences.edit().putString(safetyPreferenceKey(conversation), expectedNumber).apply()
                pending.expectedSafetyNumber = expectedNumber
                pending.delivery = DeliveryState.SENDING
                persistOutbox()
                for ((index, image) in pending.images.withIndex()) {
                    if (image.uploaded) continue
                    pending.uploadingImageNumber = index + 1
                    pending.uploadProgressPercent = null
                    if (image.request == null) {
                        image.request = repository.prepareAttachment(
                            token, currentUser.id, activeIdentity, conversation, expectedNumber,
                            pending.id, image.id, image.mediaType, image.bytes
                        )
                        persistOutbox()
                    }
                    if (currentConversation?.containsHistory(conversation.id) == true) renderMessageBubbles()
                    var lastProgressBucket = -1
                    repository.uploadAttachment(token, conversation.id, image.request!!) { sent, total ->
                        if (total != null && total > 0L) {
                            val percent = ((sent * 100L) / total).toInt().coerceIn(0, 100)
                            val bucket = percent / 5
                            if (bucket != lastProgressBucket || percent == 100) {
                                lastProgressBucket = bucket
                                withContext(Dispatchers.Main.immediate) {
                                    if (pending.delivery == DeliveryState.SENDING && pending.uploadingImageNumber == index + 1) {
                                        pending.uploadProgressPercent = percent
                                        if (currentConversation?.containsHistory(conversation.id) == true) renderMessageBubbles()
                                    }
                                }
                            }
                        }
                    }
                    image.uploaded = true
                    pending.uploadProgressPercent = 100
                    image.request = null
                    File(outboxDirectory, "request-${image.id}.enc").delete()
                    persistOutbox()
                    updateOfflineBanner()
                    if (currentConversation?.containsHistory(conversation.id) == true) renderMessageBubbles()
                }
                val attachmentIds = pending.images.map { it.id }
                val prepared = pending.prepared ?: repository.prepareText(
                    token, currentUser.id, activeIdentity, conversation, pending.text, expectedNumber,
                    pending.id, attachmentIds, pending.productReply
                ).also { pending.prepared = it }
                persistOutbox()
                val sent = repository.sendPrepared(token, prepared)
                pendingMessages[conversation.id]?.removeAll { it.id == pending.id }
                if (pendingMessages[conversation.id].isNullOrEmpty()) pendingMessages.remove(conversation.id)
                pending.images.forEach { image ->
                    putImageInCache(image.id, image.bitmap)
                    image.bytes.fill(0)
                    File(outboxDirectory, "image-${image.id}.enc").delete()
                    File(outboxDirectory, "request-${image.id}.enc").delete()
                }
                if (currentConversation?.containsHistory(conversation.id) == true) {
                    val decrypted = DecryptedChatMessage(sent, pending.text, attachmentIds = attachmentIds, productReply = pending.productReply)
                    appendMessages(listOf(decrypted))
                    cacheCurrentMessages()
                    latestPreviews[conversation.id] = decrypted
                    renderMessageBubbles()
                }
                conversations = repository.getConversations(token)
                updateUnreadCount()
                refreshLatestPreviews(token)
                conversations.firstOrNull { it.id == conversation.id }?.let { updated ->
                    if (currentConversation?.containsHistory(conversation.id) == true) currentConversation = updated
                    updateConversationInInbox(updated)
                }
                if (currentConversation?.containsHistory(conversation.id) == true) renderConversation()
                persistOutbox()
            } catch (waiting: ChatRepository.RecipientKeysUnavailableException) {
                pending.delivery = DeliveryState.WAITING
                pending.nextRetryAtMillis = System.currentTimeMillis() + 10_000L
                persistOutbox()
                if (currentConversation?.containsHistory(conversation.id) == true) renderMessageBubbles()
            } catch (cancelled: CancellationException) {
                pending.delivery = DeliveryState.FAILED
                pending.nextRetryAtMillis = System.currentTimeMillis() + 30_000L
                if (currentConversation?.containsHistory(conversation.id) == true) renderMessageBubbles()
                throw cancelled
            } catch (error: Exception) {
                pending.delivery = DeliveryState.FAILED
                val transient = isTransientFailure(error)
                val backoff = (1_000L shl pending.deliveryAttempt.coerceIn(0, 6)).coerceAtMost(60_000L)
                if (transient) pending.deliveryAttempt += 1
                pending.nextRetryAtMillis = if (transient) System.currentTimeMillis() + backoff else Long.MAX_VALUE
                updateOfflineBanner()
                if (currentConversation?.containsHistory(conversation.id) == true) renderMessageBubbles()
                if (isNetworkConnected() && currentConversation?.containsHistory(conversation.id) == true) {
                    Toast.makeText(activity, error.localizedMessage ?: "Message could not be sent. It will retry automatically.", Toast.LENGTH_LONG).show()
                }
                persistOutbox()
            } finally {
                isSending = false
                pending.sendJob = null
                sendButton?.isEnabled = currentConversation?.messagingBlocked == false
                updateOfflineBanner()
            }
        }
    }

    private fun isTransientFailure(error: Throwable): Boolean = generateSequence(error) { it.cause }.any { cause ->
        when (cause) {
            is IOException -> true
            is ApiException -> cause.statusCode.let { code ->
                code == 408 || code == 425 || code == 429 || (code != null && code >= 500)
            }
            else -> false
        }
    }

    private fun resetMessageHistory() {
        cachedMessagesJob?.cancel()
        cachedMessagesJob = null
        showingCachedMessages = false
        cachedRefreshFailed = false
        messagePagination.reset()
        messageRefreshJob?.cancel()
        messageRefreshJob = null
        earlierMessagesJob?.cancel()
        earlierMessagesJob = null
        displayedMessages.clear()
        isLoadingEarlierMessages = false
        earlierMessagesFailed = false
        historyLoadArmed = false
        messagesScroll?.stopFollowingLatest()
        forceScrollToLatest = true
    }

    private fun cacheCurrentMessages() {
        val conversation = currentConversation ?: return
        val version = identity?.keyVersion ?: return
        val number = activeSafetyNumber ?: return
        if (showingCachedMessages || !messagePagination.initialized || peerKeyChanged || peerKeyCheckUnavailable) return
        val snapshot = displayedMessages.toList()
        scope.launch {
            try {
                repository.cacheMessages(currentUser.id, conversation, version, number, snapshot)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) { /* A preview cache failure must not interrupt messaging. */ }
        }
    }

    private fun trustedHistoryMessages(
        messages: List<DecryptedChatMessage>, conversation: ChatConversation
    ): List<DecryptedChatMessage> = if (peerKeyChanged || peerKeyCheckUnavailable) {
        messages.map { item ->
            if (item.message.senderId == conversation.peerId) item.copy(text = null, untrustedIdentity = true) else item
        }
    } else messages

    private fun updateEarlierMessagesIndicator() {
        (timelineRows["earlier"]?.view as? TextView)?.apply {
            text = if (isLoadingEarlierMessages) "Loading earlier messages\u2026" else "Load earlier messages"
            isEnabled = !isLoadingEarlierMessages
        }
    }

    private fun loadEarlierMessages() {
        val conversation = currentConversation ?: return
        if (!messagePagination.initialized || !messagePagination.hasEarlier || isLoadingEarlierMessages) return
        val first = messagePagination.oldestMessageId ?: return
        val token = accessToken ?: return
        val generation = messagePagination.generation
        fun isCurrent() = currentConversation?.id == conversation.id && messagePagination.generation == generation
        isLoadingEarlierMessages = true
        earlierMessagesFailed = false
        updateEarlierMessagesIndicator()
        earlierMessagesJob = scope.launch {
            try {
                val page = repository.getMessages(token, conversation.id, beforeMessageId = first)
                val decrypted = repository.decryptMessages(token, currentUser.id, conversation, page.messages)
                // Fetch ahead, then insert between gestures rather than moving a running fling's content.
                while (isCurrent() && android.os.SystemClock.uptimeMillis() - lastTimelineScrollAt < 100L) {
                    delay(32)
                }
                if (!isCurrent()) return@launch
                messagePagination.acceptEarlierPage(page)
                displayedMessages = (trustedHistoryMessages(decrypted, conversation) + displayedMessages)
                    .distinctBy { it.message.id }.toMutableList()
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (isCurrent()) earlierMessagesFailed = true
            } finally {
                if (isCurrent()) {
                    isLoadingEarlierMessages = false
                    renderMessageBubbles(preserveScrollPosition = true)
                }
            }
        }
    }

    private fun showSafetyNumber(conversation: ChatConversation) {
        val token = accessToken ?: return
        val localIdentity = identity ?: return
        scope.launch {
            try {
                val number = activeSafetyNumber
                    ?: repository.getSafetyNumber(token, currentUser.id, localIdentity, conversation.peerId)
                        .also { activeSafetyNumber = it }
                val numberView = label(number, 16f, Color.rgb(32, 46, 37), bold = true).apply {
                    setTextIsSelectable(true)
                    gravity = Gravity.CENTER
                }
                AlertDialog.Builder(activity)
                    .setTitle("Verify chat security")
                    .setMessage(
                        if (peerKeyChanged) {
                            "The security key changed. Compare this number with ${conversation.peerDisplayName} in person or through another trusted channel. New messages stay hidden until you confirm."
                        } else {
                            "Compare this number with ${conversation.peerDisplayName} in person or through another trusted channel. Both participants see the same number."
                        }
                    )
                    .setView(numberView)
                    .setPositiveButton(if (peerKeyChanged) "I verified this number" else "Done") { _, _ ->
                        if (peerKeyChanged) {
                            scope.launch {
                                try {
                                    repository.trustPeerIdentity(token, currentUser.id, localIdentity, conversation.peerId, number)
                                    safetyPreferences.edit().putString(safetyPreferenceKey(conversation), number).apply()
                                    if (currentConversation?.id != conversation.id) return@launch
                                    peerKeyChanged = false
                                    peerKeyCheckUnavailable = false
                                    resetMessageHistory()
                                    renderConversation()
                                    refreshMessages(token)
                                } catch (cancelled: CancellationException) { throw cancelled
                                } catch (error: Exception) { Toast.makeText(activity, error.localizedMessage ?: "Could not verify chat security.", Toast.LENGTH_LONG).show() }
                            }
                        }
                    }
                    .show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Toast.makeText(activity, error.localizedMessage ?: "Could not load the safety number.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private suspend fun checkConversationKey(token: String, conversation: ChatConversation) {
        val localIdentity = identity ?: return
        try {
            val number = repository.getSafetyNumber(token, currentUser.id, localIdentity, conversation.peerId)
            if (currentConversation?.id != conversation.id) return
            activeSafetyNumber = number
            val previous = safetyPreferences.getString(safetyPreferenceKey(conversation), null)
            if (previous == null) {
                repository.trustPeerIdentity(token, currentUser.id, localIdentity, conversation.peerId, number)
                safetyPreferences.edit().putString(safetyPreferenceKey(conversation), number).apply()
                peerKeyChanged = false
            } else {
                peerKeyChanged = previous != number
                if (!peerKeyChanged) repository.trustPeerIdentity(token, currentUser.id, localIdentity, conversation.peerId, number)
            }
            if (currentConversation?.id != conversation.id) return
            peerKeyCheckUnavailable = false
            peerKeysPending = false
            peerKeyError = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (currentConversation?.id != conversation.id) return
            activeSafetyNumber = null
            peerKeyCheckUnavailable = true
            peerKeysPending = error is ChatRepository.RecipientKeysUnavailableException
            peerKeyError = if (error is ChatRepository.RecipientKeysUnavailableException) {
                "Messages wait securely on this device until encryption setup finishes automatically."
            } else error.localizedMessage ?: "Could not check chat security. Tap here to retry."
        }
    }

    private fun safetyPreferenceKey(conversation: ChatConversation) = "${currentUser.id}:${conversation.peerId}"

    private fun renderStatus(message: String) {
        val container = body ?: return
        container.removeAllViews()
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(30), dp(20), dp(30), dp(20))
        }
        content.addView(label(message, 15f, MUTED).apply { gravity = Gravity.CENTER })
        content.addView(actionChip("Try again") {
            if (currentConversation == null) refreshInbox() else refreshMessages()
        }, LinearLayout.LayoutParams(-2, dp(44)).apply { topMargin = dp(14) })
        container.addView(content, FrameLayout.LayoutParams(-1, -1))
    }

    private fun appendMessages(messages: List<DecryptedChatMessage>) {
        val knownIds = displayedMessages.mapTo(mutableSetOf()) { it.message.id }
        messages.forEach { message ->
            if (knownIds.add(message.message.id)) displayedMessages += message
        }
    }

    private data class RenderedTimelineRow(val state: Any?, val view: View)

    private data class BubbleMessage(
        val id: String,
        val own: Boolean,
        val text: String,
        val createdAt: String,
        val verificationFailed: Boolean = false,
        val untrustedIdentity: Boolean = false,
        val delivery: DeliveryState? = null,
        val status: DeliveryState? = null,
        val attachmentIds: List<String> = emptyList(),
        val pendingUpload: String? = null,
        val transaction: PurchaseTransaction? = null,
        val marketplaceEvent: MarketplaceEvent? = null,
        val pickupAppointment: PickupAppointment? = null,
        val pickupLocation: SharedPickupLocation? = null,
        val listingEnquiry: ChatListingEnquiry? = null,
        val productReply: ChatProductReply? = null
    )

    private data class OptimisticChatMessage(
        val id: String,
        val conversationId: String,
        val text: String,
        val createdAt: String,
        var expectedSafetyNumber: String?,
        var delivery: DeliveryState = DeliveryState.SENDING,
        var prepared: PreparedChatMessage? = null,
        val images: MutableList<PendingImage> = mutableListOf(),
        val productReply: ChatProductReply? = null,
        var deliveryAttempt: Int = 0,
        var nextRetryAtMillis: Long = 0L,
        var uploadingImageNumber: Int = 0,
        var uploadProgressPercent: Int? = null,
        var sendJob: Job? = null
    )

    private data class PendingImage(
        val id: String,
        val mediaType: String,
        val bytes: ByteArray,
        val bitmap: Bitmap,
        var request: ChatAttachmentRequest? = null,
        var uploaded: Boolean = false
    )

    @Serializable
    private data class StoredChatOutbox(
        val pending: List<StoredPendingMessage> = emptyList(),
        val drafts: List<StoredChatDraft> = emptyList()
    )

    @Serializable
    private data class StoredPendingMessage(
        val id: String,
        val conversationId: String,
        val text: String,
        val createdAt: String,
        val expectedSafetyNumber: String? = null,
        val deliveryAttempt: Int,
        val nextRetryAtMillis: Long,
        val prepared: PreparedChatMessage? = null,
        val images: List<StoredChatImage> = emptyList(),
        val productReply: ChatProductReply? = null
    )

    @Serializable
    private data class StoredChatDraft(
        val conversationId: String, val text: String, val images: List<StoredChatImage> = emptyList(),
        val productReply: ChatProductReply? = null
    )

    @Serializable
    private data class StoredChatImage(
        val id: String,
        val mediaType: String,
        val fileName: String,
        val uploaded: Boolean,
        val requestFileName: String? = null
    )

    private enum class DeliveryState { WAITING, SENDING, SENT, DELIVERED, READ, FAILED }

    @Serializable
    private data class PrivatePickupPointContent(
        val latitude: Double,
        val longitude: Double,
        val title: String,
        val address: String = "",
        val instructions: String = ""
    )

    private inner class MiniMapPreview : View(activity) {
        private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 255, 255)
            strokeWidth = dp(5).toFloat()
            style = Paint.Style.STROKE
        }
        private val minorRoadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(224, 231, 220)
            strokeWidth = dp(2).toFloat()
            style = Paint.Style.STROKE
        }
        private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GREEN; style = Paint.Style.FILL }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(Color.rgb(231, 238, 226))
            for (index in 1..5) {
                val x = width * index / 6f
                val y = height * index / 6f
                canvas.drawLine(x, 0f, x + dp(14), height.toFloat(), minorRoadPaint)
                canvas.drawLine(0f, y, width.toFloat(), y - dp(8), minorRoadPaint)
            }
            canvas.drawLine(width * 0.12f, height * 0.75f, width * 0.86f, height * 0.24f, roadPaint)
            canvas.drawLine(width * 0.24f, height * 0.1f, width * 0.7f, height * 0.9f, roadPaint)
            canvas.drawCircle(width / 2f, height / 2f, dp(9).toFloat(), pointPaint)
            pointPaint.color = Color.WHITE
            canvas.drawCircle(width / 2f, height / 2f, dp(3).toFloat(), pointPaint)
            pointPaint.color = GREEN
        }
    }

    private enum class ConversationFilter(val label: String) {
        ALL("All"), BUYING("Buying"), SELLING("Selling")
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun outlined(color: Int, radius: Int, stroke: Int) = rounded(color, radius).apply {
        setStroke(dp(1), stroke)
    }

    private inner class ChatWallpaper : android.graphics.drawable.Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(canvas: Canvas) {
            val saved = canvas.save()
            canvas.clipRect(bounds)
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            val width = bounds.width().toFloat()
            val height = dp(62).toFloat()
            canvas.drawColor(Color.WHITE)
            paint.shader = LinearGradient(0f, 0f, 0f, height,
                intArrayOf(Color.rgb(211, 245, 207), Color.WHITE), null, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, width, height, paint)
            paint.shader = LinearGradient(0f, 0f, 0f, height,
                Color.argb(120, 99, 186, 104), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            canvas.drawPath(Path().apply {
                moveTo(0f, 0f); lineTo(width, 0f); lineTo(width, dp(12).toFloat())
                cubicTo(width * 0.7f, dp(65).toFloat(), width * 0.4f, -dp(18).toFloat(), 0f, dp(23).toFloat())
                close()
            }, paint)
            paint.shader = LinearGradient(0f, 0f, 0f, height,
                Color.argb(90, 112, 194, 115), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            canvas.drawPath(Path().apply {
                moveTo(0f, dp(6).toFloat())
                cubicTo(width * 0.28f, -dp(32).toFloat(), width * 0.65f, dp(55).toFloat(), width, 0f)
                lineTo(width, dp(27).toFloat())
                cubicTo(width * 0.58f, -dp(15).toFloat(), width * 0.23f, dp(70).toFloat(), 0f, dp(35).toFloat())
                close()
            }, paint)
            paint.shader = null
            canvas.restoreToCount(saved)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: android.graphics.ColorFilter?) { paint.colorFilter = filter }
        @Deprecated("Deprecated in Android")
        override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private companion object {
        const val GREEN = 0xFF007D22.toInt()
        const val PALE_GREEN = 0xFFE5FFD6.toInt()
        const val SURFACE = 0xFFFFFFFF.toInt()
        const val INK = 0xFF111511.toInt()
        const val BORDER = 0xFFE5E7E9.toInt()
        const val MUTED = 0xFF6F7580.toInt()
        const val MAX_MESSAGE_CHARS = 4_000
        const val MAX_ATTACHMENTS_PER_MESSAGE = 6
        const val MAX_IMAGE_BYTES = 2_000_000
        const val MAX_CACHED_CHAT_IMAGES = 12
        const val POLL_INTERVAL_MS = 5_000L
        const val PRESENCE_HEARTBEAT_MS = 25_000L
        const val SAFETY_PREFERENCES = "herebuy_chat_safety_numbers"
        const val CHAT_NOTIFICATION_PREFERENCES = "herebuy_chat_notification_preferences"
        const val CHAT_PREFERENCES = "herebuy_chat_phase2"
        const val SHOW_CHAT_PREVIEWS = "show_previews"
        const val REQUEST_GALLERY = 8201
        const val REQUEST_CAMERA = 8202
    }
}
