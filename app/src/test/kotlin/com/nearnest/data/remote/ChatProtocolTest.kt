package com.nearnest.data.remote

import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.hybrid.HybridConfig
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ChatProtocolTest {
    init { HybridConfig.register() }

    @Test fun queuedFirstContactBindsToTheFirstPublishedKey() {
        assertEquals("first-key", ChatProtocol.deliverySafetyNumber(null, null, "first-key"))
        assertEquals("known-key", ChatProtocol.deliverySafetyNumber("known-key", "known-key", "known-key"))
    }

    @Test fun queuedMessagesNeverSilentlyAcceptChangedKeys() {
        assertThrows(GeneralSecurityException::class.java) {
            ChatProtocol.deliverySafetyNumber("old-key", null, "new-key")
        }
        assertThrows(GeneralSecurityException::class.java) {
            ChatProtocol.deliverySafetyNumber(null, "old-key", "new-key")
        }
        assertThrows(GeneralSecurityException::class.java) {
            ChatProtocol.deliverySafetyNumber("old-key", "verified-new-key", "old-key")
        }
    }

    @Test fun productReplySnapshotSurvivesEncryptionForBothParticipants() {
        val alice = newKey()
        val bob = newKey()
        val product = ChatProductReply("listing-a", "Garden chair", "enquiry-a", 12_500, "INR", 2)
        val message = ChatMessageContent("Is this still available?", productReply = product)
        val plaintext = ChatProtocol.encodeContent(message).toByteArray(Charsets.UTF_8)
        for (key in listOf(alice, bob)) {
            val encrypted = ChatProtocol.encrypt(plaintext, publicJson(key), context)
            val decoded = ChatProtocol.decodeContent(String(ChatProtocol.decrypt(key, encrypted, context), Charsets.UTF_8))
            assertEquals(message, decoded)
        }
        val laterProduct = product.copy(listingId = "listing-b", title = "Desk lamp", enquiryId = "enquiry-b")
        ChatProtocol.encodeContent(message.copy(productReply = laterProduct))
        assertEquals(product, ChatProtocol.decodeContent(String(plaintext, Charsets.UTF_8)).productReply)
    }

    @Test fun contentWithoutProductRepliesStillDecodes() {
        assertEquals(ChatMessageContent("hello"), ChatProtocol.decodeContent("hello"))
        val legacy = "herebuy-chat-content-v1\n{\"text\":\"photo\",\"attachment_ids\":[\"image-a\"]}"
        assertEquals(ChatMessageContent("photo", listOf("image-a")), ChatProtocol.decodeContent(legacy))
        val reservedText = ChatMessageContent("herebuy-chat-content-v1\nThis is ordinary message text")
        assertEquals(reservedText, ChatProtocol.decodeContent(ChatProtocol.encodeContent(reservedText)))
    }

    private fun newKey(): KeysetHandle = KeysetHandle.generateNew(
        KeyTemplates.get("DHKEM_X25519_HKDF_SHA256_HKDF_SHA256_AES_256_GCM").toParameters())

    private fun publicJson(key: KeysetHandle) = TinkJsonProtoKeysetFormat.serializeKeysetWithoutSecret(key.publicKeysetHandle)
    private val context get() = ChatProtocol.context("conversation", "message", "alice", "bob")

    @Test fun bothParticipantsCanReadTheirEnvelopeButAnOutsiderCannot() {
        val alice = newKey()
        val bob = newKey()
        val outsider = newKey()
        val text = "Is this available? \uD83C\uDF3F नमस्ते".toByteArray()
        val forAlice = ChatProtocol.encrypt(text, publicJson(alice), context)
        val forBob = ChatProtocol.encrypt(text, publicJson(bob), context)
        assertArrayEquals(text, ChatProtocol.decrypt(alice, forAlice, context))
        assertArrayEquals(text, ChatProtocol.decrypt(bob, forBob, context))
        assertThrows(GeneralSecurityException::class.java) { ChatProtocol.decrypt(outsider, forBob, context) }
        assertThrows(GeneralSecurityException::class.java) { ChatProtocol.decrypt(alice, forBob, context) }
        assertFalse(forAlice.contentEquals(forBob))
    }

    @Test fun ciphertextTamperingAndRoutingReplayFailAuthentication() {
        val key = newKey()
        val ciphertext = ChatProtocol.encrypt("private".toByteArray(), publicJson(key), context)
        val tampered = ciphertext.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        assertThrows(GeneralSecurityException::class.java) { ChatProtocol.decrypt(key, tampered, context) }
        listOf(
            ChatProtocol.context("other", "message", "alice", "bob"),
            ChatProtocol.context("conversation", "other", "alice", "bob"),
            ChatProtocol.context("conversation", "message", "mallory", "bob"),
            ChatProtocol.context("conversation", "message", "alice", "mallory")
        ).forEach { wrongContext ->
            assertThrows(GeneralSecurityException::class.java) { ChatProtocol.decrypt(key, ciphertext, wrongContext) }
        }
    }

    @Test fun identicalMessagesUseIndependentRandomness() {
        val key = newKey()
        val first = ChatProtocol.encrypt("same text".toByteArray(), publicJson(key), context)
        val second = ChatProtocol.encrypt("same text".toByteArray(), publicJson(key), context)
        assertFalse(first.contentEquals(second))
    }

    @Test fun encryptedImageEnvelopesAreParticipantOnlyAndBoundToTheConversation() {
        val sender = newKey()
        val recipient = newKey()
        val outsider = newKey()
        val image = ByteArray(16_384) { (it * 7).toByte() }
        val imageContext = ChatProtocol.attachmentContext("conversation", "image-id", "alice", "bob")
        val forRecipient = ChatProtocol.encrypt(image, publicJson(recipient), imageContext)
        assertArrayEquals(image, ChatProtocol.decrypt(recipient, forRecipient, imageContext))
        assertThrows(GeneralSecurityException::class.java) { ChatProtocol.decrypt(sender, forRecipient, imageContext) }
        assertThrows(GeneralSecurityException::class.java) { ChatProtocol.decrypt(outsider, forRecipient, imageContext) }
        assertThrows(GeneralSecurityException::class.java) {
            ChatProtocol.decrypt(recipient, forRecipient,
                ChatProtocol.attachmentContext("other-conversation", "image-id", "alice", "bob"))
        }
    }

    @Test fun signatureBindsEveryEnvelopeAndRoutingField() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val request = ChatMessageRequest("message", "bob", 1, 2, "sender-ciphertext", "recipient-ciphertext", "")
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private); update(request.signatureInput("conversation", "alice")); sign()
        }
        fun verify(candidate: ChatMessageRequest, conversation: String = "conversation", sender: String = "alice") =
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(pair.public); update(candidate.signatureInput(conversation, sender)); verify(signature)
            }
        assertTrue(verify(request))
        listOf(request.copy(id = "other"), request.copy(recipientId = "other"),
            request.copy(senderKeyVersion = 2), request.copy(recipientKeyVersion = 3),
            request.copy(ciphertextForSender = "other"), request.copy(ciphertextForRecipient = "other")
        ).forEach { assertFalse(verify(it)) }
        assertFalse(verify(request, conversation = "other"))
        assertFalse(verify(request, sender = "other"))
    }

    @Test fun messageSignatureAlsoBindsOrderedAttachmentIdentifiers() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val request = ChatMessageRequest(
            id = "message", recipientId = "bob", senderKeyVersion = 1, recipientKeyVersion = 1,
            ciphertextForSender = "sender", ciphertextForRecipient = "recipient", signature = "",
            attachmentIds = listOf("image-a", "image-b")
        )
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private); update(request.signatureInput("conversation", "alice")); sign()
        }
        fun verifies(candidate: ChatMessageRequest) = Signature.getInstance("SHA256withECDSA").run {
            initVerify(pair.public); update(candidate.signatureInput("conversation", "alice")); verify(signature)
        }
        assertTrue(verifies(request))
        assertFalse(verifies(request.copy(attachmentIds = listOf("image-b", "image-a"))))
        assertFalse(verifies(request.copy(attachmentIds = listOf("image-a"))))
    }

    @Test fun safetyNumbersAgreeForBothParticipantsAndChangeWithEitherKey() {
        val alice = ChatLocalIdentity(1, "alice-encryption", "alice-signing")
        val bob = ChatPublicKey(1, "bob-encryption", "bob-signing", "")
        val number = ChatProtocol.safetyNumber("alice", alice, "bob", bob)
        assertEquals(number, ChatProtocol.safetyNumber("bob", ChatLocalIdentity(1, bob.encryptionPublicKey, bob.signingPublicKey),
            "alice", ChatPublicKey(1, alice.encryptionPublicKey, alice.signingPublicKey, "")))
        assertNotEquals(number, ChatProtocol.safetyNumber("alice", alice, "bob", bob.copy(signingPublicKey = "changed")))
        assertNotEquals(number, ChatProtocol.safetyNumber("alice", alice, "bob", bob.copy(encryptionPublicKey = "changed")))
    }

    @Test fun actualTinkPublicSerializationMatchesBackendV1ValidationContract() {
        val keyset = Json.parseToJsonElement(publicJson(newKey())).jsonObject
        assertEquals(setOf("primaryKeyId", "key"), keyset.keys)
        val key = keyset.getValue("key").jsonArray.single().jsonObject
        assertEquals(setOf("keyData", "status", "keyId", "outputPrefixType"), key.keys)
        assertEquals("ENABLED", key.getValue("status").jsonPrimitive.content)
        assertEquals("TINK", key.getValue("outputPrefixType").jsonPrimitive.content)
        val data = key.getValue("keyData").jsonObject
        assertEquals("ASYMMETRIC_PUBLIC", data.getValue("keyMaterialType").jsonPrimitive.content)
        assertEquals("type.googleapis.com/google.crypto.tink.HpkePublicKey", data.getValue("typeUrl").jsonPrimitive.content)
        val raw = Base64.getDecoder().decode(data.getValue("value").jsonPrimitive.content)
        assertEquals(42, raw.size)
        assertArrayEquals(byteArrayOf(0x12, 0x06, 0x08, 0x01, 0x10, 0x01, 0x18, 0x02, 0x1a, 0x20), raw.copyOfRange(0, 10))
    }
}
