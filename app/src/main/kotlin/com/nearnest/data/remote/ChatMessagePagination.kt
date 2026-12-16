package com.nearnest.data.remote

/** Independent cursors keep loading older history from changing the live-message cursor. */
class ChatMessagePagination {
    var generation = 0
        private set
    var initialized = false
        private set
    var hasEarlier = false
        private set
    var oldestMessageId: String? = null
        private set
    var newestMessageId: String? = null
        private set

    fun reset() {
        generation++
        initialized = false
        hasEarlier = false
        oldestMessageId = null
        newestMessageId = null
    }

    fun acceptNewerPage(page: ChatMessagesResponse) {
        if (oldestMessageId == null) {
            oldestMessageId = page.messages.firstOrNull()?.id
            hasEarlier = page.hasMore
        }
        page.messages.lastOrNull()?.let { newestMessageId = it.id }
        initialized = true
    }

    fun acceptEarlierPage(page: ChatMessagesResponse) {
        page.messages.firstOrNull()?.let { oldestMessageId = it.id }
        hasEarlier = page.hasMore
    }

    companion object {
        const val PAGE_SIZE = 30
    }
}
