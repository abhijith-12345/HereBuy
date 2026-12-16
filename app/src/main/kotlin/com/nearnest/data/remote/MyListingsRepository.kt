// FILE GUIDE: Fetches listings owned by the signed-in seller.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest.data.remote

import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

/** Provides the seller-owned-listings API operation. */

@Serializable
private data class RestockRequest(@SerialName("idempotency_key") val key: String, val quantity: String)

class MyListingsRepository {
    suspend fun restock(token: String, listingId: String, quantity: String, key: String): ListingItem {
        val response = ApiClientProvider.client.post("${ApiClientProvider.baseUrl}/listings/$listingId/restock") {
            bearerAuth(token); contentType(ContentType.Application.Json); setBody(RestockRequest(key, quantity))
        }
        response.requireSuccess(); return response.body()
    }

    /** Fetches listings belonging to the authenticated seller. */
    suspend fun getMine(accessToken: String): List<ListingItem> {
        val response = ApiClientProvider.client.get("${ApiClientProvider.baseUrl}/listings/mine") {
            bearerAuth(accessToken)
        }
        response.requireSuccess()
        return response.body()
    }
}
