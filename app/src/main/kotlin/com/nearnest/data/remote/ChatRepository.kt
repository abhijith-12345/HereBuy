package com.nearnest.data.remote

import android.content.Context
import android.util.Base64
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/** Chat API plus client-side encryption, signing, and decryption. */
class ChatRepository(context: Context) {
    private val crypto = ChatCryptoManager(context.applicationContext)
    private val identityMutex = Mutex()

    /** Creates or verifies this device's chat keys before any conversation is opened. */
    suspend fun ensureIdentity(accessToken: String, userId: String): ChatLocalIdentity = identityMutex.withLock {
        val registered = getMyKeys(accessToken).keys
        val localVersion = withContext(Dispatchers.IO) { crypto.localKeyVersion(userId) }

        if (localVersion != null) {
            val identity = withContext(Dispatchers.IO) { crypto.publicIdentity(userId, localVersion) }
            val published = registered.firstOrNull { it.keyVersion == localVersion }
            if (published != null) {
                if (published.encryptionPublicKey != identity.encryptionPublicKey ||
                    published.signingPublicKey != identity.signingPublicKey
                ) {
                    throw ChatCryptoManager.ChatCryptoException("This device's chat key does not match the account key.")
                }
                return@withLock identity
            }
            val nextVersion = (registered.maxOfOrNull { it.keyVersion } ?: 0) + 1
            if (localVersion != nextVersion) {
                throw ChatCryptoManager.ChatCryptoException("Chat keys changed on this account. Reopen Chat to sync the keys.")
            }
            registerIdentity(accessToken, identity)
            return@withLock identity.also { withContext(Dispatchers.IO) { crypto.rememberKeyVersion(userId, localVersion) } }
        }

        val version = (registered.maxOfOrNull { it.keyVersion } ?: 0) + 1
        val identity = withContext(Dispatchers.IO) { crypto.publicIdentity(userId, version) }
        registerIdentity(accessToken, identity)
        withContext(Dispatchers.IO) { crypto.rememberKeyVersion(userId, version) }
        identity
    }

