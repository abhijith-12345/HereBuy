package com.nearnest.data.remote

import java.io.File
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatHistoryCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val conversation: ChatConversation = Json.decodeFromString("""{
        "id":"thread", "peer_id":"peer", "peer_display_name":"Peer",
        "listing_id":null, "listing_title":null, "listing_price":null,
        "listing_status":null, "seller_id":null, "buyer_id":null,
        "created_at":"2026-01-01T00:00:00Z", "updated_at":"2026-01-01T00:00:00Z"
    }""")

    private fun cache() = ChatHistoryCache(folder.root, ::encrypt, ::decrypt)
    private fun save(messages: List<DecryptedChatMessage>) = cache().save("me", conversation, 1, "trusted", messages)
    private fun load() = cache().load("me", conversation, 1, "trusted")
    private fun file(): File = folder.root.walkTopDown().first { it.extension == "enc" }
    private fun message(id: Int) = DecryptedChatMessage(ChatMessage(
        id = id.toString(), conversationId = "thread", senderId = "peer", recipientId = "me",
        senderKeyVersion = 1, recipientKeyVersion = 1, ciphertextForSender = "ciphertext",
        ciphertextForRecipient = "ciphertext", signature = "signature",
        createdAt = "2026-01-01T00:00:${id.toString().padStart(2, '0')}Z"
    ), "private text $id")

    @Test fun survivesNewCacheInstanceAndStoresNoPlaintext() {
        val original = message(1).copy(attachmentIds = listOf("photo"),
            productReply = ChatProductReply("apple", "Apple", priceMinorUnits = 12500))
        save(listOf(original))
        assertEquals(listOf(original), load())
        assertFalse(file().readBytes().toString(Charsets.UTF_8).contains("private text"))
        assertFalse(file().readBytes().toString(Charsets.UTF_8).contains("Apple"))
    }

    @Test fun retainsNewestThirtyEvenWhenMessagesArriveOutOfOrder() {
        save((1..45).reversed().map(::message))
        assertEquals((16..45).map { it.toString() }, load()!!.map { it.message.id })
    }

    @Test fun cachedHistoryRequiresSameAccountPeerThreadAndTrust() {
        save(listOf(message(1)))
        assertNull(cache().load("another-account", conversation, 1, "trusted"))
        assertNull(cache().load("me", conversation.copy(peerId = "another-peer"), 1, "trusted"))
        assertNull(cache().load("me", conversation.copy(id = "another-thread"), 1, "trusted"))
        assertNull(cache().load("me", conversation, 2, "trusted"))
        assertNull(cache().load("me", conversation, 1, "changed-key"))
    }

    @Test fun corruptedOrTamperedCacheFallsBackToServer() {
        save(listOf(message(1)))
        val bytes = file().readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        file().writeBytes(bytes)
        assertNull(load())
        file().writeBytes(byteArrayOf(1, 2, 3))
        assertNull(load())
    }

    @Test fun unverifiedOrUnrelatedMessagesAreNeverSaved() {
        for (bad in listOf(message(1).copy(verificationFailed = true),
            message(1).copy(untrustedIdentity = true), message(1).copy(text = null),
            message(1).let { it.copy(message = it.message.copy(recipientId = "stranger")) },
            message(1).let { it.copy(message = it.message.copy(conversationId = "unrelated")) })) {
            save(listOf(bad))
            assertNull(load())
        }
    }

    @Test fun freshLatestPageReplacesSnapshotInsteadOfJoiningAcrossAnOfflineGap() {
        save((1..10).map(::message))
        save((31..40).map(::message))
        assertEquals((31..40).map { it.toString() }, load()!!.map { it.message.id })
        save(emptyList())
        assertEquals(emptyList<DecryptedChatMessage>(), load())
    }

    private fun key(userId: String) = SecretKeySpec(MessageDigest.getInstance("SHA-256")
        .digest(userId.toByteArray()), "AES")

    private fun encrypt(userId: String, bytes: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, key(userId))
        updateAAD(userId.toByteArray())
        iv + doFinal(bytes)
    }

    private fun decrypt(userId: String, bytes: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, key(userId), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        updateAAD(userId.toByteArray())
        doFinal(bytes.copyOfRange(12, bytes.size))
    }
}
