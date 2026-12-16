package com.nearnest.data.remote

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString

class TransactionPolicyTest {
    private fun transaction(status: String = "ACTIVE", buyer: String? = null, seller: String? = null) = PurchaseTransaction(
        id = "tx", reservationId = "r", offerId = "offer", conversationId = "conversation",
        buyerId = "buyer", sellerId = "seller", buyerName = "Buyer", sellerName = "Seller",
        product = TransactionProduct("Apples", "Harvest snapshot", listOf("data:image/jpeg;base64,cGhvdG8=")),
        quantity = "2.125", quantityUnit = "kg", agreedTotalMinor = 14000, currencyCode = "INR", currencyExponent = 2,
        status = status, buyerConfirmedAt = buyer, sellerConfirmedAt = seller,
        createdAt = "2026-12-17T00:00:00Z", updatedAt = "2026-12-17T00:00:00Z")
    @Test fun confirmationMatchesRoleAndNeverOffersOutsidersAnAction() {
        val t = transaction()
        assertTrue(t.canConfirm("buyer")); assertTrue(t.canConfirm("seller")); assertFalse(t.canConfirm("outsider"))
        assertEquals("confirm-received", t.confirmationAction("buyer"))
        assertEquals("confirm-handover", t.confirmationAction("seller"))
    }
    @Test fun oneConfirmationBlocksCancellationAndRepeatedConfirmation() {
        val t = transaction("AWAITING_CONFIRMATION", buyer = "server-time")
        assertFalse(t.canCancel("buyer")); assertFalse(t.canCancel("seller"))
        assertFalse(t.canConfirm("buyer")); assertTrue(t.canConfirm("seller"))
        assertEquals("AWAITING_CONFIRMATION", t.status)
    }
    @Test fun terminalAndDisputedTransactionsCannotCompleteOrCancelLocally() {
        listOf("COMPLETED", "CANCELLED", "EXPIRED", "DISPUTED").forEach { state ->
            val t = transaction(state)
            assertFalse(t.canConfirm("buyer")); assertFalse(t.canConfirm("seller"))
            assertFalse(t.canCancel("buyer")); assertFalse(t.canCancel("seller"))
        }
    }
    @Test fun cancellationIsAvailableOnlyBeforeEitherPhysicalConfirmation() {
        assertTrue(transaction().canCancel("buyer")); assertTrue(transaction().canCancel("seller"))
        assertFalse(transaction().canCancel("outsider"))
        assertFalse(transaction(seller = "server-time").canCancel("buyer"))
    }
    @Test fun snapshotsAndExactAmountsSurviveHistorySerialization() {
        val t = transaction("COMPLETED", "buyer-time", "seller-time")
        val decoded = Json.decodeFromString<PurchaseTransaction>(Json.encodeToString(t))
        assertEquals(t, decoded)
        assertEquals("2.125", decoded.quantity); assertEquals(14000L, decoded.agreedTotalMinor)
        assertEquals("Harvest snapshot", decoded.product.description)
    }
    @Test fun optionalPrivateIssueBindsDescriptionToTransactionAndCategory() {
        val value = TransactionPrivateIssue("tx-one", "QUANTITY_MISMATCH", "Private details")
        val decoded = Json.decodeFromString<TransactionPrivateIssue>(Json.encodeToString(value))
        assertEquals("tx-one", decoded.transactionId); assertEquals("QUANTITY_MISMATCH", decoded.category)
    }
}
