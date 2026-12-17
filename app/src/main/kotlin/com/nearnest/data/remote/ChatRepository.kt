package com.nearnest.data.remote

import android.content.Context
import android.util.Base64
import io.ktor.client.call.body
import io.ktor.client.plugins.onUpload
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.security.MessageDigest
import java.util.UUID

internal fun parseChatTime(value: String): Long = runCatching { Instant.parse(value).toEpochMilli() }
    .recoverCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }
    .recoverCatching { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC).toEpochMilli() }
    .getOrElse { 0L }

/** Chat API plus client-side encryption, signing, and decryption. */
class ChatRepository(context: Context) {
    var inventoryRevision: String? = null
        private set
    class RecipientKeysUnavailableException : Exception("Waiting for secure delivery")
    private val crypto = ChatCryptoManager(context.applicationContext)
    private val appContext = context.applicationContext
    private val identityMutex = Mutex()
    private val historyCacheMutex = Mutex()
    private val historyCache = ChatHistoryCache(java.io.File(context.applicationContext.noBackupFilesDir, "chat-history"),
        crypto::protectLocalData, crypto::unprotectLocalData)
    private val trustedKeys = context.applicationContext.getSharedPreferences("herebuy_chat_trusted_keys", Context.MODE_PRIVATE)

    private fun database(userId: String) = ChatLocalDatabaseProvider.get(appContext, userId, crypto)

