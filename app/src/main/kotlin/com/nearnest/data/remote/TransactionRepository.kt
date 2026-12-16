package com.nearnest.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.ContentType
import io.ktor.http.contentType
import java.util.UUID

@Serializable
data class TransactionProduct(val title: String, val description: String = "",
    @SerialName("photo_urls") val photoUrls: List<String> = emptyList(),
    @SerialName("listing_id") val listingId: String? = null)
@Serializable
data class TransactionAuditEntry(val action: String, @SerialName("actor_id") val actorId: String? = null,
    val detail: String? = null, @SerialName("created_at") val createdAt: String)
@Serializable
data class TransactionPickup(val id: String, val status: String, @SerialName("scheduled_at") val scheduledAt: String)
@Serializable
data class TransactionIssue(val id: String, @SerialName("reporter_id") val reporterId: String? = null,
    val category: String, @SerialName("created_at") val createdAt: String,
    @SerialName("resolved_at") val resolvedAt: String? = null,
    @SerialName("encrypted_description") val encryptedDescription: EncryptedChatEnvelope? = null)
@Serializable
data class TransactionPrivateIssue(@SerialName("transaction_id") val transactionId: String, val category: String, val description: String)
@Serializable
data class PurchaseTransaction(
    val id: String,
    @SerialName("reservation_id") val reservationId: String,
    @SerialName("offer_id") val offerId: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("listing_id") val listingId: String? = null,
    @SerialName("buyer_id") val buyerId: String,
    @SerialName("seller_id") val sellerId: String,
    @SerialName("buyer_name") val buyerName: String,
    @SerialName("seller_name") val sellerName: String,
    @SerialName("product_snapshot") val product: TransactionProduct,
    val quantity: String,
    @SerialName("quantity_unit") val quantityUnit: String,
    @SerialName("agreed_total_minor") val agreedTotalMinor: Long,
    @SerialName("currency_code") val currencyCode: String,
    @SerialName("currency_exponent") val currencyExponent: Int,
    val status: String,
    @SerialName("buyer_confirmed_at") val buyerConfirmedAt: String? = null,
    @SerialName("seller_confirmed_at") val sellerConfirmedAt: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("completed_at") val completedAt: String? = null,
    @SerialName("cancellation_reason") val cancellationReason: String? = null,
    val timeline: List<TransactionAuditEntry> = emptyList(),
    val pickups: List<TransactionPickup> = emptyList(),
    val issues: List<TransactionIssue> = emptyList()
) {
    fun canConfirm(userId: String): Boolean = status in setOf("ACTIVE", "AWAITING_CONFIRMATION") &&
        when (userId) { buyerId -> buyerConfirmedAt == null; sellerId -> sellerConfirmedAt == null; else -> false }
    fun canCancel(userId: String): Boolean = userId in setOf(buyerId, sellerId) && status == "ACTIVE" &&
        buyerConfirmedAt == null && sellerConfirmedAt == null
    fun confirmationAction(userId: String): String {
        require(userId == buyerId || userId == sellerId)
        return if (userId == buyerId) "confirm-received" else "confirm-handover"
    }
}
@Serializable
data class TransactionPage(val items: List<PurchaseTransaction>, @SerialName("has_more") val hasMore: Boolean)
@Serializable
data class TransactionActionRequest(@SerialName("idempotency_key") val idempotencyKey: String,
    val reason: String? = null, val category: String? = null,
    @SerialName("encrypted_description") val encryptedDescription: EncryptedChatEnvelope? = null)

class TransactionRepository {
    suspend fun conversation(token: String, conversationId: String): List<PurchaseTransaction> {
        val response = ApiClientProvider.client.get("${ApiClientProvider.baseUrl}/chat/conversations/$conversationId/transactions") { bearerAuth(token) }
        response.requireSuccess(); return response.body()
    }
    suspend fun details(token: String, id: String): PurchaseTransaction {
        val response = ApiClientProvider.client.get("${ApiClientProvider.baseUrl}/transactions/$id") { bearerAuth(token) }
        response.requireSuccess(); return response.body()
    }
    suspend fun history(token: String, role: String, status: String?, offset: Int): TransactionPage {
        val response = ApiClientProvider.client.get("${ApiClientProvider.baseUrl}/transactions") {
            bearerAuth(token); parameter("role", role); parameter("offset", offset)
            status?.let { parameter("status", it) }
        }
        response.requireSuccess(); return response.body()
    }
    suspend fun action(token: String, id: String, action: String, reason: String? = null, category: String? = null, encryptedDescription: EncryptedChatEnvelope? = null, idempotencyKey: String? = null): PurchaseTransaction {
        // Stable across timeouts and app restarts, scoped to the exact requested operation.
        val key = idempotencyKey ?: UUID.nameUUIDFromBytes("$id:$action:$reason:$category".toByteArray()).toString()
        val response = ApiClientProvider.client.post("${ApiClientProvider.baseUrl}/transactions/$id/$action") {
            bearerAuth(token); contentType(ContentType.Application.Json)
            setBody(TransactionActionRequest(key, reason, category, encryptedDescription))
        }
        response.requireSuccess(); return response.body()
    }
}