    suspend fun getConversations(accessToken: String): List<ChatConversation> {
        val response = ApiClientProvider.client.get("${ApiClientProvider.baseUrl}/chat/conversations") {
            bearerAuth(accessToken)
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun findUser(accessToken: String, username: String): ChatContact {
        val response = ApiClientProvider.client.post("${ApiClientProvider.baseUrl}/chat/users/lookup") {
            bearerAuth(accessToken)
            contentType(ContentType.Application.Json)
            setBody(ChatUserLookupRequest(username.trim().removePrefix("@")))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun createConversation(
        accessToken: String,
        recipientId: String,
        listingId: String? = null
    ): ChatConversation {
        val response = ApiClientProvider.client.post("${ApiClientProvider.baseUrl}/chat/conversations") {
            bearerAuth(accessToken)
            contentType(ContentType.Application.Json)
            setBody(ChatConversationRequest(recipientId, listingId))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun getSafetyNumber(
        accessToken: String,
        currentUserId: String,
        identity: ChatLocalIdentity,
        peerId: String
    ): String {
        val peerKeys = getUserKeys(accessToken, peerId).keys
        val peer = peerKeys.maxByOrNull { it.keyVersion }
            ?: throw ChatCryptoManager.ChatCryptoException("The other person has not set up chat keys yet.")
        val participants = listOf(
            currentUserId to "${identity.encryptionPublicKey}\n${identity.signingPublicKey}",
            peerId to "${peer.encryptionPublicKey}\n${peer.signingPublicKey}"
        ).sortedBy { it.first }
        val material = buildString {
            append("herebuy-chat-safety-number-v1\n")
            participants.forEach { (userId, keys) -> append(userId).append('\n').append(keys).append('\n') }
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02X".format(it) }.chunked(4).joinToString(" ")
    }

    suspend fun getMessages(
        accessToken: String,
        conversationId: String,
        afterMessageId: String? = null
    ): List<ChatMessage> {
        val cursor = afterMessageId?.let { "?after=$it" }.orEmpty()
        val response = ApiClientProvider.client.get(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/messages$cursor"
        ) {
            bearerAuth(accessToken)
        }
        response.requireSuccess()
        return response.body<ChatMessagesResponse>().messages
    }

    suspend fun sendText(
        accessToken: String,
        currentUserId: String,
        identity: ChatLocalIdentity,
        conversation: ChatConversation,
        plainText: String
    ): ChatMessage {
        val recipientKeys = getUserKeys(accessToken, conversation.peerId).keys
        val peerIdentity = recipientKeys.maxByOrNull { it.keyVersion }
            ?: throw ChatCryptoManager.ChatCryptoException("Ask ${conversation.peerDisplayName} to open Chat once to set up encryption.")

        val messageId = UUID.randomUUID().toString()
        val contextInfo = hpkeContext(conversation.id, messageId, currentUserId, conversation.peerId)
        val plainBytes = plainText.toByteArray(Charsets.UTF_8)
        val ciphertextForSender = withContext(Dispatchers.IO) {
            crypto.encrypt(plainBytes, identity.encryptionPublicKey, contextInfo)
        }
        val ciphertextForRecipient = withContext(Dispatchers.IO) {
            crypto.encrypt(plainBytes, peerIdentity.encryptionPublicKey, contextInfo)
        }
        val unsigned = ChatMessageRequest(
            id = messageId,
            recipientId = conversation.peerId,
            senderKeyVersion = identity.keyVersion,
            recipientKeyVersion = peerIdentity.keyVersion,
            ciphertextForSender = Base64.encodeToString(ciphertextForSender, Base64.NO_WRAP),
            ciphertextForRecipient = Base64.encodeToString(ciphertextForRecipient, Base64.NO_WRAP),
            signature = ""
        )
        val signature = withContext(Dispatchers.IO) {
            crypto.sign(currentUserId, identity.keyVersion, unsigned.signatureInput(conversation.id, currentUserId))
        }
        val payload = unsigned.copy(signature = Base64.encodeToString(signature, Base64.NO_WRAP))
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/${conversation.id}/messages"
        ) {
            bearerAuth(accessToken)
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
        response.requireSuccess()
        return response.body()
    }

    /** Verifies each sender signature before decrypting the ciphertext for this account. */
    suspend fun decryptMessages(
        accessToken: String,
        currentUserId: String,
        conversation: ChatConversation,
        messages: List<ChatMessage>
    ): List<DecryptedChatMessage> {
        val keyCache = mutableMapOf<String, Map<Int, ChatPublicKey>>()
        return messages.map { message ->
            val publicKeys = keyCache.getOrPut(message.senderId) {
                emptyMap()
            }.ifEmpty {
                getUserKeys(accessToken, message.senderId).keys.associateBy { it.keyVersion }
                    .also { keyCache[message.senderId] = it }
            }
            val senderKey = publicKeys[message.senderKeyVersion]
            if (senderKey == null) {
                return@map DecryptedChatMessage(message, null, verificationFailed = true)
            }
            val signingInput = ChatMessageRequest(
                id = message.id,
                recipientId = message.recipientId,
                senderKeyVersion = message.senderKeyVersion,
                recipientKeyVersion = message.recipientKeyVersion,
                ciphertextForSender = message.ciphertextForSender,
                ciphertextForRecipient = message.ciphertextForRecipient,
                signature = message.signature
            ).signatureInput(conversation.id, message.senderId)
            val verified = withContext(Dispatchers.IO) {
                runCatching {
                    crypto.verify(
                        senderKey.signingPublicKey,
                        signingInput,
                        Base64.decode(message.signature, Base64.DEFAULT)
                    )
                }.getOrDefault(false)
            }
            if (!verified) return@map DecryptedChatMessage(message, null, verificationFailed = true)

            val isOwnMessage = message.senderId == currentUserId
            val keyVersion = if (isOwnMessage) message.senderKeyVersion else message.recipientKeyVersion
            val encodedCiphertext = if (isOwnMessage) message.ciphertextForSender else message.ciphertextForRecipient
            val contextInfo = hpkeContext(conversation.id, message.id, message.senderId, message.recipientId)
            val plaintext = runCatching {
                withContext(Dispatchers.IO) {
                    crypto.decrypt(
                        currentUserId,
                        keyVersion,
                        Base64.decode(encodedCiphertext, Base64.DEFAULT),
                        contextInfo
                    )
                }.toString(Charsets.UTF_8)
            }.getOrNull()
            DecryptedChatMessage(message, plaintext)
        }
    }

    private suspend fun getMyKeys(accessToken: String): ChatKeyList {
        val response = ApiClientProvider.client.get("${ApiClientProvider.baseUrl}/chat/keys/me") {
            bearerAuth(accessToken)
        }
        response.requireSuccess()
        return response.body()
    }

    private suspend fun getUserKeys(accessToken: String, userId: String): ChatKeyList {
        val response = ApiClientProvider.client.get("${ApiClientProvider.baseUrl}/chat/keys/$userId") {
            bearerAuth(accessToken)
        }
        response.requireSuccess()
        return response.body()
    }

    private suspend fun registerIdentity(accessToken: String, identity: ChatLocalIdentity) {
        val response = ApiClientProvider.client.post("${ApiClientProvider.baseUrl}/chat/keys/me") {
            bearerAuth(accessToken)
            contentType(ContentType.Application.Json)
            setBody(
                ChatKeyRegistrationRequest(
                    keyVersion = identity.keyVersion,
                    encryptionPublicKey = identity.encryptionPublicKey,
                    signingPublicKey = identity.signingPublicKey
                )
            )
        }
        response.requireSuccess()
        if (response.body<ChatPublicKey>().keyVersion != identity.keyVersion) {
            throw ChatCryptoManager.ChatCryptoException("The chat key was not registered for this account.")
        }
    }

    private fun hpkeContext(conversationId: String, messageId: String, senderId: String, recipientId: String) =
        "herebuy-chat-hpke-v1\n$conversationId\n$messageId\n$senderId\n$recipientId".toByteArray(Charsets.UTF_8)
}
