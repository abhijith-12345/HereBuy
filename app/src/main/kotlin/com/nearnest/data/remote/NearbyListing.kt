// FILE GUIDE: Defines the nearby-listing data model returned by the discovery API.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Represents a single result from nearby listing discovery. */
@Serializable
data class NearbyListing(
    val id: String,
    @SerialName("seller_id") val sellerId: String,
    val title: String,
    val description: String,
    val category: String,
    val price: Double,
    @SerialName("price_minor_units") val priceMinorUnits: Long = 0L,
    @SerialName("currency_code") val currencyCode: String = "INR",
    @SerialName("currency_exponent") val currencyExponent: Int = 2,
    @SerialName("inventory_quantity") val inventoryQuantity: String = "1",
    @SerialName("reserved_quantity") val reservedQuantity: String = "0",
    @SerialName("available_quantity") val availableQuantity: String = "1",
    @SerialName("quantity_unit") val quantityUnit: String = "piece",
    @SerialName("photo_urls") val photoUrls: List<String> = emptyList(),
    @SerialName("pickup_area") val pickupArea: String,
    val status: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
    val latitude: Double,
    val longitude: Double,
    @SerialName("distance_meters") val distanceMeters: Double
) {
    /** Falls back to the major-unit price when an older API omits price_minor_units. */
    val effectivePriceMinorUnits: Long
        get() = MarketplaceMoney.resolveMinorUnits(priceMinorUnits, price, currencyExponent) ?: 0L
}
