package com.nearnest.data.remote

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** Decimal-safe helpers used by the offer sheet and reservation cards. */
object MarketplaceMoney {
    private val wholeUnits = setOf("piece", "pack")

    fun quantityStep(unit: String): BigDecimal =
        if (unit.lowercase(Locale.ROOT) in wholeUnits) BigDecimal.ONE else BigDecimal("0.001")

    fun parseQuantity(value: String, unit: String): BigDecimal {
        val quantity = value.trim().toBigDecimalOrNull() ?: throw IllegalArgumentException("Enter a valid quantity.")
        if (quantity <= BigDecimal.ZERO) throw IllegalArgumentException("Quantity must be greater than zero.")
        val step = quantityStep(unit)
        if (quantity.remainder(step).compareTo(BigDecimal.ZERO) != 0) {
            throw IllegalArgumentException("This unit does not support that quantity precision.")
        }
        return quantity.stripTrailingZeros()
    }

    fun originalTotalMinor(unitPriceMinor: Long, quantity: BigDecimal): Long =
        BigDecimal.valueOf(unitPriceMinor).multiply(quantity)
            .setScale(0, RoundingMode.HALF_UP).longValueExact()

    fun majorToMinor(value: String, exponent: Int): Long {
        require(exponent in 0..3) { "Unsupported currency precision." }
        val amount = value.trim().toBigDecimalOrNull() ?: throw IllegalArgumentException("Enter a valid offer amount.")
        require(amount >= BigDecimal.ZERO) { "Offer amount cannot be negative." }
        return try {
            amount.movePointRight(exponent).setScale(0, RoundingMode.UNNECESSARY).longValueExact()
        } catch (error: ArithmeticException) {
            throw IllegalArgumentException("Offer amount has unsupported precision or is too large.", error)
        }
    }

    fun minorToMajor(value: Long, exponent: Int): BigDecimal = BigDecimal.valueOf(value, exponent)

    /** Uses the major-unit price when an older API omits the minor-unit field. */
    fun resolveMinorUnits(minorUnits: Long?, majorAmount: Double?, exponent: Int): Long? {
        if (minorUnits != null && minorUnits != 0L) return minorUnits
        if (majorAmount == null) return minorUnits
        if (majorAmount == 0.0) return minorUnits ?: 0L
        require(exponent in 0..3) { "Unsupported currency precision." }
        require(majorAmount.isFinite() && majorAmount > 0.0) { "Invalid major-unit price." }
        return BigDecimal.valueOf(majorAmount)
            .movePointRight(exponent)
            .setScale(0, RoundingMode.HALF_UP)
            .longValueExact()
    }

    fun formatMinor(value: Long, currencyCode: String, exponent: Int, locale: Locale = Locale.getDefault()): String {
        val currency = runCatching { Currency.getInstance(currencyCode) }.getOrNull()
            ?: return "$currencyCode ${minorToMajor(value, exponent).toPlainString()}"
        return NumberFormat.getCurrencyInstance(locale).apply {
            this.currency = currency
            minimumFractionDigits = exponent
            maximumFractionDigits = exponent
            roundingMode = RoundingMode.UNNECESSARY
        }.format(minorToMajor(value, exponent))
    }

    fun formatQuantity(value: String, unit: String): String {
        val decimal = value.toBigDecimalOrNull() ?: return "$value $unit"
        return "${decimal.stripTrailingZeros().toPlainString()} $unit"
    }
}