    private fun accountHash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_LOCAL_HISTORY = 20_000
        val localJson = Json { ignoreUnknownKeys = true; isLenient = true }
    }

    suspend fun loadLocalMessages(userId: String, conversation: ChatConversation): List<DecryptedChatMessage> =
        withContext(Dispatchers.IO) {
            database(userId).chatDao().latestMessages(userId, conversation.id, MAX_LOCAL_HISTORY)
                .asReversed().map { row ->
                    runCatching { localJson.decodeFromString<DecryptedChatMessage>(row.payloadJson) }
                        .getOrElse { throw ChatCryptoManager.ChatCryptoException("Saved chat history could not be read.") }
                }
        }

    suspend fun loadLocalConversations(userId: String): List<ChatConversation> = withContext(Dispatchers.IO) {
        database(userId).chatDao().getConversations(userId).map { row ->
            runCatching { localJson.decodeFromString<ChatConversation>(row.metadataJson) }
                .getOrElse { throw ChatCryptoManager.ChatCryptoException("Saved chat list could not be read.") }
        }
    }

    suspend fun latestLocalMessage(userId: String, conversationId: String): DecryptedChatMessage? = withContext(Dispatchers.IO) {
        database(userId).chatDao().latestMessage(userId, conversationId)?.let { row ->
            runCatching { localJson.decodeFromString<DecryptedChatMessage>(row.payloadJson) }
                .getOrElse { throw ChatCryptoManager.ChatCryptoException("Saved chat history could not be read.") }
        }
    }

    suspend fun updateLocalDeliveryStates(userId: String, messages: List<ChatMessage>) = withContext(Dispatchers.IO) {
        val dao = database(userId).chatDao()
        for (remote in messages.distinctBy { it.id }) {
            val row = dao.getMessage(userId, remote.id) ?: continue
            val local = runCatching { localJson.decodeFromString<DecryptedChatMessage>(row.payloadJson) }
                .getOrElse { throw ChatCryptoManager.ChatCryptoException("Saved chat history could not be read.") }
            val updatedMessage = local.message.copy(
                deliveredAt = remote.deliveredAt,
                readAt = remote.readAt,
                payloadAvailable = remote.payloadAvailable,
                payloadExpiredAt = remote.payloadExpiredAt
            )
            val deliveryState = when {
                remote.payloadExpiredAt != null -> "EXPIRED"
                remote.readAt != null -> "READ"
                remote.deliveredAt != null -> "DELIVERED"
                local.message.senderId == userId -> "SENT"
                else -> "DELIVERED_LOCAL"
            }
            if (updatedMessage == local.message && deliveryState == row.deliveryState) continue
            dao.putMessages(listOf(row.copy(deliveryState = deliveryState,
                payloadJson = localJson.encodeToString(local.copy(message = updatedMessage)))))
        }
    }

    suspend fun localHistoryMigrationComplete(userId: String, conversationId: String): Boolean = withContext(Dispatchers.IO) {
        database(userId).chatDao().getSyncMetadata(userId, conversationId)?.historyMigrationComplete == true
    }

    suspend fun hasLocalMessageMatch(
        userId: String, conversationId: String, query: String, afterMillis: Long = Long.MIN_VALUE
    ): Boolean = withContext(Dispatchers.IO) {
        database(userId).chatDao().hasMessageMatch(userId, conversationId, query, afterMillis)
    }

    fun observeLocalMessages(userId: String, conversationId: String): Flow<List<DecryptedChatMessage>> =
        database(userId).chatDao().observeMessages(userId, conversationId).map { rows ->
            rows.map { row ->
                runCatching { localJson.decodeFromString<DecryptedChatMessage>(row.payloadJson) }
                    .getOrElse { throw ChatCryptoManager.ChatCryptoException("Saved chat history could not be read.") }
            }
        }

    /** Atomically commits verified plaintext history before the caller sends delivery acknowledgements. */
    suspend fun persistLocalMessages(
        userId: String,
        conversation: ChatConversation,
        messages: List<DecryptedChatMessage>,
        migrationComplete: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val valid = messages.filter { item ->
            item.text != null && !item.verificationFailed && !item.untrustedIdentity &&
                conversation.containsHistory(item.message.conversationId) &&
                ((item.message.senderId == userId && item.message.recipientId == conversation.peerId) ||
                    (item.message.senderId == conversation.peerId && item.message.recipientId == userId))
        }.distinctBy { it.message.id }
        val rows = valid.map { item ->
            val message = item.message
            LocalChatMessage(
                accountId = userId,
                messageId = message.id,
                // Legacy enquiry IDs are folded into one local thread; the signed wire ID stays in payloadJson.
                conversationId = conversation.id,
                senderId = message.senderId,
                recipientId = message.recipientId,
                createdAtMillis = parseChatTime(message.createdAt),
                deliveryState = when {
                    message.readAt != null -> "READ"
                    message.deliveredAt != null -> "DELIVERED"
                    message.senderId == userId -> "SENT"
                    else -> "DELIVERED_LOCAL"
                },
                payloadJson = localJson.encodeToString(item)
            )
        }
        val latest = valid.maxByOrNull { parseChatTime(it.message.createdAt) }
        val oldest = valid.minByOrNull { parseChatTime(it.message.createdAt) }
        val dao = database(userId).chatDao()
        val wasMigrated = dao.getSyncMetadata(userId, conversation.id)?.historyMigrationComplete == true
        dao.persistHistory(
            LocalChatConversation(
                accountId = userId,
                conversationId = conversation.id,
                activityAtMillis = latest?.let { parseChatTime(it.message.createdAt) } ?: System.currentTimeMillis(),
                metadataJson = localJson.encodeToString(conversation)
            ),
            rows,
            emptyList(),
            LocalChatSyncMetadata(
                accountId = userId,
                conversationId = conversation.id,
                newestMessageId = latest?.message?.id,
                oldestMessageId = oldest?.message?.id,
                historyMigrationComplete = migrationComplete || wasMigrated
            )
        )
    }

    suspend fun saveLocalDraft(userId: String, conversationId: String, draftJson: String) = withContext(Dispatchers.IO) {
        database(userId).chatDao().putDraft(LocalChatDraft(userId, conversationId, System.currentTimeMillis(), draftJson))
    }

    suspend fun saveLocalPending(userId: String, messageId: String, conversationId: String, retryAt: Long, payloadJson: String) =
        withContext(Dispatchers.IO) {
            database(userId).chatDao().putPending(LocalPendingOutgoing(userId, messageId, conversationId, retryAt, payloadJson))
        }

    suspend fun removeLocalPending(userId: String, messageId: String) = withContext(Dispatchers.IO) {
        database(userId).chatDao().removePending(userId, messageId)
    }

    suspend fun localPendingIds(userId: String): List<String> = withContext(Dispatchers.IO) {
        database(userId).chatDao().pendingIds(userId)
    }

    suspend fun loadLocalPending(userId: String): List<LocalPendingOutgoing> = withContext(Dispatchers.IO) {
        database(userId).chatDao().getPending(userId)
    }

    suspend fun loadLocalDrafts(userId: String): List<LocalChatDraft> = withContext(Dispatchers.IO) {
        database(userId).chatDao().getDrafts(userId)
    }

    suspend fun localDraftConversationIds(userId: String): List<String> = withContext(Dispatchers.IO) {
        database(userId).chatDao().draftConversationIds(userId)
    }

    suspend fun removeLocalDraft(userId: String, conversationId: String) = withContext(Dispatchers.IO) {
        database(userId).chatDao().removeDraft(userId, conversationId)
    }

    suspend fun persistOutgoingLocally(
        userId: String, conversation: ChatConversation, prepared: PreparedChatMessage, text: String,
        productReply: ChatProductReply?, createdAt: String
    ) {
        val request = prepared.request
        val message = ChatMessage(
            id = request.id,
            conversationId = prepared.conversationId,
            senderId = userId,
            recipientId = request.recipientId,
            senderKeyVersion = request.senderKeyVersion,
            recipientKeyVersion = request.recipientKeyVersion,
            attachmentIds = request.attachmentIds,
            ciphertextForSender = request.ciphertextForSender,
            ciphertextForRecipient = request.ciphertextForRecipient,
            signature = request.signature,
            createdAt = createdAt
        )
        persistLocalMessages(userId, conversation, listOf(
            DecryptedChatMessage(message, text, attachmentIds = request.attachmentIds, productReply = productReply)
        ))
        withContext(Dispatchers.IO) { database(userId).chatDao().setDeliveryState(userId, request.id, "SENDING") }
    }

    suspend fun acknowledgeStoredMessage(token: String, conversationId: String, messageId: String) {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/messages/$messageId/acknowledge"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(ChatDeliveryAckRequest(durableLocalStorage = true))
        }
        response.requireSuccess()
    }

    suspend fun acknowledgeStoredMessages(token: String, conversationId: String, messageIds: List<String>) {
        if (messageIds.isEmpty()) return
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/messages/acknowledge-batch"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(ChatDeliveryBatchAckRequest(durableLocalStorage = true, messageIds = messageIds.distinct().take(100)))
        }
        response.requireSuccess()
    }

    suspend fun acknowledgeStoredAttachment(token: String, conversationId: String, attachmentId: String) {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/attachments/$attachmentId/acknowledge"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(ChatDeliveryAckRequest(durableLocalStorage = true))
        }
        response.requireSuccess()
    }

    suspend fun storeLocalAttachment(
        userId: String, conversationId: String, messageId: String, attachmentId: String,
        mediaType: String, plaintext: ByteArray
    ) = withContext(Dispatchers.IO) {
        val account = accountHash(userId)
        val directory = File(appContext.noBackupFilesDir, "chat-attachments/$account")
        check(directory.isDirectory || directory.mkdirs()) { "Could not create local chat attachment storage." }
        val file = File(directory, "${accountHash(attachmentId)}.enc")
        val temporary = File(directory, file.name + ".tmp")
        val encrypted = crypto.protectLocalFile(userId, attachmentId, plaintext)
        try {
            temporary.writeBytes(encrypted)
            check(temporary.renameTo(file) || (file.delete() && temporary.renameTo(file))) {
                "Could not save the encrypted chat image."
            }
        } finally {
            encrypted.fill(0)
            temporary.delete()
        }
        database(userId).chatDao().putAttachments(
            listOf(LocalChatAttachment(userId, attachmentId, conversationId, messageId, mediaType, file.absolutePath, true))
        )
    }

    suspend fun getLocalAttachment(userId: String, conversationId: String, attachmentId: String): ByteArray? =
        withContext(Dispatchers.IO) {
            val row = database(userId).chatDao().getAttachment(userId, conversationId, attachmentId) ?: return@withContext null
            val path = row.localEncryptedFile ?: return@withContext null
            val file = File(path)
            if (!file.isFile) return@withContext null
            val encrypted = file.readBytes()
            try { crypto.unprotectLocalFile(userId, attachmentId, encrypted) }
            finally { encrypted.fill(0) }
        }

    suspend fun getCachedMessages(userId: String, conversation: ChatConversation, safetyNumber: String?): List<DecryptedChatMessage>? =
        withContext(Dispatchers.IO) {
            if (safetyNumber == null) return@withContext null
            val version = crypto.localKeyVersion(userId) ?: return@withContext null
            historyCacheMutex.withLock { historyCache.load(userId, conversation, version, safetyNumber) }
        }

    suspend fun cacheMessages(userId: String, conversation: ChatConversation, keyVersion: Int,
        safetyNumber: String, messages: List<DecryptedChatMessage>) = withContext(Dispatchers.IO) {
        historyCacheMutex.withLock { historyCache.save(userId, conversation, keyVersion, safetyNumber, messages) }
    }

    /** Creates or verifies this device's chat keys before any conversation is opened. */
    suspend fun ensureIdentity(accessToken: String, userId: String): ChatLocalIdentity = identityMutex.withLock {
        val registered = getMyKeys(accessToken).keys
        val localVersion = withContext(Dispatchers.IO) { crypto.localKeyVersion(userId) }

        if (localVersion != null) {
            val identity = withContext(Dispatchers.IO) { crypto.publicIdentity(userId, localVersion, createIfMissing = false) }
            val published = registered.firstOrNull { it.keyVersion == localVersion }
            if (published != null) {
                if (published.encryptionPublicKey != identity.encryptionPublicKey ||
                    published.signingPublicKey != identity.signingPublicKey
                ) {
                    throw ChatCryptoManager.ChatCryptoException("This device's chat key does not match the account key.")
                }
                if (registered.maxOf { it.keyVersion } != localVersion) {
                    throw ChatCryptoManager.ChatCryptoException("Chat was activated on another device. This device's key is no longer current.")
                }
                rememberTrustedKey(userId, userId, identity.keyVersion, identity.encryptionPublicKey, identity.signingPublicKey)
                return@withLock identity
            }
            val nextVersion = (registered.maxOfOrNull { it.keyVersion } ?: 0) + 1
            if (localVersion != nextVersion) {
                throw ChatCryptoManager.ChatCryptoException("Chat keys changed on this account. Reopen Chat to sync the keys.")
            }
            registerIdentity(accessToken, identity)
            rememberTrustedKey(userId, userId, identity.keyVersion, identity.encryptionPublicKey, identity.signingPublicKey)
            return@withLock identity.also { withContext(Dispatchers.IO) { crypto.rememberKeyVersion(userId, localVersion) } }
        }

        // A registration can succeed just before the process dies, before its version is saved.
        // Recover that exact local identity rather than needlessly rotating working keys.
        val latest = registered.maxByOrNull { it.keyVersion }
        if (latest != null) {
            val recovered = withContext(Dispatchers.IO) {
                runCatching { crypto.publicIdentity(userId, latest.keyVersion, createIfMissing = false) }.getOrNull()
            }
            if (recovered != null && recovered.encryptionPublicKey == latest.encryptionPublicKey &&
                recovered.signingPublicKey == latest.signingPublicKey) {
                withContext(Dispatchers.IO) { crypto.rememberKeyVersion(userId, latest.keyVersion) }
                rememberTrustedKey(userId, userId, recovered.keyVersion, recovered.encryptionPublicKey, recovered.signingPublicKey)
                return@withLock recovered
            }
        }
        val version = (registered.maxOfOrNull { it.keyVersion } ?: 0) + 1
        val identity = withContext(Dispatchers.IO) { crypto.publicIdentity(userId, version) }
        registerIdentity(accessToken, identity)
        withContext(Dispatchers.IO) { crypto.rememberKeyVersion(userId, version) }
        rememberTrustedKey(userId, userId, identity.keyVersion, identity.encryptionPublicKey, identity.signingPublicKey)
        identity
    }

    suspend fun getListing(accessToken: String, listingId: String): ListingItem {
        val response = ApiClientProvider.client.get("${ApiClientProvider.baseUrl}/listings/$listingId") {
            bearerAuth(accessToken)
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun getConversations(accessToken: String): List<ChatConversation> {
        val response = ApiClientProvider.client.get("${ApiClientProvider.baseUrl}/chat/conversations") {
            bearerAuth(accessToken)
        }
        response.requireSuccess()
        inventoryRevision = response.headers["X-Marketplace-Revision"]
        return response.body()
    }

    suspend fun createConversation(
        accessToken: String,
        recipientId: String,
        listingId: String
    ): ChatConversation {
        val response = ApiClientProvider.client.post("${ApiClientProvider.baseUrl}/chat/conversations") {
            bearerAuth(accessToken)
            contentType(ContentType.Application.Json)
            setBody(ChatConversationRequest(recipientId, listingId))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun getConversation(token: String, id: String): ChatConversation {
        return try {
            val response = ApiClientProvider.client.get("${ApiClientProvider.baseUrl}/chat/conversations/$id") { bearerAuth(token) }
            response.requireSuccess()
            response.body()
        } catch (error: ApiException) {
            if (error.statusCode != 404) throw error
            getConversations(token).firstOrNull { it.id == id } ?: throw error
        }
    }

    suspend fun getMarketplaceEvents(token: String, conversationId: String): List<MarketplaceEvent> {
        val response = ApiClientProvider.client.get(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/marketplace-events"
        ) { bearerAuth(token) }
        response.requireSuccess()
        return response.body<MarketplaceEventsResponse>().events
    }

    suspend fun getPickups(token: String, conversationId: String): List<PickupAppointment> {
        val response = ApiClientProvider.client.get(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/pickups"
        ) { bearerAuth(token) }
        response.requireSuccess()
        return response.body()
    }

    suspend fun proposePickup(
        token: String, conversationId: String, reservationId: String, idempotencyKey: String,
        scheduledAt: String, encrypted: PreparedChatMessage, rescheduleOfId: String?
    ): PickupAppointment {
        val request = encrypted.request
        val body = PickupProposalCreateRequest(
            idempotencyKey = idempotencyKey,
            scheduledAt = scheduledAt,
            encryptedPayload = request.toEncryptedEnvelope(),
            rescheduleOfId = rescheduleOfId
        )
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/reservations/$reservationId/pickups"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun pickupAction(token: String, conversationId: String, pickupId: String, action: String, key: String): PickupAppointment {
        require(action in setOf("confirm", "decline", "withdraw", "cancel"))
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/pickups/$pickupId/$action"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(PickupActionRequest(key))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun getExtensions(token: String, conversationId: String, reservationId: String): List<ReservationExtension> {
        val response = ApiClientProvider.client.get(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/reservations/$reservationId/extensions"
        ) { bearerAuth(token) }
        response.requireSuccess()
        return response.body()
    }

    suspend fun requestExtension(token: String, conversationId: String, reservationId: String,
                                 hours: Int, idempotencyKey: String): ReservationExtension {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/reservations/$reservationId/extensions"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(ReservationExtensionCreateRequest(idempotencyKey, hours))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun respondExtension(token: String, conversationId: String, extensionId: String,
                                 approve: Boolean, idempotencyKey: String): ReservationExtension {
        val action = if (approve) "approve" else "decline"
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/extensions/$extensionId/$action"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(PickupActionRequest(idempotencyKey))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun getPickupLocations(token: String, conversationId: String): List<SharedPickupLocation> {
        val response = ApiClientProvider.client.get(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/pickup-locations"
        ) { bearerAuth(token) }
        response.requireSuccess()
        return response.body()
    }

    suspend fun sharePickupLocation(token: String, conversationId: String, reservationId: String,
                                    source: String, idempotencyKey: String,
                                    encrypted: PreparedChatMessage): SharedPickupLocation {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/reservations/$reservationId/pickup-locations"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(SharedPickupLocationCreateRequest(idempotencyKey, source, encrypted.request.toEncryptedEnvelope()))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun revokePickupLocation(token: String, conversationId: String, locationId: String,
                                     idempotencyKey: String): SharedPickupLocation {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/pickup-locations/$locationId/revoke"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(PickupActionRequest(idempotencyKey))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun getPrivatePickupPoint(token: String, listingId: String): PrivatePickupPoint {
        val response = ApiClientProvider.client.get(
            "${ApiClientProvider.baseUrl}/listings/$listingId/private-pickup-point"
        ) { bearerAuth(token) }
        response.requireSuccess()
        return response.body()
    }

    suspend fun decryptStructuredPayload(
        accessToken: String, currentUserId: String, conversation: ChatConversation,
        payloadId: String, senderId: String, senderKeyVersion: Int, recipientKeyVersion: Int,
        ciphertextForSender: String, ciphertextForRecipient: String, signature: String, createdAt: String
    ): String {
        val message = ChatMessage(
            id = payloadId, conversationId = conversation.id, senderId = senderId,
            recipientId = if (senderId == currentUserId) conversation.peerId else currentUserId,
            senderKeyVersion = senderKeyVersion, recipientKeyVersion = recipientKeyVersion,
            ciphertextForSender = ciphertextForSender, ciphertextForRecipient = ciphertextForRecipient,
            signature = signature, createdAt = createdAt
        )
        val decrypted = decryptMessages(accessToken, currentUserId, conversation, listOf(message)).firstOrNull()
            ?: throw ChatCryptoManager.ChatCryptoException("Encrypted pickup information is unavailable.")
        if (decrypted.verificationFailed || decrypted.untrustedIdentity || decrypted.text == null) {
            throw ChatCryptoManager.ChatCryptoException("Verify chat security before opening pickup information.")
        }
        return decrypted.text
    }

    private fun ChatMessageRequest.toEncryptedEnvelope() = EncryptedChatEnvelope(
        id = id, recipientId = recipientId, senderKeyVersion = senderKeyVersion,
        recipientKeyVersion = recipientKeyVersion, ciphertextForSender = ciphertextForSender,
        ciphertextForRecipient = ciphertextForRecipient, signature = signature
    )

    suspend fun createOffer(token: String, conversationId: String, request: MarketplaceOfferCreateRequest): MarketplaceOffer {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/offers"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(request)
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun counterOffer(
        token: String,
        conversationId: String,
        offerId: String,
        request: MarketplaceOfferCreateRequest
    ): MarketplaceOffer {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/offers/$offerId/counter"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(request)
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun acceptOffer(token: String, conversationId: String, offerId: String, idempotencyKey: String): ProductReservation {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/offers/$offerId/accept"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(MarketplaceActionRequest(idempotencyKey))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun declineOffer(token: String, conversationId: String, offerId: String, idempotencyKey: String): MarketplaceOffer {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/offers/$offerId/decline"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(MarketplaceActionRequest(idempotencyKey))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun withdrawOffer(token: String, conversationId: String, offerId: String, idempotencyKey: String): MarketplaceOffer {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/offers/$offerId/withdraw"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(MarketplaceActionRequest(idempotencyKey))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun cancelReservation(
        token: String,
        conversationId: String,
        reservationId: String,
        idempotencyKey: String
    ): ProductReservation {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/reservations/$reservationId/cancel"
        ) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(MarketplaceActionRequest(idempotencyKey))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun markRead(token: String, id: String, messageId: String) {
        val response = ApiClientProvider.client.post("${ApiClientProvider.baseUrl}/chat/conversations/$id/read") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(ChatReadRequest(messageId))
        }
        response.requireSuccess()
    }

    suspend fun markDelivered(token: String, conversationId: String, messageId: String) {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/messages/$messageId/delivered"
        ) { bearerAuth(token) }
        response.requireSuccess()
    }

    suspend fun updatePresence(token: String, sessionId: String, active: Boolean) {
        val response = ApiClientProvider.client.put("${ApiClientProvider.baseUrl}/chat/presence/session") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(ChatPresenceSessionRequest(sessionId, active))
        }
        response.requireSuccess()
    }

    suspend fun setPresenceHidden(token: String, hidden: Boolean) {
        val response = ApiClientProvider.client.put("${ApiClientProvider.baseUrl}/chat/presence/privacy") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(ChatPresencePrivacyRequest(hidden))
        }
        response.requireSuccess()
    }

    suspend fun setTyping(token: String, conversationId: String, typing: Boolean) {
        val response = ApiClientProvider.client.put("${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/typing") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(ChatTypingRequest(typing))
        }
        response.requireSuccess()
    }

    suspend fun setBlocked(token: String, id: String, blocked: Boolean): ChatConversation {
        val response = ApiClientProvider.client.post("${ApiClientProvider.baseUrl}/chat/conversations/$id/block") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(ChatBlockRequest(blocked))
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun report(token: String, id: String, reason: String, selected: List<DecryptedChatMessage> = emptyList()) {
        val response = ApiClientProvider.client.post("${ApiClientProvider.baseUrl}/chat/conversations/$id/report") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(ChatReportRequest(reason, selected.take(3).map { item ->
                ChatReportEvidence(item.message.id, item.text.orEmpty(), item.attachmentIds)
            }))
        }
        response.requireSuccess()
    }

    suspend fun getSafetyNumber(
        accessToken: String,
        currentUserId: String,
        identity: ChatLocalIdentity,
        peerId: String
    ): String {
        val peerKeys = getUserKeys(accessToken, peerId).keys
        val peer = peerKeys.maxByOrNull { it.keyVersion }
            ?: throw RecipientKeysUnavailableException()
        return ChatProtocol.safetyNumber(currentUserId, identity, peerId, peer)
    }

    /** Pins the exact public-key version whose safety number the screen accepted. */
    suspend fun trustPeerIdentity(token: String, userId: String, identity: ChatLocalIdentity, peerId: String, expectedNumber: String) {
        verifyAndPinPeerKey(token, userId, identity, peerId) { number ->
            if (number != expectedNumber) {
                throw ChatCryptoManager.ChatCryptoException("Chat security changed again. Check the safety number.")
            }
            true
        }
    }

    suspend fun verifyAndPinPeerKey(
        token: String,
        userId: String,
        identity: ChatLocalIdentity,
        peerId: String,
        shouldPin: (String) -> Boolean
    ): String {
        val peer = getUserKeys(token, peerId).keys.maxByOrNull { it.keyVersion }
            ?: throw RecipientKeysUnavailableException()
        val number = ChatProtocol.safetyNumber(userId, identity, peerId, peer)
        if (!shouldPin(number)) return number
        val key = trustedKeyId(userId, peerId, peer.keyVersion)
        if (trustedKeys.getString(key, null) != keyFingerprint(peer.encryptionPublicKey, peer.signingPublicKey)) {
            rememberTrustedKey(userId, peerId, peer.keyVersion, peer.encryptionPublicKey, peer.signingPublicKey)
        }
        return number
    }

    private fun trustedKeyId(userId: String, senderId: String, version: Int) = "$userId:$senderId:$version"

    private fun keyFingerprint(encryptionKey: String, signingKey: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest("$encryptionKey\n$signingKey".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private suspend fun rememberTrustedKey(userId: String, peerId: String, version: Int, encryptionKey: String, signingKey: String) {
        withContext(Dispatchers.IO) {
            check(trustedKeys.edit().putString(trustedKeyId(userId, peerId, version), keyFingerprint(encryptionKey, signingKey)).commit()) {
                "Could not save chat security verification."
            }
        }
    }

    suspend fun getMessages(
        accessToken: String,
        conversationId: String,
        afterMessageId: String? = null,
        beforeMessageId: String? = null,
        limit: Int = ChatMessagePagination.PAGE_SIZE
    ): ChatMessagesResponse {
        require(afterMessageId == null || beforeMessageId == null) { "Use one message cursor" }
        val response = ApiClientProvider.client.get(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/messages"
        ) {
            bearerAuth(accessToken)
            url {
                parameters.append("limit", limit.toString())
                afterMessageId?.let { parameters.append("after", it) }
                beforeMessageId?.let { parameters.append("before", it) }
            }
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun prepareText(
        accessToken: String,
        currentUserId: String,
        identity: ChatLocalIdentity,
        conversation: ChatConversation,
        plainText: String,
        expectedSafetyNumber: String,
        messageId: String = UUID.randomUUID().toString(),
        attachmentIds: List<String> = emptyList(),
        productReply: ChatProductReply? = null
    ): PreparedChatMessage {
        val recipientKeys = getUserKeys(accessToken, conversation.peerId).keys
        val peerIdentity = recipientKeys.maxByOrNull { it.keyVersion }
            ?: throw RecipientKeysUnavailableException()

        if (ChatProtocol.safetyNumber(currentUserId, identity, conversation.peerId, peerIdentity) != expectedSafetyNumber) {
            throw ChatCryptoManager.ChatCryptoException("Chat security changed. Verify the safety number before sending.")
        }
        require(plainText.toByteArray(Charsets.UTF_8).size <= 400_000) { "Message is too long." }
        val contextInfo = ChatProtocol.context(conversation.id, messageId, currentUserId, conversation.peerId)
        val content = ChatProtocol.encodeContent(ChatMessageContent(plainText, attachmentIds, productReply))
        val plainBytes = content.toByteArray(Charsets.UTF_8)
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
            attachmentIds = attachmentIds,
            ciphertextForSender = Base64.encodeToString(ciphertextForSender, Base64.NO_WRAP),
            ciphertextForRecipient = Base64.encodeToString(ciphertextForRecipient, Base64.NO_WRAP),
            signature = ""
        )
        val signature = withContext(Dispatchers.IO) {
            crypto.sign(currentUserId, identity.keyVersion, unsigned.signatureInput(conversation.id, currentUserId))
        }
        return PreparedChatMessage(
            conversationId = conversation.id,
            request = unsigned.copy(signature = Base64.encodeToString(signature, Base64.NO_WRAP))
        )
    }

    suspend fun prepareAttachment(
        token: String,
        currentUserId: String,
        identity: ChatLocalIdentity,
        conversation: ChatConversation,
        expectedSafetyNumber: String,
        messageId: String,
        attachmentId: String,
        mediaType: String,
        bytes: ByteArray
    ): ChatAttachmentRequest {
        require(mediaType == "image/jpeg" || mediaType == "image/png" || mediaType == "image/webp") { "Choose a JPEG, PNG, or WebP image." }
        require(bytes.isNotEmpty() && bytes.size <= 2_000_000) { "Images must be compressed to 2 MB or less." }
        val peer = getUserKeys(token, conversation.peerId).keys.maxByOrNull { it.keyVersion }
            ?: throw RecipientKeysUnavailableException()
        if (ChatProtocol.safetyNumber(currentUserId, identity, conversation.peerId, peer) != expectedSafetyNumber) {
            throw ChatCryptoManager.ChatCryptoException("Chat security changed. Verify the safety number before sending.")
        }
        val contextInfo = ChatProtocol.attachmentContext(conversation.id, attachmentId, currentUserId, conversation.peerId)
        val senderCipher = withContext(Dispatchers.IO) { crypto.encrypt(bytes, identity.encryptionPublicKey, contextInfo) }
        val recipientCipher = withContext(Dispatchers.IO) { crypto.encrypt(bytes, peer.encryptionPublicKey, contextInfo) }
        val unsigned = ChatAttachmentRequest(
            id = attachmentId,
            messageId = messageId,
            recipientId = conversation.peerId,
            senderKeyVersion = identity.keyVersion,
            recipientKeyVersion = peer.keyVersion,
            mediaType = mediaType,
            sizeBytes = bytes.size,
            ciphertextForSender = Base64.encodeToString(senderCipher, Base64.NO_WRAP),
            ciphertextForRecipient = Base64.encodeToString(recipientCipher, Base64.NO_WRAP),
            signature = ""
        )
        val signature = withContext(Dispatchers.IO) {
            crypto.sign(currentUserId, identity.keyVersion, unsigned.signatureInput(conversation.id, currentUserId))
        }
        return unsigned.copy(signature = Base64.encodeToString(signature, Base64.NO_WRAP))
    }

    suspend fun uploadAttachment(
        token: String,
        conversationId: String,
        attachment: ChatAttachmentRequest,
        onProgress: (suspend (Long, Long?) -> Unit)? = null
    ): ChatAttachment {
        val response = ApiClientProvider.client.post("${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/attachments") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(attachment)
            if (onProgress != null) onUpload { sent, total -> onProgress(sent, total) }
        }
        response.requireSuccess()
        return response.body()
    }

    suspend fun getAttachment(token: String, conversationId: String, attachmentId: String): ChatAttachment {
        val response = ApiClientProvider.client.get(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/attachments/$attachmentId"
        ) { bearerAuth(token) }
        response.requireSuccess()
        return response.body()
    }

    suspend fun cancelAttachment(token: String, conversationId: String, attachmentId: String) {
        val response = ApiClientProvider.client.delete(
            "${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/attachments/$attachmentId"
        ) { bearerAuth(token) }
        response.requireSuccess()
    }

    suspend fun decryptAttachment(
        token: String, currentUserId: String, conversation: ChatConversation, attachment: ChatAttachment
    ): ByteArray {
        val isSender = attachment.senderId == currentUserId && attachment.recipientId == conversation.peerId
        val isRecipient = attachment.recipientId == currentUserId && attachment.senderId == conversation.peerId
        if (!conversation.containsHistory(attachment.conversationId) || (!isSender && !isRecipient)) {
            throw ChatCryptoManager.ChatCryptoException("This image belongs to another conversation.")
        }
        val senderKeys = getUserKeys(token, attachment.senderId).keys.associateBy { it.keyVersion }
        val senderKey = senderKeys[attachment.senderKeyVersion]
            ?: throw ChatCryptoManager.ChatCryptoException("The image signing key is unavailable.")
        val pinned = trustedKeys.getString(trustedKeyId(currentUserId, attachment.senderId, attachment.senderKeyVersion), null)
        if (pinned != keyFingerprint(senderKey.encryptionPublicKey, senderKey.signingPublicKey)) {
            throw ChatCryptoManager.ChatCryptoException("Verify chat security before opening this image.")
        }
        val expectedHash = if (isSender) attachment.senderCiphertextSha256 else attachment.recipientCiphertextSha256
        if (sha256Base64(attachment.ciphertext) != expectedHash) {
            throw ChatCryptoManager.ChatCryptoException("The encrypted image was changed in transit.")
        }
        val verified = withContext(Dispatchers.IO) {
            crypto.verify(senderKey.signingPublicKey, attachment.signatureInput(), Base64.decode(attachment.signature, Base64.DEFAULT))
        }
        if (!verified) throw ChatCryptoManager.ChatCryptoException("The image signature could not be verified.")
        val keyVersion = if (isSender) attachment.senderKeyVersion else attachment.recipientKeyVersion
        return withContext(Dispatchers.IO) {
            crypto.decrypt(
                currentUserId, keyVersion, Base64.decode(attachment.ciphertext, Base64.DEFAULT),
                ChatProtocol.attachmentContext(attachment.conversationId, attachment.id, attachment.senderId, attachment.recipientId)
            )
        }
    }

    fun protectLocalData(userId: String, value: String): String = Base64.encodeToString(
        crypto.protectLocalData(userId, value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP
    )

    fun unprotectLocalData(userId: String, value: String): String = String(
        crypto.unprotectLocalData(userId, Base64.decode(value, Base64.DEFAULT)), Charsets.UTF_8
    )

    fun protectLocalBytes(userId: String, value: ByteArray): ByteArray = crypto.protectLocalData(userId, value)

    fun unprotectLocalBytes(userId: String, value: ByteArray): ByteArray = crypto.unprotectLocalData(userId, value)

    suspend fun sendPrepared(accessToken: String, prepared: PreparedChatMessage): ChatMessage {
        val response = ApiClientProvider.client.post(
            "${ApiClientProvider.baseUrl}/chat/conversations/${prepared.conversationId}/messages"
        ) {
            bearerAuth(accessToken)
            contentType(ContentType.Application.Json)
            setBody(prepared.request)
        }
        response.requireSuccess()
        return response.body()
    }

    /** Verifies each sender signature before decrypting the ciphertext for this account. */
    suspend fun decryptMessages(
        accessToken: String,
        currentUserId: String,
        conversation: ChatConversation,
        messages: List<ChatMessage>,
        keyCache: MutableMap<String, Map<Int, ChatPublicKey>> = mutableMapOf()
    ): List<DecryptedChatMessage> {
        return messages.filter { it.payloadAvailable }.map { message ->
            val validParticipants = (message.senderId == currentUserId && message.recipientId == conversation.peerId) ||
                (message.senderId == conversation.peerId && message.recipientId == currentUserId)
            if (!conversation.containsHistory(message.conversationId) || !validParticipants) {
                return@map DecryptedChatMessage(message, null, verificationFailed = true)
            }
            val publicKeys = keyCache[message.senderId]
                ?: getUserKeys(accessToken, message.senderId).keys.associateBy { it.keyVersion }
                    .also { keyCache[message.senderId] = it }
            val senderKey = publicKeys[message.senderKeyVersion]
            if (senderKey == null) {
                return@map DecryptedChatMessage(message, null, verificationFailed = true)
            }
            val pinned = trustedKeys.getString(trustedKeyId(currentUserId, message.senderId, message.senderKeyVersion), null)
            if (pinned != keyFingerprint(senderKey.encryptionPublicKey, senderKey.signingPublicKey)) {
                return@map DecryptedChatMessage(message, null, untrustedIdentity = true)
            }
            val signingInput = ChatMessageRequest(
                id = message.id,
                recipientId = message.recipientId,
                senderKeyVersion = message.senderKeyVersion,
                recipientKeyVersion = message.recipientKeyVersion,
                attachmentIds = message.attachmentIds,
                ciphertextForSender = message.ciphertextForSender,
                ciphertextForRecipient = message.ciphertextForRecipient,
                signature = message.signature
            ).signatureInput(message.conversationId, message.senderId)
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
            val contextInfo = ChatProtocol.context(message.conversationId, message.id, message.senderId, message.recipientId)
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
            if (plaintext == null) return@map DecryptedChatMessage(message, null, verificationFailed = true)
            val content = runCatching { ChatProtocol.decodeContent(plaintext) }.getOrNull()
                ?: return@map DecryptedChatMessage(message, null, verificationFailed = true)
            if (content.attachmentIds != message.attachmentIds) {
                return@map DecryptedChatMessage(message, null, verificationFailed = true)
            }
            DecryptedChatMessage(message, content.text, attachmentIds = content.attachmentIds, productReply = content.productReply)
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

}
