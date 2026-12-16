// FILE GUIDE: Sends new listing data to the authenticated listings API.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest.data.remote

import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Sends a validated seller listing to the backend and checks its response. */

class CreateListingRepository {
    /** Creates a listing through the authenticated backend API. */
    suspend fun createListing(
        accessToken: String,
        title: String,
        description: String,
        category: String,
        price: Double,
        pickupArea: String,
        latitude: Double,
        longitude: Double,
        photoUrls: List<String> = emptyList(),
        priceMinorUnits: Long = kotlin.math.round(price * 100.0).toLong(),
        inventoryQuantity: String = "1",
        quantityUnit: String = "piece",
        currencyCode: String = "INR",
        currencyExponent: Int = 2
    ) {
        val response = ApiClientProvider.client.post("${ApiClientProvider.baseUrl}/listings") {
            bearerAuth(accessToken)
            contentType(ContentType.Application.Json)
            setBody(
                NewListing(
                    title = title,
                    description = description,
                    category = category,
                    price = price,
                    priceMinorUnits = priceMinorUnits,
                    inventoryQuantity = inventoryQuantity,
                    quantityUnit = quantityUnit,
                    currencyCode = currencyCode,
                    currencyExponent = currencyExponent,
                    photoUrls = photoUrls,
                    pickupArea = pickupArea,
                    latitude = latitude,
                    longitude = longitude
                )
            )
        }
        response.requireSuccess()
    }
}

@Serializable
/** JSON body sent to the create-listing endpoint. */
private data class NewListing(
    val title: String,
    val description: String,
    val category: String,
    val price: Double,
    @SerialName("price_minor_units") val priceMinorUnits: Long,
    @SerialName("currency_code") val currencyCode: String,
    @SerialName("currency_exponent") val currencyExponent: Int,
    @SerialName("inventory_quantity") val inventoryQuantity: String,
    @SerialName("quantity_unit") val quantityUnit: String,
    @SerialName("photo_urls") val photoUrls: List<String> = emptyList(),
    @SerialName("pickup_area") val pickupArea: String,
    val latitude: Double,
    val longitude: Double
)
