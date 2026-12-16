package com.nearnest.data.remote

import java.io.File
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** Small, disposable snapshots of previously verified history; callers serialize disk access. */
internal class ChatHistoryCache(
    private val directory: File,
    private val protect: (String, ByteArray) -> ByteArray,
    private val unprotect: (String, ByteArray) -> ByteArray
) {
    @Serializable
    private data class Snapshot(
        val version: Int = 1,
        val userId: String,
        val conversationId: String,
        val peerId: String,
        val keyVersion: Int,
        val safetyNumber: String,
        val messages: List<DecryptedChatMessage>
    )

    fun load(userId: String, conversation: ChatConversation, keyVersion: Int, safetyNumber: String): List<DecryptedChatMessage>? =
        runCatching {
            val file = file(userId, conversation.id)
            if (!file.exists() || file.length() > 2_000_000) return null
            val plaintext = unprotect(userId, file.readBytes())
            val snapshot = try {
                Json.decodeFromString<Snapshot>(plaintext.toString(Charsets.UTF_8))
            } finally { plaintext.fill(0) }
            if (snapshot.version != 1 || snapshot.userId != userId || snapshot.conversationId != conversation.id ||
                snapshot.peerId != conversation.peerId || snapshot.keyVersion != keyVersion ||
                snapshot.safetyNumber != safetyNumber || snapshot.messages.size > ChatMessagePagination.PAGE_SIZE ||
                !validMessages(userId, conversation, snapshot.messages)) return null
            snapshot.messages
        }.getOrNull()

    fun save(userId: String, conversation: ChatConversation, keyVersion: Int, safetyNumber: String, messages: List<DecryptedChatMessage>) {
        val recent = messages.distinctBy { it.message.id }.sortedWith(
            compareBy<DecryptedChatMessage> { item ->
                runCatching { OffsetDateTime.parse(item.message.createdAt).toInstant() }.getOrElse {
                    LocalDateTime.parse(item.message.createdAt).toInstant(ZoneOffset.UTC)
                }
            }.thenBy { it.message.id }
        ).takeLast(ChatMessagePagination.PAGE_SIZE)
        if (!validMessages(userId, conversation, recent)) return
        val target = file(userId, conversation.id)
        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        val plaintext = Json.encodeToString(Snapshot(userId = userId, conversationId = conversation.id,
            peerId = conversation.peerId, keyVersion = keyVersion, safetyNumber = safetyNumber, messages = recent))
            .toByteArray(Charsets.UTF_8)
        val encrypted = try { protect(userId, plaintext) } finally { plaintext.fill(0) }
        val temporary = File(target.parentFile, target.name + ".tmp")
        try {
            temporary.writeBytes(encrypted)
            if (target.exists()) check(target.delete())
            check(temporary.renameTo(target))
        } finally { temporary.delete() }
        // Bound storage per signed-in account; this is a preview cache, not the history source.
        target.parentFile!!.listFiles { file -> file.extension == "enc" }
            ?.sortedByDescending { it.lastModified() }?.drop(50)?.forEach { it.delete() }
    }

    private fun validMessages(userId: String, conversation: ChatConversation, messages: List<DecryptedChatMessage>) =
        messages.all { item ->
            !item.verificationFailed && !item.untrustedIdentity && item.text != null &&
                conversation.containsHistory(item.message.conversationId) &&
                ((item.message.senderId == userId && item.message.recipientId == conversation.peerId) ||
                    (item.message.senderId == conversation.peerId && item.message.recipientId == userId))
        }

    private fun file(userId: String, conversationId: String) =
        File(File(directory, hash(userId)), hash(conversationId) + ".enc")

    private fun hash(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
