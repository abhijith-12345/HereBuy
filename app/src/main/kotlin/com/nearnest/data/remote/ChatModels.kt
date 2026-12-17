package com.nearnest.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ChatKeyRegistrationRequest(
    @SerialName("key_version") val keyVersion: Int,
    @SerialName("encryption_public_key") val encryptionPublicKey: String,
    @SerialName("signing_public_key") val signingPublicKey: String
)

@Serializable
data class ChatPublicKey(
    @SerialName("key_version") val keyVersion: Int,
    @SerialName("encryption_public_key") val encryptionPublicKey: String,
    @SerialName("signing_public_key") val signingPublicKey: String,
    @SerialName("created_at") val createdAt: String
)

@Serializable
data class ChatKeyList(
    @SerialName("user_id") val userId: String,
    val keys: List<ChatPublicKey>
)

@Serializable
data class ChatConversationRequest(
    @SerialName("recipient_id") val recipientId: String,
    @SerialName("listing_id") val listingId: String
)

@Serializable
data class ChatConversation(
    val id: String,
    @SerialName("peer_id") val peerId: String,
    @SerialName("peer_username") val peerUsername: String? = null,
    @SerialName("peer_display_name") val peerDisplayName: String,
    @SerialName("history_conversation_ids") val historyConversationIds: List<String> = emptyList(),
    @SerialName("listing_enquiries") val listingEnquiries: List<ChatListingEnquiry> = emptyList(),
    @SerialName("listing_id") val listingId: String?,
    @SerialName("listing_title") val listingTitle: String?,
    @SerialName("listing_price") val listingPrice: Double?,
    @SerialName("listing_price_minor_units") val listingPriceMinorUnits: Long? = null,
    @SerialName("listing_currency_code") val listingCurrencyCode: String? = null,
    @SerialName("listing_currency_exponent") val listingCurrencyExponent: Int? = null,
    @SerialName("listing_inventory_quantity") val listingInventoryQuantity: String? = null,
    @SerialName("listing_reserved_quantity") val listingReservedQuantity: String? = null,
    @SerialName("listing_available_quantity") val listingAvailableQuantity: String? = null,
    @SerialName("listing_quantity_unit") val listingQuantityUnit: String? = null,
    @SerialName("listing_status") val listingStatus: String?,
    @SerialName("listing_thumbnail") val listingThumbnail: String? = null,
    @SerialName("seller_id") val sellerId: String?,
    @SerialName("buyer_id") val buyerId: String?,
    @SerialName("unread_count") val unreadCount: Int = 0,
    @SerialName("blocked_by_me") val blockedByMe: Boolean = false,
    @SerialName("messaging_blocked") val messagingBlocked: Boolean = false,
    @SerialName("peer_read_message_id") val peerReadMessageId: String? = null,
    @SerialName("peer_read_message_created_at") val peerReadMessageCreatedAt: String? = null,
    @SerialName("peer_delivered_message_id") val peerDeliveredMessageId: String? = null,
    @SerialName("peer_delivered_message_created_at") val peerDeliveredMessageCreatedAt: String? = null,
    @SerialName("peer_online") val peerOnline: Boolean = false,
    @SerialName("peer_typing") val peerTyping: Boolean = false,
    @SerialName("peer_last_seen_at") val peerLastSeenAt: String? = null,
    @SerialName("latest_message") val latestMessage: ChatMessage? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class ChatListingEnquiry(
    val id: String,
    @SerialName("listing_id") val listingId: String,
    @SerialName("listing_title") val listingTitle: String,
    @SerialName("enquirer_id") val enquirerId: String,
    @SerialName("created_at") val createdAt: String
)

fun ChatConversation.containsHistory(id: String): Boolean = this.id == id || id in historyConversationIds

@Serializable
data class ChatMessageRequest(
    val id: String,
    @SerialName("recipient_id") val recipientId: String,
    @SerialName("sender_key_version") val senderKeyVersion: Int,
    @SerialName("recipient_key_version") val recipientKeyVersion: Int,
    @SerialName("ciphertext_for_sender") val ciphertextForSender: String,
    @SerialName("ciphertext_for_recipient") val ciphertextForRecipient: String,
    val signature: String,
    @SerialName("attachment_ids") val attachmentIds: List<String> = emptyList()
)

@Serializable
data class ChatMessage(
    val id: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("sender_id") val senderId: String,
    @SerialName("recipient_id") val recipientId: String,
    @SerialName("sender_key_version") val senderKeyVersion: Int,
    @SerialName("recipient_key_version") val recipientKeyVersion: Int,
    @SerialName("attachment_ids") val attachmentIds: List<String> = emptyList(),
    @SerialName("ciphertext_for_sender") val ciphertextForSender: String,
    @SerialName("ciphertext_for_recipient") val ciphertextForRecipient: String,
    val signature: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("delivered_at") val deliveredAt: String? = null,
    @SerialName("read_at") val readAt: String? = null,
    @SerialName("payload_available") val payloadAvailable: Boolean = true,
    @SerialName("payload_expired_at") val payloadExpiredAt: String? = null
)

@Serializable
data class ChatMessagesResponse(
    val messages: List<ChatMessage>,
    @SerialName("has_more") val hasMore: Boolean = false
)

@Serializable
data class DecryptedChatMessage(
    val message: ChatMessage,
    val text: String?,
    val verificationFailed: Boolean = false,
    val untrustedIdentity: Boolean = false,
    val attachmentIds: List<String> = emptyList(),
    val productReply: ChatProductReply? = null
)

@Serializable
data class PreparedChatMessage(
    val conversationId: String,
    val request: ChatMessageRequest
)

@Serializable
data class ChatMessageContent(
    val text: String = "",
    @SerialName("attachment_ids") val attachmentIds: List<String> = emptyList(),
    @SerialName("product_reply") val productReply: ChatProductReply? = null
)

@Serializable
data class ChatProductReply(
    @SerialName("listing_id") val listingId: String,
    val title: String,
    @SerialName("enquiry_id") val enquiryId: String? = null,
    @SerialName("price_minor_units") val priceMinorUnits: Long? = null,
    @SerialName("currency_code") val currencyCode: String = "INR",
    @SerialName("currency_exponent") val currencyExponent: Int = 2
)

@Serializable
data class ChatAttachmentRequest(
    val id: String,
    @SerialName("message_id") val messageId: String,
    @SerialName("recipient_id") val recipientId: String,
    @SerialName("sender_key_version") val senderKeyVersion: Int,
    @SerialName("recipient_key_version") val recipientKeyVersion: Int,
    @SerialName("media_type") val mediaType: String,
    @SerialName("size_bytes") val sizeBytes: Int,
    @SerialName("ciphertext_for_sender") val ciphertextForSender: String,
    @SerialName("ciphertext_for_recipient") val ciphertextForRecipient: String,
    val signature: String
)

@Serializable
data class ChatAttachment(
    val id: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("message_id") val messageId: String,
    @SerialName("sender_id") val senderId: String,
    @SerialName("recipient_id") val recipientId: String,
    @SerialName("sender_key_version") val senderKeyVersion: Int,
    @SerialName("recipient_key_version") val recipientKeyVersion: Int,
    @SerialName("media_type") val mediaType: String,
    @SerialName("size_bytes") val sizeBytes: Int,
    @SerialName("sender_ciphertext_sha256") val senderCiphertextSha256: String,
    @SerialName("recipient_ciphertext_sha256") val recipientCiphertextSha256: String,
    val ciphertext: String,
    val signature: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("payload_available") val payloadAvailable: Boolean = true,
    @SerialName("payload_expired_at") val payloadExpiredAt: String? = null
)

@Serializable
data class ChatPresenceSessionRequest(@SerialName("session_id") val sessionId: String, val active: Boolean)

@Serializable
data class ChatPresencePrivacyRequest(@SerialName("hide_presence") val hidePresence: Boolean)

@Serializable
data class ChatTypingRequest(val typing: Boolean)


@Serializable
data class MarketplaceOfferCreateRequest(
    @SerialName("idempotency_key") val idempotencyKey: String,
    val quantity: String,
    @SerialName("proposed_total_minor") val proposedTotalMinor: Long,
    @SerialName("listing_id") val listingId: String? = null
)

@Serializable
data class MarketplaceActionRequest(@SerialName("idempotency_key") val idempotencyKey: String)

@Serializable
data class MarketplaceOffer(
    val id: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("listing_id") val listingId: String? = null,
    @SerialName("listing_title_snapshot") val listingTitleSnapshot: String,
    @SerialName("creator_id") val creatorId: String,
    @SerialName("creator_display_name") val creatorDisplayName: String,
    @SerialName("recipient_id") val recipientId: String,
    @SerialName("predecessor_id") val predecessorId: String? = null,
    val quantity: String,
    @SerialName("quantity_unit") val quantityUnit: String,
    @SerialName("original_unit_price_minor") val originalUnitPriceMinor: Long,
    @SerialName("original_total_minor") val originalTotalMinor: Long,
    @SerialName("proposed_total_minor") val proposedTotalMinor: Long,
    @SerialName("currency_code") val currencyCode: String,
    @SerialName("currency_exponent") val currencyExponent: Int,
    val status: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class ProductReservation(
    val id: String,
    @SerialName("offer_id") val offerId: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("listing_id") val listingId: String? = null,
    @SerialName("listing_title_snapshot") val listingTitleSnapshot: String,
    @SerialName("buyer_id") val buyerId: String,
    @SerialName("seller_id") val sellerId: String,
    val quantity: String,
    @SerialName("quantity_unit") val quantityUnit: String,
    @SerialName("agreed_total_minor") val agreedTotalMinor: Long,
    @SerialName("currency_code") val currencyCode: String,
    @SerialName("currency_exponent") val currencyExponent: Int,
    val status: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("cancelled_at") val cancelledAt: String? = null,
    @SerialName("cancelled_by") val cancelledBy: String? = null
)

@Serializable
data class MarketplaceEvent(
    val id: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("event_type") val eventType: String,
    @SerialName("created_at") val createdAt: String,
    val offer: MarketplaceOffer? = null,
    val reservation: ProductReservation? = null
)

@Serializable
data class MarketplaceEventsResponse(val events: List<MarketplaceEvent>)

/** The marketplace event endpoint returns the current offer state for the whole chat thread. */
internal fun List<MarketplaceEvent>.pendingOffer(): MarketplaceOffer? =
    asReversed().firstNotNullOfOrNull { event -> event.offer?.takeIf { it.status == "PENDING" } }


@Serializable
data class EncryptedChatEnvelope(
    val id: String,
    @SerialName("recipient_id") val recipientId: String,
    @SerialName("sender_key_version") val senderKeyVersion: Int,
    @SerialName("recipient_key_version") val recipientKeyVersion: Int,
    @SerialName("ciphertext_for_sender") val ciphertextForSender: String,
    @SerialName("ciphertext_for_recipient") val ciphertextForRecipient: String,
    val signature: String
)

@Serializable
data class PickupProposalCreateRequest(
    @SerialName("idempotency_key") val idempotencyKey: String,
    @SerialName("scheduled_at") val scheduledAt: String,
    @SerialName("encrypted_payload") val encryptedPayload: EncryptedChatEnvelope,
    @SerialName("reschedule_of_id") val rescheduleOfId: String? = null
)

@Serializable
data class PickupAppointment(
    val id: String,
    @SerialName("reservation_id") val reservationId: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("listing_id") val listingId: String? = null,
    @SerialName("listing_title_snapshot") val listingTitleSnapshot: String,
    val quantity: String,
    @SerialName("quantity_unit") val quantityUnit: String,
    @SerialName("agreed_total_minor") val agreedTotalMinor: Long,
    @SerialName("currency_code") val currencyCode: String,
    @SerialName("currency_exponent") val currencyExponent: Int,
    @SerialName("creator_id") val creatorId: String,
    @SerialName("creator_display_name") val creatorDisplayName: String,
    @SerialName("recipient_id") val recipientId: String,
    @SerialName("reschedule_of_id") val rescheduleOfId: String? = null,
    @SerialName("scheduled_at") val scheduledAt: String,
    val status: String,
    @SerialName("payload_id") val payloadId: String,
    @SerialName("sender_key_version") val senderKeyVersion: Int,
    @SerialName("recipient_key_version") val recipientKeyVersion: Int,
    @SerialName("ciphertext_for_sender") val ciphertextForSender: String,
    @SerialName("ciphertext_for_recipient") val ciphertextForRecipient: String,
    val signature: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class PickupActionRequest(@SerialName("idempotency_key") val idempotencyKey: String)

@Serializable
data class ReservationExtensionCreateRequest(
    @SerialName("idempotency_key") val idempotencyKey: String,
    @SerialName("extension_hours") val extensionHours: Int
)

@Serializable
data class ReservationExtension(
    val id: String,
    @SerialName("reservation_id") val reservationId: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("requester_id") val requesterId: String,
    @SerialName("seller_id") val sellerId: String,
    @SerialName("requested_expires_at") val requestedExpiresAt: String,
    val status: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class SharedPickupLocationCreateRequest(
    @SerialName("idempotency_key") val idempotencyKey: String,
    val source: String,
    @SerialName("encrypted_payload") val encryptedPayload: EncryptedChatEnvelope
)

@Serializable
data class SharedPickupLocation(
    val id: String,
    @SerialName("reservation_id") val reservationId: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("listing_id") val listingId: String? = null,
    @SerialName("seller_id") val sellerId: String,
    val version: Int,
    val status: String,
    val source: String,
    @SerialName("payload_id") val payloadId: String? = null,
    @SerialName("sender_key_version") val senderKeyVersion: Int? = null,
    @SerialName("recipient_key_version") val recipientKeyVersion: Int? = null,
    @SerialName("ciphertext_for_sender") val ciphertextForSender: String? = null,
    @SerialName("ciphertext_for_recipient") val ciphertextForRecipient: String? = null,
    val signature: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("revoked_at") val revokedAt: String? = null
)

@Serializable
data class PrivatePickupPoint(
    val latitude: Double,
    val longitude: Double,
    @SerialName("pickup_area") val pickupArea: String
)


@Serializable
data class ChatReadRequest(@SerialName("message_id") val messageId: String)

@Serializable
data class ChatDeliveryAckRequest(@SerialName("durable_local_storage") val durableLocalStorage: Boolean)

@Serializable
data class ChatDeliveryBatchAckRequest(
    @SerialName("durable_local_storage") val durableLocalStorage: Boolean,
    @SerialName("message_ids") val messageIds: List<String>
)

@Serializable
data class ChatBlockRequest(val blocked: Boolean)

@Serializable
data class ChatReportRequest(val reason: String, val evidence: List<ChatReportEvidence> = emptyList())

@Serializable
data class ChatReportEvidence(
    @SerialName("message_id") val messageId: String,
    val text: String,
    @SerialName("attachment_ids") val attachmentIds: List<String> = emptyList()
)
