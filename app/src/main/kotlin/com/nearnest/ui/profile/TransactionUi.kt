package com.nearnest.ui.profile

import com.nearnest.R
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.util.Base64
import android.view.View
import android.widget.*
import com.nearnest.data.remote.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.time.OffsetDateTime
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Native compact transaction cards shared by chat and Profile. */
class TransactionUi(private val activity: Activity, private val userId: String,
    private val onChanged: () -> Unit = {}, private val openConversation: (String) -> Unit = {}) {
    private val repository = TransactionRepository()
    private val chat by lazy { ChatRepository(activity) }
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val busy = mutableSetOf<String>()
    private val expandedCards = mutableSetOf<String>()
    private var historyDialog: AlertDialog? = null
    private var detailsDialog: AlertDialog? = null
    private var reloadHistory: (() -> Unit)? = null
    private var reloadDetails: (() -> Unit)? = null
    fun refreshOpenViews() { reloadHistory?.invoke(); reloadDetails?.invoke() }
    fun dispose() { historyDialog?.dismiss(); detailsDialog?.dismiss(); scope.cancel() }
    private val green = activity.getColor(com.nearnest.R.color.hb_deep_emerald)
    private val preferences = activity.getSharedPreferences("transaction-actions:$userId", Activity.MODE_PRIVATE)
    private fun dp(n: Int) = (n * activity.resources.displayMetrics.density).toInt()
    private fun text(value: String, bold: Boolean = false) = TextView(activity).apply {
        text = value; textSize = 14f; setTextColor(activity.getColor(com.nearnest.R.color.hb_text_primary)); setPadding(0, dp(5), 0, dp(5))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun button(title: String, block: () -> Unit) = Button(activity).apply {
        text = title; isAllCaps = false; setTextColor(green); setOnClickListener { block() }
    }
    private fun date(value: String?): String = value?.let {
        runCatching { OffsetDateTime.parse(it).atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a")) }
            .getOrElse { _ -> runCatching { LocalDateTime.parse(it).format(DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a")) }.getOrDefault(it) }
    } ?: "Pending"
    private fun summary(t: PurchaseTransaction) = "${t.product.title}\n${MarketplaceMoney.formatQuantity(t.quantity, t.quantityUnit)}\nAgreed total: ${MarketplaceMoney.formatMinor(t.agreedTotalMinor, t.currencyCode, t.currencyExponent)}"
    fun card(t: PurchaseTransaction, compact: Boolean = false): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply { setColor(activity.getColor(com.nearnest.R.color.hb_card_background)); cornerRadius = dp(16).toFloat(); setStroke(dp(1), activity.getColor(com.nearnest.R.color.hb_border)) }
        addView(text(if (t.status == "COMPLETED") "\u2713 Transaction Completed" else "Transaction · ${t.status.lowercase().replace('_', ' ')}", true).apply { setTextColor(green) })
        t.product.photoUrls.firstOrNull()?.let { source ->
            val photo = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; contentDescription = t.product.title }
            addView(photo, LinearLayout.LayoutParams(dp(54), dp(54)))
            scope.launch {
                val bitmap = withContext(Dispatchers.IO) { runCatching {
                    // Listing photos in this app are size-limited data URLs. Never load arbitrary URLs here.
                    if (!source.startsWith("data:image/") || source.length > 8_000_000) return@runCatching null
                    val bytes = Base64.decode(source.substringAfter(','), Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 4 })
                }.getOrNull() }
                photo.setImageBitmap(bitmap)
            }
        }
        addView(text(summary(t), true))
        addView(text("${if (t.buyerId == userId) "Seller: ${t.sellerName}" else "Buyer: ${t.buyerName}"}\nBuyer collection: ${date(t.buyerConfirmedAt)}\nSeller handover: ${date(t.sellerConfirmedAt)}"))
        if (t.completedAt != null) addView(text("Completed ${date(t.completedAt)}"))
        addView(text("Reference: ${t.id}"))
        if (t.canConfirm(userId)) addView(button(if (t.buyerId == userId) "Confirm Product Received" else "Confirm Product Handed Over") {
            AlertDialog.Builder(activity).setTitle("Confirm physical handover")
                .setMessage("${summary(t)}\n\nConfirm only after physically ${if (t.buyerId == userId) "receiving" else "handing over"} this product. Both participants must confirm. NearNest does not verify payment.")
                .setNegativeButton("Not yet", null).setPositiveButton("Confirm") { _, _ -> submit(t, t.confirmationAction(userId), this) }.show()
        })
        if (t.canCancel(userId)) addView(button("Cancel transaction") {
            val choices = arrayOf("No reason", "Changed plans", "Product unavailable", "Agreed with participant", "Other")
            val reasons = arrayOf(null, "CHANGED_PLANS", "UNAVAILABLE", "AGREED_WITH_PARTICIPANT", "OTHER")
            var selected = 0
            AlertDialog.Builder(activity).setTitle("Cancel transaction?")
                .setSingleChoiceItems(choices, 0) { _, which -> selected = which }
                .setNegativeButton("Keep transaction", null).setPositiveButton("Cancel transaction") { _, _ -> submit(t, "cancel", this, reason = reasons[selected]) }.show()
        })
        if (t.status in setOf("ACTIVE", "AWAITING_CONFIRMATION", "COMPLETED") && t.issues.none { it.resolvedAt == null }) addView(button("Report an issue") {
            val labels = arrayOf("Buyer did not arrive", "Seller was unavailable", "Product was not received", "Product was not as described", "Quantity mismatch", "Payment disagreement", "Other")
            val codes = arrayOf("BUYER_NO_SHOW", "SELLER_UNAVAILABLE", "NOT_RECEIVED", "NOT_AS_DESCRIBED", "QUANTITY_MISMATCH", "PAYMENT_DISAGREEMENT", "OTHER")
            AlertDialog.Builder(activity).setTitle("Report transaction issue").setItems(labels) { _, which ->
                val description = EditText(activity).apply {
                    hint = "Optional private description (encrypted)"; maxLines = 4
                    filters = arrayOf(android.text.InputFilter.LengthFilter(2000))
                }
                AlertDialog.Builder(activity).setTitle(labels[which])
                    .setMessage("Submit this issue for review? Inventory remains protected. Private descriptions are visible only to you and the other participant.")
                    .setView(description).setNegativeButton("Back", null)
                    .setPositiveButton("Submit report") { _, _ -> submit(t, "issues", this, category = codes[which], description = description.text.toString().trim().ifBlank { null }) }.show()
            }.show()
        })
        addView(button("View Transaction Details") { details(t.id) })
        if (compact) {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                setColor(activity.getColor(R.color.hb_card_background)); cornerRadius = dp(14).toFloat()
                setStroke(dp(1), activity.getColor(R.color.hb_border))
            }
            val secondary = (0 until childCount).map { getChildAt(it) }.filter {
                it is TextView && it !is Button && (it.text.toString().startsWith("Seller:") ||
                    it.text.toString().startsWith("Buyer:") || it.text.toString().startsWith("Completed ") ||
                    it.text.toString().startsWith("Reference:"))
            }
            val photo = (0 until childCount).map { getChildAt(it) }.filterIsInstance<ImageView>().firstOrNull()
            val product = (0 until childCount).map { getChildAt(it) }.filterIsInstance<TextView>()
                .firstOrNull { it !is Button && it.text.toString() == summary(t) }
            if (product != null) {
                val index = indexOfChild(product)
                removeView(product)
                photo?.let { removeView(it) }
                product.setTextColor(activity.getColor(R.color.hb_text_primary))
                val row = LinearLayout(activity).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
                photo?.let {
                    row.addView(it, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) })
                }
                row.addView(product, LinearLayout.LayoutParams(0, -2, 1f))
                addView(row, minOf(index, childCount))
            }
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child is TextView) {
                    child.setPadding(0, dp(2), 0, dp(2))
                    child.textSize = 12f
                    child.setTextColor(activity.getColor(when {
                        child is Button -> R.color.hb_deep_emerald
                        i == 0 && t.status == "COMPLETED" -> R.color.hb_completed_text
                        i == 0 && t.status in setOf("CANCELLED", "EXPIRED", "DISPUTED") -> R.color.hb_inactive_text
                        i == 0 -> R.color.hb_offer_heading
                        else -> R.color.hb_text_secondary
                    }))
                    if (child is Button) {
                        child.backgroundTintList = null
                        child.background = GradientDrawable().apply {
                            setColor(Color.TRANSPARENT); cornerRadius = dp(12).toFloat()
                            setStroke(dp(1), activity.getColor(R.color.hb_primary_emerald))
                        }
                    }
                }
            }
            val toggle = text("").apply {
                textSize = 12f; minHeight = dp(36); setTextColor(activity.getColor(R.color.hb_deep_emerald))
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            fun updateDetails() {
                val expanded = t.id in expandedCards
                secondary.forEach { it.visibility = if (expanded) View.VISIBLE else View.GONE }
                toggle.text = if (expanded) "Hide summary details ⌃" else "View summary details ›"
            }
            toggle.setOnClickListener {
                if (!expandedCards.add(t.id)) expandedCards.remove(t.id)
                updateDetails()
            }
            addView(toggle)
            updateDetails()
        }
    }
    private fun submit(t: PurchaseTransaction, action: String, source: LinearLayout, reason: String? = null, category: String? = null, description: String? = null) {
        if (!busy.add(t.id)) return
        for (i in 0 until source.childCount) source.getChildAt(i).isEnabled = false
        val token = AuthRepository(activity).getAccessToken() ?: run { busy.remove(t.id); for (i in 0 until source.childCount) source.getChildAt(i).isEnabled = true; return }
        // Persist uncertain cancellation choice so retries retain the same request body.
        val reasonKey = "${t.id}:$action:reason"
        val stableReason = if (preferences.contains(reasonKey)) preferences.getString(reasonKey, "")?.ifBlank { null }
            else reason.also { preferences.edit().putString(reasonKey, it ?: "").commit() }
        scope.launch {
            try {
                val envelope = description?.let {
                    val conversation = chat.getConversation(token, t.conversationId)
                    val identity = chat.ensureIdentity(token, userId)
                    val pinned = activity.getSharedPreferences("herebuy_chat_safety_numbers", Activity.MODE_PRIVATE)
                        .getString("$userId:${conversation.peerId}", null)
                        ?: throw IllegalStateException("Open this conversation to set up encryption before adding a private description. You can submit a category without a description.")
                    val prepared = chat.prepareText(token, userId, identity, conversation,
                        json.encodeToString(TransactionPrivateIssue(t.id, category!!, it)), pinned)
                    prepared.request.let { request -> EncryptedChatEnvelope(request.id, request.recipientId,
                        request.senderKeyVersion, request.recipientKeyVersion, request.ciphertextForSender,
                        request.ciphertextForRecipient, request.signature) }
                }
                val issueKeyName = "${t.id}:issue:$category"
                val issueKey = if (action == "issues") preferences.getString(issueKeyName, null)
                    ?: java.util.UUID.randomUUID().toString().also { preferences.edit().putString(issueKeyName, it).commit() }
                    else null
                val updated = repository.action(token, t.id, action, stableReason, category, envelope, issueKey)
                if (issueKey != null) preferences.edit().remove(issueKeyName).apply()
                preferences.edit().remove(reasonKey).apply()
                source.removeAllViews(); source.addView(card(updated)); onChanged()
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                Toast.makeText(activity, error.localizedMessage ?: "Could not update transaction. Please try again.", Toast.LENGTH_LONG).show()
                runCatching { repository.details(token, t.id) }.onSuccess { source.removeAllViews(); source.addView(card(it)); onChanged() }
            } finally {
                busy.remove(t.id)
                for (i in 0 until source.childCount) source.getChildAt(i).isEnabled = true
            }
        }
    }
    fun details(id: String) {
        detailsDialog?.dismiss()
        val token = AuthRepository(activity).getAccessToken() ?: return
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12)); addView(text("Loading transaction…")) }
        val dialog = AlertDialog.Builder(activity).setTitle("Transaction details").setView(ScrollView(activity).apply { isVerticalScrollBarEnabled = false; addView(content) }).setNegativeButton("Close", null).create()
        detailsDialog = dialog
        dialog.show()
        var job: Job? = null
        fun load() {
            job?.cancel()
            job = scope.launch {
                try {
                    val t = repository.details(token, id)
                    if (!dialog.isShowing) return@launch
                    content.removeAllViews()
                    content.addView(text(summary(t), true)); content.addView(text(t.product.description))
                    content.addView(text("Buyer: ${t.buyerName}\nSeller: ${t.sellerName}\nStatus: ${t.status}\nReference: ${t.id}"))
                    content.addView(text("Physical handover confirmation only. Payment is arranged independently and is not verified by NearNest."))
                    t.cancellationReason?.let { content.addView(text("Cancellation reason: ${it.lowercase().replace('_', ' ')}")) }
                    t.timeline.forEach { content.addView(text("${date(it.createdAt)} · ${it.action.replace('-', ' ')}${it.detail?.let { d -> " · $d" } ?: ""}")) }
                    t.issues.forEach { issue ->
                        content.addView(text("Issue: ${issue.category.lowercase().replace('_', ' ')} - ${if (issue.resolvedAt == null) "Under review" else "Resolved ${date(issue.resolvedAt)}"}"))
                        issue.encryptedDescription?.let { envelope ->
                            val line = text("Decrypting private description..."); content.addView(line)
                            try {
                                val conversation = chat.getConversation(token, t.conversationId)
                                val plain = chat.decryptStructuredPayload(token, userId, conversation, envelope.id,
                                    issue.reporterId!!, envelope.senderKeyVersion, envelope.recipientKeyVersion,
                                    envelope.ciphertextForSender, envelope.ciphertextForRecipient, envelope.signature, issue.createdAt)
                                val privateIssue = json.decodeFromString<TransactionPrivateIssue>(plain)
                                require(privateIssue.transactionId == t.id && privateIssue.category == issue.category)
                                line.text = privateIssue.description
                            } catch (cancelled: CancellationException) { throw cancelled
                            } catch (_: Exception) { line.text = "Private description unavailable. Verify chat security to read it." }
                        }
                    }
                    t.pickups.forEach { content.addView(text("Pickup: ${date(it.scheduledAt)} · ${it.status}")) }
                    content.addView(button("Open Conversation") { dialog.dismiss(); historyDialog?.dismiss(); openConversation(t.conversationId) })
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) { content.removeAllViews(); content.addView(text(error.localizedMessage ?: "Could not load transaction")); content.addView(button("Try again") { dialog.dismiss(); details(id) }) }
            }
        }
        reloadDetails = { if (dialog.isShowing) load() }
        dialog.setOnDismissListener { job?.cancel(); reloadDetails = null; detailsDialog = null }
        load()
    }
    fun history() {
        historyDialog?.dismiss()
        var role = "purchases"; var filter: String? = null; var offset = 0; var generation = 0
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(12)) }
        val tabs = LinearLayout(activity); val filters = Spinner(activity)
        val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val more = button("Load more") {}
        content.addView(tabs); content.addView(filters)
        content.addView(ScrollView(activity).apply { isVerticalScrollBarEnabled = false; addView(rows) }, LinearLayout.LayoutParams(-1, dp(390)))
        content.addView(more)
        val dialog = AlertDialog.Builder(activity).setTitle("Transactions").setView(content).setNegativeButton("Close", null).create()
        historyDialog = dialog
        fun load(reset: Boolean) {
            dialog.setTitle("Transactions - ${role.replaceFirstChar { it.uppercase() }}")
            if (reset) { offset = 0; generation++; rows.removeAllViews(); rows.addView(text("Loading…")) }
            val version = generation; val requestedOffset = offset
            val token = AuthRepository(activity).getAccessToken() ?: return
            more.isEnabled = false
            scope.launch {
                try {
                    val page = repository.history(token, role, filter, requestedOffset)
                    if (version != generation || !dialog.isShowing) return@launch
                    if (requestedOffset == 0) rows.removeAllViews()
                    if (page.items.isEmpty() && offset == 0) rows.addView(text("No transactions in this view."))
                    page.items.forEach { t -> rows.addView(card(t), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }) }
                    offset += page.items.size; more.visibility = if (page.hasMore) View.VISIBLE else View.GONE
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) {
                    if (version != generation) return@launch
                    if (requestedOffset == 0) rows.removeAllViews()
                    rows.addView(text(error.localizedMessage ?: "Could not load transactions")); more.text = "Try again"; more.visibility = View.VISIBLE
                } finally { if (version == generation) more.isEnabled = true }
            }
        }
        tabs.addView(button("Purchases") { role = "purchases"; load(true) }, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(button("Sales") { role = "sales"; load(true) }, LinearLayout.LayoutParams(0, -2, 1f))
        filters.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, arrayOf("All", "Active", "Completed", "Cancelled", "Disputed", "Expired"))
        filters.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { filter = arrayOf(null, "ACTIVE", "COMPLETED", "CANCELLED", "DISPUTED", "EXPIRED")[position]; if (dialog.isShowing) load(true) }
        }
        more.setOnClickListener { load(false) }
        dialog.show(); load(true)
        reloadHistory = { if (dialog.isShowing) load(true) }
        dialog.setOnDismissListener { generation++; reloadHistory = null; historyDialog = null }
    }
}
