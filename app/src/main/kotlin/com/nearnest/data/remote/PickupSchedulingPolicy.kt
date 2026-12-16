package com.nearnest.data.remote

import java.time.Duration
import java.time.Instant

/** Pure client-side guards used before making server-authoritative pickup requests. */
object PickupSchedulingPolicy {
    enum class Result { PAST, AFTER_RESERVATION_EXPIRY, VALID }

    fun validate(scheduledAt: Instant, reservationExpiresAt: Instant, now: Instant = Instant.now()): Result = when {
        !scheduledAt.isAfter(now) -> Result.PAST
        scheduledAt.isAfter(reservationExpiresAt) -> Result.AFTER_RESERVATION_EXPIRY
        else -> Result.VALID
    }

    fun extensionHours(scheduledAt: Instant, reservationExpiresAt: Instant): Int =
        Duration.between(reservationExpiresAt, scheduledAt).toHours()
            .let { hours -> if (Duration.between(reservationExpiresAt, scheduledAt).minusHours(hours).isZero) hours.toInt() else hours.toInt() + 1 }
            .coerceAtLeast(1)

    /** Returns reminder offsets that can still be honored when a pickup is confirmed. */
    fun reminderOffsets(scheduledAt: Instant, confirmedAt: Instant): List<Int> =
        listOf(60, 15).filter { scheduledAt.minusSeconds(it * 60L).isAfter(confirmedAt) }
}

/** Pure location/navigation decisions that are easy to verify without a live Android device. */
object PickupLocationPolicy {
    fun hasForegroundPermission(fineGranted: Boolean, coarseGranted: Boolean): Boolean = fineGranted || coarseGranted

    fun hasValidCoordinates(latitude: Double, longitude: Double): Boolean =
        latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0

    fun coordinateText(latitude: Double, longitude: Double): String = "$latitude,$longitude"
    fun googleNavigationUri(latitude: Double, longitude: Double): String =
        "google.navigation:q=${coordinateText(latitude, longitude)}"
    fun genericMapUri(latitude: Double, longitude: Double): String =
        "geo:0,0?q=${coordinateText(latitude, longitude)}"
}
