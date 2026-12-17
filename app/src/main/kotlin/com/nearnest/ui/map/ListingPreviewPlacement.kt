package com.nearnest.ui.map

internal data class PreviewBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun intersects(other: PreviewBounds): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top
}

internal data class ListingPreviewPlacement(val left: Int, val top: Int, val pointerX: Int, val above: Boolean)

internal fun placeListingPreview(
    anchorX: Int,
    anchorY: Int,
    width: Int,
    height: Int,
    bounds: PreviewBounds,
    obstacles: List<PreviewBounds>,
    pinHeight: Int,
    tipInset: Int,
    belowGap: Int
): ListingPreviewPlacement? {
    if (width > bounds.right - bounds.left || height > bounds.bottom - bounds.top) return null
    val minLeft = maxOf(bounds.left, anchorX - width + tipInset)
    val maxLeft = minOf(bounds.right - width, anchorX - tipInset)
    if (minLeft > maxLeft) return null
    val center = (anchorX - width / 2).coerceIn(minLeft, maxLeft)

    for (above in listOf(true, false)) {
        val top = if (above) anchorY - pinHeight - height else anchorY + belowGap
        if (top < bounds.top || top + height > bounds.bottom) continue
        val candidates = mutableListOf(center)
        for (obstacle in obstacles) {
            if (top < obstacle.bottom && top + height > obstacle.top) {
                candidates.add((obstacle.left - width).coerceIn(minLeft, maxLeft))
                candidates.add(obstacle.right.coerceIn(minLeft, maxLeft))
            }
        }
        val left = candidates.sortedBy { kotlin.math.abs(it - center) }.firstOrNull { x ->
            obstacles.none { it.intersects(PreviewBounds(x, top, x + width, top + height)) }
        } ?: continue
        return ListingPreviewPlacement(left, top, anchorX - left, above)
    }
    return null
}
