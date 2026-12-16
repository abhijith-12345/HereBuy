package com.nearnest.data.remote

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ChatMessagePaginationTest {
    @Test fun openingStartsWithTheLatestPage() {
        val history = ChatMessagePagination()
        assertNull(history.newestMessageId)
        assertFalse(history.initialized)
        history.acceptNewerPage(page(61..90, more = true))
        assertTrue(history.initialized)
        assertTrue(history.hasEarlier)
        assertEquals("61", history.oldestMessageId)
        assertEquals("90", history.newestMessageId)
    }

    @Test fun olderHistoryDoesNotMoveTheLiveMessageCursor() {
        val history = ChatMessagePagination()
        history.acceptNewerPage(page(61..90, more = true))
        history.acceptEarlierPage(page(31..60, more = true))
        history.acceptNewerPage(page(91..95, more = false))
        assertEquals("31", history.oldestMessageId)
        assertEquals("95", history.newestMessageId)
        assertTrue(history.hasEarlier)
        history.acceptEarlierPage(page(1..30, more = false))
        assertFalse(history.hasEarlier)
        assertEquals("1", history.oldestMessageId)
        assertEquals("95", history.newestMessageId)
    }

    @Test fun pollingDoesNotRestoreExhaustedHistoryOrLoseItsCursors() {
        val history = ChatMessagePagination()
        history.acceptNewerPage(page(31..60, more = true))
        history.acceptEarlierPage(page(1..30, more = false))
        history.acceptNewerPage(page(61..90, more = true))
        history.acceptNewerPage(ChatMessagesResponse(emptyList()))
        assertFalse(history.hasEarlier)
        assertEquals("1", history.oldestMessageId)
        assertEquals("90", history.newestMessageId)
    }

    @Test fun reopeningClearsCursorsAndInvalidatesRequestsFromThePreviousOpening() {
        val history = ChatMessagePagination()
        history.acceptNewerPage(page(61..90, more = true))
        history.acceptEarlierPage(page(31..60, more = true))
        val oldGeneration = history.generation
        history.reset()
        assertNotEquals(oldGeneration, history.generation)
        assertFalse(history.initialized)
        assertFalse(history.hasEarlier)
        assertNull(history.oldestMessageId)
        assertNull(history.newestMessageId)
        history.acceptNewerPage(page(71..100, more = true))
        assertEquals("71", history.oldestMessageId)
        assertEquals("100", history.newestMessageId)
    }

    @Test fun emptyConversationCanReceiveItsFirstPage() {
        val history = ChatMessagePagination()
        history.acceptNewerPage(ChatMessagesResponse(emptyList()))
        assertTrue(history.initialized)
        assertFalse(history.hasEarlier)
        history.acceptNewerPage(page(1..2, more = false))
        assertEquals("1", history.oldestMessageId)
        assertEquals("2", history.newestMessageId)
    }

    @Test fun serverExhaustionFlagIsUsedEvenForAnExactlyFullPage() {
        val json = Json.encodeToString(ChatMessagesResponse.serializer(), page(1..30, more = false))
        val response = Json.decodeFromString(ChatMessagesResponse.serializer(), json)
        val history = ChatMessagePagination()
        history.acceptNewerPage(response)
        assertEquals(30, response.messages.size)
        assertFalse(history.hasEarlier)
        assertTrue(Json.decodeFromString(ChatMessagesResponse.serializer(), """{"messages":[],"has_more":true}""").hasMore)
    }

    private fun page(ids: IntRange, more: Boolean) = ChatMessagesResponse(ids.map { id ->
        ChatMessage(id.toString(), "conversation", "sender", "recipient", 1, 1,
            ciphertextForSender = "encrypted", ciphertextForRecipient = "encrypted", signature = "signature",
            createdAt = "2026-01-01T00:00:00Z")
    }, more)
}
