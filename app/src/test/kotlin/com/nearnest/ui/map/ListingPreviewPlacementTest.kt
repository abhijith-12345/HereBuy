package com.nearnest.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListingPreviewPlacementTest {
    private val safeArea = PreviewBounds(8, 120, 380, 710)

    @Test fun positionsAboveMarkerAndKeepsPointerAlignedNearScreenEdge() {
        val placement = place(anchorX = 25, anchorY = 500)
        assertEquals(ListingPreviewPlacement(8, 274, 17, true), placement)
    }

    @Test fun usesBelowMarkerWhenHeaderBlocksTheSpaceAbove() {
        val placement = place(anchorX = 190, anchorY = 215)
        assertEquals(ListingPreviewPlacement(40, 219, 150, false), placement)
    }

    @Test fun shiftsCardAwayFromFloatingMapControlWithoutShiftingPointer() {
        val control = PreviewBounds(350, 300, 380, 440)
        val placement = place(anchorX = 310, anchorY = 500, obstacles = listOf(control))
        assertEquals(ListingPreviewPlacement(50, 274, 260, true), placement)
    }

    @Test fun rejectsCardWhenNeitherSideFits() {
        val placement = placeListingPreview(190, 240, 300, 170, PreviewBounds(8, 120, 380, 390),
            emptyList(), 56, 0, 4)
        assertNull(placement)
    }

    private fun place(anchorX: Int, anchorY: Int, obstacles: List<PreviewBounds> = emptyList()) =
        placeListingPreview(anchorX, anchorY, 300, 170, safeArea, obstacles, 56, 0, 4)
}
