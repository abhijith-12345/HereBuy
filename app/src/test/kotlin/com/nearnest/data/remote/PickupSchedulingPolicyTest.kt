package com.nearnest.data.remote

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class PickupSchedulingPolicyTest {
    private val now = Instant.parse("2026-12-16T12:00:00Z")
    private val expires = Instant.parse("2026-12-17T12:00:00Z")

    @Test fun rejectsPastPickupTimes() {
        assertEquals(PickupSchedulingPolicy.Result.PAST,
            PickupSchedulingPolicy.validate(now, expires, now))
    }

    @Test fun requiresApprovedExtensionForTimesAfterExpiry() {
        assertEquals(PickupSchedulingPolicy.Result.AFTER_RESERVATION_EXPIRY,
            PickupSchedulingPolicy.validate(expires.plusSeconds(1), expires, now))
        assertEquals(PickupSchedulingPolicy.Result.VALID,
            PickupSchedulingPolicy.validate(expires, expires, now))
    }

    @Test fun roundsExtensionRequestsUpToWholeHours() {
        assertEquals(1, PickupSchedulingPolicy.extensionHours(expires.plusSeconds(1), expires))
        assertEquals(3, PickupSchedulingPolicy.extensionHours(expires.plusSeconds(7_201), expires))
    }

    @Test fun remindersAlreadyPassedAtConfirmationAreSkipped() {
        assertEquals(listOf(15), PickupSchedulingPolicy.reminderOffsets(now.plusSeconds(30 * 60L), now))
        assertEquals(listOf(60, 15), PickupSchedulingPolicy.reminderOffsets(now.plusSeconds(2 * 3_600L), now))
    }

    @Test fun deniedForegroundPermissionDoesNotEnableCurrentLocation() {
        assertEquals(false, PickupLocationPolicy.hasForegroundPermission(fineGranted = false, coarseGranted = false))
        assertEquals(true, PickupLocationPolicy.hasForegroundPermission(fineGranted = false, coarseGranted = true))
    }

    @Test fun explicitDirectionsUrisUseTheSharedDestination() {
        assertEquals("google.navigation:q=12.5,77.25", PickupLocationPolicy.googleNavigationUri(12.5, 77.25))
        assertEquals("geo:0,0?q=12.5,77.25", PickupLocationPolicy.genericMapUri(12.5, 77.25))
        assertEquals(false, PickupLocationPolicy.hasValidCoordinates(91.0, 77.0))
        assertEquals(true, PickupLocationPolicy.hasValidCoordinates(12.5, 77.25))
    }
}
