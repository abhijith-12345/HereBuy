package com.nearnest.ui.home

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.ScrollView

/** Applies timeline positions after measurement, including consecutive updates in one frame. */
internal class ChatTimelineScrollView(context: Context) : ScrollView(context) {
    private var followingLatest = false
    private var anchor: View? = null
    private var anchorOffset = 0
    private var fallbackScrollY = 0

    init {
        // Message actions must not take initial focus and scroll the history away from its end.
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_BEFORE_DESCENDANTS
    }

    fun followLatest() {
        followingLatest = true
        anchor = null
        requestLayout()
    }

    fun stopFollowingLatest() {
        followingLatest = false
        anchor = null
    }

    fun preservePosition(view: View?, offset: Int, previousScrollY: Int) {
        if (followingLatest || anchor != null) return
        anchor = view
        anchorOffset = offset
        fallbackScrollY = previousScrollY
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) stopFollowingLatest()
        return super.dispatchTouchEvent(event)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val content = getChildAt(0) ?: return
        if (followingLatest) {
            scrollTo(0, (content.height - height + paddingTop + paddingBottom).coerceAtLeast(0))
        } else {
            anchor?.let { row ->
                val target = if (row.parent === content) row.top - anchorOffset else fallbackScrollY
                scrollTo(0, target.coerceAtLeast(0))
            }
        }
        anchor = null
    }
}
