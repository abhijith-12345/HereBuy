package com.nearnest.ui.home

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.nearnest.data.remote.ApiUser
import com.nearnest.data.remote.AuthRepository
import com.nearnest.data.remote.ChatConversation
import com.nearnest.data.remote.ChatRepository
import com.nearnest.data.remote.DecryptedChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** End-to-end encrypted direct-message inbox and conversation view. */
class ChatScreen(
    private val activity: Activity,
    private val currentUser: ApiUser
) {
    private val repository = ChatRepository(activity)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val accessToken get() = AuthRepository(activity).getAccessToken()
    private val safetyPreferences = activity.getSharedPreferences(SAFETY_PREFERENCES, Activity.MODE_PRIVATE)

    private var root: LinearLayout? = null
    private var toolbar: LinearLayout? = null
    private var body: FrameLayout? = null
    private var messagesColumn: LinearLayout? = null
    private var messagesScroll: ScrollView? = null
    private var composer: LinearLayout? = null
    private var messageInput: EditText? = null
    private var sendButton: Button? = null
    private var currentConversation: ChatConversation? = null
    private var conversations: List<ChatConversation> = emptyList()
    private var displayedMessages = mutableListOf<DecryptedChatMessage>()
    private var identity: com.nearnest.data.remote.ChatLocalIdentity? = null
    private var activeSafetyNumber: String? = null
    private var peerKeyChanged = false
    private var peerKeyCheckUnavailable = false
    private var isVisible = false
    private var isResumed = false
    private var isRefreshing = false
    private var pollingJob: Job? = null

    fun createView(): LinearLayout {
        val screen = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(248, 250, 248))
        }
        root = screen
        toolbar = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setBackgroundColor(Color.WHITE)
        }
        body = FrameLayout(activity)
        messagesScroll = ScrollView(activity).apply {
            clipToPadding = false
            setPadding(dp(16), dp(12), dp(16), dp(16))
            visibility = View.GONE
        }
        messagesColumn = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        messagesScroll?.addView(messagesColumn, FrameLayout.LayoutParams(-1, -2))
        composer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
        }
        messageInput = EditText(activity).apply {
            hint = "Write a message"
            textSize = 15f
            setTextColor(Color.rgb(34, 48, 43))
            setHintTextColor(Color.rgb(135, 145, 138))
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = rounded(Color.rgb(244, 247, 244), dp(20))
            minHeight = dp(44)
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        sendButton = Button(activity).apply {
            text = "Send"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(GREEN, dp(18))
            stateListAnimator = null
            setOnClickListener { sendCurrentMessage() }
        }
        messageInput?.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendCurrentMessage()
                true
            } else false
        }
        composer?.addView(messageInput, LinearLayout.LayoutParams(0, -2, 1f))
        composer?.addView(sendButton, LinearLayout.LayoutParams(dp(72), dp(44)).apply { marginStart = dp(8) })

        body?.addView(messagesScroll, FrameLayout.LayoutParams(-1, -1))
        screen.addView(toolbar, LinearLayout.LayoutParams(-1, dp(64)))
        screen.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        screen.addView(composer, LinearLayout.LayoutParams(-1, -2))
        renderCurrentScreen()
        return screen
    }

    fun setVisible(visible: Boolean) {
        isVisible = visible
        if (!visible) {
            pollingJob?.cancel()
            pollingJob = null
            return
        }
        updatePolling()
        refreshInbox()
    }

    fun onResume() {
        isResumed = true
        updatePolling()
        if (isVisible) refreshInbox()
    }

    fun onPause() {
        isResumed = false
        pollingJob?.cancel()
        pollingJob = null
    }

    fun onDestroy() {
        pollingJob?.cancel()
        pollingJob = null
        scope.coroutineContext[Job]?.cancel()
        root = null
    }

    fun handleBackPressed(): Boolean {
        if (currentConversation == null) return false
        currentConversation = null
        displayedMessages.clear()
        renderCurrentScreen()
        refreshInbox()
        return true
    }

    fun startConversationWithUser(recipientId: String, listingId: String? = null) {
        val token = accessToken ?: return
        scope.launch {
            try {
                identity = repository.ensureIdentity(token, currentUser.id)
                val conversation = repository.createConversation(token, recipientId, listingId)
                conversations = (listOf(conversation) + conversations).distinctBy { it.id }
                openConversation(conversation)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Toast.makeText(activity, error.localizedMessage ?: "Could not start that chat.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refreshInbox() {
        if (!isVisible || isRefreshing) return
        val token = accessToken ?: run {
            renderStatus("Please sign in again to view your messages.")
            return
        }
        isRefreshing = true
        renderStatus("Preparing encrypted chats…")
        scope.launch {
            var ready = false
            try {
                identity = repository.ensureIdentity(token, currentUser.id)
                conversations = repository.getConversations(token)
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
        if (isRefreshing) return
        isRefreshing = true
        scope.launch {
            try {
                val keyCheckWasUnavailable = peerKeyCheckUnavailable
                checkConversationKey(activeToken, conversation)
                renderConversation()
                if (keyCheckWasUnavailable && !peerKeyCheckUnavailable && !peerKeyChanged) {
                    displayedMessages.clear()
                }
                val cursor = displayedMessages.lastOrNull()?.message?.id
                val newMessages = repository.getMessages(activeToken, conversation.id, cursor)
                if (newMessages.isNotEmpty()) {
                    val decrypted = repository.decryptMessages(activeToken, currentUser.id, conversation, newMessages)
                    val trustedMessages = if (peerKeyChanged || peerKeyCheckUnavailable) {
                        decrypted.map { item ->
                            if (item.message.senderId == conversation.peerId) {
                                item.copy(text = null, untrustedIdentity = true)
                            } else item
                        }
                    } else decrypted
                    appendMessages(trustedMessages)
                }
                renderConversation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (displayedMessages.isEmpty()) {
                    renderStatus(error.localizedMessage ?: "Could not load this conversation.")
                }
            } finally {
                isRefreshing = false
            }
        }
    }

    private fun updatePolling() {
        if (!isVisible || !isResumed || pollingJob?.isActive == true) return
        pollingJob = scope.launch {
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                if (currentConversation == null) refreshInbox() else refreshMessages()
            }
        }
    }

    private fun renderCurrentScreen() {
        if (currentConversation == null) renderConversationList() else renderConversation()
    }

    private fun renderConversationList() {
        val bar = toolbar ?: return
        bar.removeAllViews()
        bar.addView(
            label("Messages", 23f, Color.rgb(28, 42, 35), bold = true),
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        val newChat = Button(activity).apply {
            text = "New chat"
            isAllCaps = false
            textSize = 14f
            setTextColor(GREEN)
            background = rounded(Color.rgb(232, 244, 235), dp(18))
            stateListAnimator = null
            setOnClickListener { showNewChatDialog() }
        }
        bar.addView(newChat, LinearLayout.LayoutParams(-2, dp(42)))
        composer?.visibility = View.GONE
        messagesScroll?.visibility = View.GONE

        val container = body ?: return
        container.removeAllViews()
        val scroll = ScrollView(activity).apply {
            setPadding(dp(16), dp(12), dp(16), dp(20))
        }
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val description = label("Private conversations about local finds, with messages encrypted on your device.", 14f, MUTED)
        list.addView(description, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        if (conversations.isEmpty()) {
            val empty = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(34), dp(24), dp(34))
                background = rounded(Color.WHITE, dp(18))
            }
            empty.addView(label("No chats yet", 19f, Color.rgb(35, 51, 42), bold = true))
            empty.addView(label("Start a conversation with a neighbour by their username.", 14f, MUTED).apply {
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            list.addView(empty, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        } else {
            conversations.forEach { conversation ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(14), dp(16), dp(14))
                    background = rounded(Color.WHITE, dp(16))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { openConversation(conversation) }
                }
                row.addView(label(conversation.peerDisplayName, 16f, Color.rgb(32, 46, 37), bold = true))
                val subtitle = conversation.listingTitle?.let { "About $it · End-to-end encrypted" }
                    ?: "End-to-end encrypted"
                row.addView(label(subtitle, 13f, MUTED).apply { maxLines = 1 },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
                row.addView(label("Open to read messages", 13f, GREEN),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
            }
        }
        scroll.addView(list, FrameLayout.LayoutParams(-1, -2))
        container.addView(scroll, FrameLayout.LayoutParams(-1, -1))
    }

    private fun openConversation(conversation: ChatConversation) {
        val token = accessToken ?: return
        currentConversation = conversation
        displayedMessages.clear()
        activeSafetyNumber = null
        peerKeyChanged = false
        peerKeyCheckUnavailable = true
        renderConversation()
        scope.launch {
            try {
                identity = repository.ensureIdentity(token, currentUser.id)
                checkConversationKey(token, conversation)
                renderConversation()
                refreshMessages(token)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = error.localizedMessage ?: "Could not open this chat."
                Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                renderStatus(message)
            }
        }
    }

    private fun renderConversation() {
        val conversation = currentConversation ?: return
        val bar = toolbar ?: return
        bar.removeAllViews()
        val back = TextView(activity).apply {
            text = "‹"
            textSize = 34f
            gravity = Gravity.CENTER
            setTextColor(GREEN)
            contentDescription = "Back to messages"
            setOnClickListener { handleBackPressed() }
        }
        bar.addView(back, LinearLayout.LayoutParams(dp(40), dp(44)))
        val titleColumn = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        titleColumn.addView(label(conversation.peerDisplayName, 17f, Color.rgb(28, 42, 35), bold = true))
        titleColumn.addView(
            label(
                when {
                    peerKeyChanged -> "Security key changed · verify before chatting"
                    peerKeyCheckUnavailable -> "Could not verify key · chatting paused"
                    else -> "End-to-end encrypted · verify key"
                },
                12f,
                if (peerKeyChanged || peerKeyCheckUnavailable) Color.rgb(185, 65, 45) else GREEN
            )
        )
        bar.addView(titleColumn, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
        val verify = TextView(activity).apply {
            text = "Verify"
            textSize = 13f
            setTextColor(GREEN)
            contentDescription = "Verify chat safety number"
            setPadding(dp(8), dp(10), dp(4), dp(10))
            setOnClickListener { showSafetyNumber(conversation) }
        }
        bar.addView(verify, LinearLayout.LayoutParams(-2, dp(42)))
        val reset = Button(activity).apply {
            text = "Inbox"
            isAllCaps = false
            textSize = 13f
            setTextColor(MUTED)
            background = null
            setOnClickListener { handleBackPressed() }
        }
        bar.addView(reset, LinearLayout.LayoutParams(-2, dp(42)))

        messagesScroll?.visibility = View.VISIBLE
        composer?.visibility = View.VISIBLE
        sendButton?.isEnabled = !peerKeyChanged && !peerKeyCheckUnavailable
        body?.let { container ->
            container.removeAllViews()
            messagesScroll?.let { container.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        }
        renderMessageBubbles()
    }

    private fun renderMessageBubbles() {
        val column = messagesColumn ?: return
        column.removeAllViews()
        if (displayedMessages.isEmpty()) {
            column.addView(label("Messages are encrypted before they leave this device.", 13f, MUTED).apply {
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(-1, dp(56)))
            return
        }
        displayedMessages.forEach { item ->
            val isOwnMessage = item.message.senderId == currentUser.id
            val text = when {
                item.untrustedIdentity -> "Message hidden until the changed safety number is verified."
                item.verificationFailed -> "Message signature could not be verified."
                item.text == null -> "This message cannot be decrypted on this device."
                else -> item.text
            }
            val bubble = TextView(activity).apply {
                this.text = text
                textSize = 15f
                setTextColor(if (isOwnMessage) Color.WHITE else Color.rgb(38, 48, 41))
                setPadding(dp(13), dp(10), dp(13), dp(10))
                background = rounded(
                    if (isOwnMessage) GREEN else Color.WHITE,
                    dp(16)
                )
                maxWidth = (activity.resources.displayMetrics.widthPixels * 0.76f).toInt()
            }
            val row = LinearLayout(activity).apply {
                gravity = if (isOwnMessage) Gravity.END else Gravity.START
                addView(bubble, LinearLayout.LayoutParams(-2, -2))
            }
            column.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        messagesScroll?.post { messagesScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun sendCurrentMessage() {
        val conversation = currentConversation ?: return
        if (peerKeyChanged || peerKeyCheckUnavailable) {
            Toast.makeText(activity, "Verify the new safety number before sending messages.", Toast.LENGTH_LONG).show()
            return
        }
        val activeIdentity = identity ?: run {
            refreshInbox()
            return
        }
        val token = accessToken ?: return
        val text = messageInput?.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        if (text.length > MAX_MESSAGE_CHARS) {
            Toast.makeText(activity, "Messages can be up to $MAX_MESSAGE_CHARS characters.", Toast.LENGTH_SHORT).show()
            return
        }
        sendButton?.isEnabled = false
        scope.launch {
            try {
                checkConversationKey(token, conversation)
                renderConversation()
                if (peerKeyChanged || peerKeyCheckUnavailable) {
                    throw com.nearnest.data.remote.ChatCryptoManager.ChatCryptoException(
                        "Verify the current safety number before sending messages."
                    )
                }
                val sent = repository.sendText(token, currentUser.id, activeIdentity, conversation, text)
                appendMessages(repository.decryptMessages(token, currentUser.id, conversation, listOf(sent)))
                messageInput?.setText("")
                renderConversation()
                conversations = repository.getConversations(token)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Toast.makeText(activity, error.localizedMessage ?: "Message could not be sent.", Toast.LENGTH_LONG).show()
            } finally {
                sendButton?.isEnabled = !peerKeyChanged && !peerKeyCheckUnavailable
            }
        }
    }

    private fun showNewChatDialog() {
        val input = EditText(activity).apply {
            hint = "Username"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(activity)
            .setTitle("New encrypted chat")
            .setMessage("Enter the other person's HereBuy username.")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue", null)
            .create()
            .also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val username = input.text.toString().trim().removePrefix("@")
                        if (username.isBlank()) {
                            input.error = "Enter a username"
                            return@setOnClickListener
                        }
                        val token = accessToken ?: return@setOnClickListener
                        dialog.dismiss()
                        scope.launch {
                            try {
                                val peer = repository.findUser(token, username)
                                val conversation = repository.createConversation(token, peer.id)
                                conversations = (listOf(conversation) + conversations).distinctBy { it.id }
                                openConversation(conversation)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                Toast.makeText(activity, error.localizedMessage ?: "Could not start that chat.", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                dialog.show()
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
                            safetyPreferences.edit().putString(conversation.peerId, number).apply()
                            peerKeyChanged = false
                            displayedMessages.clear()
                            renderConversation()
                            refreshMessages(token)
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
            activeSafetyNumber = number
            val previous = safetyPreferences.getString(conversation.peerId, null)
            if (previous == null) {
                safetyPreferences.edit().putString(conversation.peerId, number).apply()
                peerKeyChanged = false
            } else {
                peerKeyChanged = previous != number
            }
            peerKeyCheckUnavailable = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            activeSafetyNumber = null
            peerKeyCheckUnavailable = true
        }
    }

    private fun renderStatus(message: String) {
        val container = body ?: return
        container.removeAllViews()
        val status = label(message, 15f, MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(dp(30), dp(20), dp(30), dp(20))
        }
        container.addView(status, FrameLayout.LayoutParams(-1, -1))
    }

    private fun appendMessages(messages: List<DecryptedChatMessage>) {
        val knownIds = displayedMessages.mapTo(mutableSetOf()) { it.message.id }
        messages.forEach { message ->
            if (knownIds.add(message.message.id)) displayedMessages += message
        }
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

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private companion object {
        const val GREEN = 0xFF147A43.toInt()
        const val MUTED = 0xFF78857C.toInt()
        const val MAX_MESSAGE_CHARS = 4_000
        const val POLL_INTERVAL_MS = 5_000L
        const val SAFETY_PREFERENCES = "herebuy_chat_safety_numbers"
    }
}
