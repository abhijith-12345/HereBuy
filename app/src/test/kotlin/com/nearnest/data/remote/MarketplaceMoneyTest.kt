package com.nearnest.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigDecimal
import java.util.Locale

class MarketplaceMoneyTest {
    @Test
    fun calculatesWithMinorUnitsAndExactDecimalQuantities() {
        assertEquals(16_000L, MarketplaceMoney.originalTotalMinor(8_000L, BigDecimal("2")))
        assertEquals(5_005L, MarketplaceMoney.originalTotalMinor(10_010L, BigDecimal("0.5")))
        assertEquals(14_000L, MarketplaceMoney.majorToMinor("140.00", 2))
    }

    @Test
    fun honorsUnitPrecisionAndRejectsInvalidOfferAmounts() {
        assertEquals(BigDecimal("1.25"), MarketplaceMoney.parseQuantity("1.250", "kg"))
        assertThrows(IllegalArgumentException::class.java) { MarketplaceMoney.parseQuantity("1.5", "piece") }
        assertThrows(IllegalArgumentException::class.java) { MarketplaceMoney.majorToMinor("140.001", 2) }
        assertThrows(IllegalArgumentException::class.java) { MarketplaceMoney.majorToMinor("-1", 2) }
    }

    @Test
    fun formatsUsingTheListingCurrencyCode() {
        val inr = MarketplaceMoney.formatMinor(14_000L, "INR", 2, Locale("en", "IN"))
        val jpy = MarketplaceMoney.formatMinor(140L, "JPY", 0, Locale.JAPAN)
        assertTrue(inr.contains("140.00"))
        assertTrue(jpy.contains("140"))
        assertNotEquals(inr, jpy)
    }
}
