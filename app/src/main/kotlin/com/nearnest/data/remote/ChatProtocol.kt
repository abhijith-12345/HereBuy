package com.nearnest.data.remote

import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.hybrid.HybridConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** Encryption and canonical protocol bytes, independent of Android key storage. */
object ChatProtocol {
    init { HybridConfig.register() }
    private const val CONTENT_PREFIX = "herebuy-chat-content-v1\n"
    private val contentJson = Json { ignoreUnknownKeys = true }

    fun encodeContent(content: ChatMessageContent): String =
        if (content.attachmentIds.isEmpty() && content.productReply == null && !content.text.startsWith(CONTENT_PREFIX)) {
            content.text
        } else CONTENT_PREFIX + contentJson.encodeToString(content)

    fun decodeContent(plaintext: String): ChatMessageContent =
        if (plaintext.startsWith(CONTENT_PREFIX)) contentJson.decodeFromString(plaintext.removePrefix(CONTENT_PREFIX))
        else ChatMessageContent(text = plaintext)

    /** A queued first contact may bind to its first key; existing pins must always match. */
    fun deliverySafetyNumber(expected: String?, trusted: String?, observed: String): String {
        if ((expected != null && expected != observed) || (trusted != null && trusted != observed)) {
            throw java.security.GeneralSecurityException("Chat security changed. Verify the safety number before sending.")
        }
        return observed
    }

    fun encrypt(plaintext: ByteArray, publicKeyJson: String, contextInfo: ByteArray): ByteArray =
        TinkJsonProtoKeysetFormat.parseKeysetWithoutSecret(publicKeyJson)
            .getPrimitive(HybridEncrypt::class.java).encrypt(plaintext, contextInfo)

    fun decrypt(privateKey: KeysetHandle, ciphertext: ByteArray, contextInfo: ByteArray): ByteArray =
        privateKey.getPrimitive(HybridDecrypt::class.java).decrypt(ciphertext, contextInfo)

    fun context(conversationId: String, messageId: String, senderId: String, recipientId: String): ByteArray =
        "herebuy-chat-hpke-v1\n$conversationId\n$messageId\n$senderId\n$recipientId".toByteArray(Charsets.UTF_8)

    fun attachmentContext(conversationId: String, attachmentId: String, senderId: String, recipientId: String): ByteArray =
        "herebuy-chat-image-v1\n$conversationId\n$attachmentId\n$senderId\n$recipientId".toByteArray(Charsets.UTF_8)

    fun safetyNumber(userId: String, identity: ChatLocalIdentity, peerId: String, peer: ChatPublicKey): String {
        val participants = listOf(
            userId to "${identity.encryptionPublicKey}\n${identity.signingPublicKey}",
            peerId to "${peer.encryptionPublicKey}\n${peer.signingPublicKey}"
        ).sortedBy { it.first }
        val material = buildString {
            append("herebuy-chat-safety-number-v1\n")
            participants.forEach { (id, keys) -> append(id).append('\n').append(keys).append('\n') }
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02X".format(it) }.chunked(4).joinToString(" ")
    }
}

/** Binds both encrypted envelopes to their conversation, sender, recipient, and key versions. */
fun ChatMessageRequest.signatureInput(conversationId: String, senderId: String): ByteArray {
    val fields = listOf(
        "herebuy-chat-message-v1", conversationId, id, senderId, recipientId,
        senderKeyVersion.toString(), recipientKeyVersion.toString(), ciphertextForSender, ciphertextForRecipient
    ).joinToString("\n")
    return (fields + if (attachmentIds.isEmpty()) "" else "\n${attachmentIds.joinToString(",")}")
        .toByteArray(Charsets.UTF_8)
}

fun ChatAttachmentRequest.signatureInput(conversationId: String, senderId: String): ByteArray {
    return attachmentSignatureInput(
        conversationId, id, messageId, senderId, recipientId, senderKeyVersion, recipientKeyVersion,
        mediaType, sizeBytes, sha256Base64(ciphertextForSender), sha256Base64(ciphertextForRecipient)
    )
}

fun ChatAttachment.signatureInput(): ByteArray = attachmentSignatureInput(
    conversationId, id, messageId, senderId, recipientId, senderKeyVersion, recipientKeyVersion,
    mediaType, sizeBytes, senderCiphertextSha256, recipientCiphertextSha256
)

fun sha256Base64(encoded: String): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(android.util.Base64.decode(encoded, android.util.Base64.DEFAULT))
    .joinToString("") { "%02x".format(it) }

private fun attachmentSignatureInput(
    conversationId: String, id: String, messageId: String, senderId: String, recipientId: String,
    senderVersion: Int, recipientVersion: Int, mediaType: String, sizeBytes: Int,
    senderHash: String, recipientHash: String
): ByteArray = listOf(
    "herebuy-chat-attachment-v1", conversationId, id, messageId, senderId, recipientId,
    senderVersion.toString(), recipientVersion.toString(), mediaType, sizeBytes.toString(), senderHash, recipientHash
).joinToString("\n").toByteArray(Charsets.UTF_8)
