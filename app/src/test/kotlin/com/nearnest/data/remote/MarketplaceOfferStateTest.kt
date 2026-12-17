package com.nearnest.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarketplaceOfferStateTest {
    @Test
    fun findsPendingCounterofferForAnotherProductInTheThread() {
        val old = event("old", "COUNTERED")
        val pending = event("counter", "PENDING")
        val closed = event("other-product", "DECLINED")
        assertEquals(pending.offer, listOf(old, pending, closed).pendingOffer())
    }

    @Test
    fun terminalOffersDoNotBlockStartingAnotherOffer() {
        val events = listOf("WITHDRAWN", "DECLINED", "EXPIRED", "ACCEPTED", "COUNTERED")
            .map { event(it, it) }
        assertNull(events.pendingOffer())
    }

    private fun event(id: String, status: String): MarketplaceEvent {
        val time = "2026-12-18T00:00:00Z"
        val offer = MarketplaceOffer(
            id = id, conversationId = "chat", listingId = "listing-$id", listingTitleSnapshot = "Product",
            creatorId = "buyer", creatorDisplayName = "Buyer", recipientId = "seller", quantity = "1",
            quantityUnit = "piece", originalUnitPriceMinor = 100, originalTotalMinor = 100,
            proposedTotalMinor = 90, currencyCode = "INR", currencyExponent = 2, status = status,
            createdAt = time, expiresAt = "2026-12-19T00:00:00Z", updatedAt = time
        )
        return MarketplaceEvent("event-$id", "chat", "OFFER", time, offer = offer)
    }
}
