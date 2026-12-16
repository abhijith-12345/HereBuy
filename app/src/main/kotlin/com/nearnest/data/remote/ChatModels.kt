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
data class ChatUserLookupRequest(val username: String)

@Serializable
data class ChatContact(
    val id: String,
    val username: String? = null,
    @SerialName("display_name") val displayName: String
)

@Serializable
data class ChatConversationRequest(
    @SerialName("recipient_id") val recipientId: String,
    @SerialName("listing_id") val listingId: String? = null
)

@Serializable
data class ChatConversation(
    val id: String,
    @SerialName("peer_id") val peerId: String,
    @SerialName("peer_username") val peerUsername: String? = null,
    @SerialName("peer_display_name") val peerDisplayName: String,
    @SerialName("listing_id") val listingId: String? = null,
    @SerialName("listing_title") val listingTitle: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class ChatMessageRequest(
    val id: String,
    @SerialName("recipient_id") val recipientId: String,
    @SerialName("sender_key_version") val senderKeyVersion: Int,
    @SerialName("recipient_key_version") val recipientKeyVersion: Int,
    @SerialName("ciphertext_for_sender") val ciphertextForSender: String,
    @SerialName("ciphertext_for_recipient") val ciphertextForRecipient: String,
    val signature: String
)

@Serializable
data class ChatMessage(
    val id: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("sender_id") val senderId: String,
    @SerialName("recipient_id") val recipientId: String,
    @SerialName("sender_key_version") val senderKeyVersion: Int,
    @SerialName("recipient_key_version") val recipientKeyVersion: Int,
    @SerialName("ciphertext_for_sender") val ciphertextForSender: String,
    @SerialName("ciphertext_for_recipient") val ciphertextForRecipient: String,
    val signature: String,
    @SerialName("created_at") val createdAt: String
)

@Serializable
data class ChatMessagesResponse(val messages: List<ChatMessage>)

data class DecryptedChatMessage(
    val message: ChatMessage,
    val text: String?,
    val verificationFailed: Boolean = false,
    val untrustedIdentity: Boolean = false
)
