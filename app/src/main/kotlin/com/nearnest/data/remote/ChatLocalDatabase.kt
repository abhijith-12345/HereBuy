package com.nearnest.data.remote

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.MessageDigest

@Entity(
    tableName = "chat_conversations",
    primaryKeys = ["accountId", "conversationId"],
    indices = [Index(value = ["accountId", "activityAtMillis"])]
)
data class LocalChatConversation(
    val accountId: String,
    val conversationId: String,
    val activityAtMillis: Long,
    val metadataJson: String
)

@Entity(
    tableName = "chat_messages",
    primaryKeys = ["accountId", "messageId"],
    foreignKeys = [ForeignKey(
        entity = LocalChatConversation::class,
        parentColumns = ["accountId", "conversationId"],
        childColumns = ["accountId", "conversationId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [
        Index(value = ["accountId", "conversationId", "createdAtMillis", "messageId"]),
        Index(value = ["accountId", "senderId", "createdAtMillis"]),
        Index(value = ["accountId", "recipientId", "createdAtMillis"])
    ]
)
data class LocalChatMessage(
    val accountId: String,
    val messageId: String,
    val conversationId: String,
    val senderId: String,
    val recipientId: String,
    val createdAtMillis: Long,
    val deliveryState: String,
    val payloadJson: String
)

@Entity(
    tableName = "chat_attachments",
    primaryKeys = ["accountId", "attachmentId"],
    foreignKeys = [ForeignKey(
        entity = LocalChatMessage::class,
        parentColumns = ["accountId", "messageId"],
        childColumns = ["accountId", "messageId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [
        Index(value = ["accountId", "conversationId", "messageId"]),
        Index(value = ["accountId", "messageId"])
    ]
)
data class LocalChatAttachment(
    val accountId: String,
    val attachmentId: String,
    val conversationId: String,
    val messageId: String,
    val mediaType: String,
    val localEncryptedFile: String?,
    val remoteAvailable: Boolean
)

@Entity(tableName = "chat_pending_outgoing", primaryKeys = ["accountId", "messageId"])
data class LocalPendingOutgoing(
    val accountId: String,
    val messageId: String,
    val conversationId: String,
    val retryAtMillis: Long,
    val payloadJson: String
)

@Entity(tableName = "chat_drafts", primaryKeys = ["accountId", "conversationId"])
data class LocalChatDraft(
    val accountId: String,
    val conversationId: String,
    val updatedAtMillis: Long,
    val draftJson: String
)

@Entity(tableName = "chat_sync_metadata", primaryKeys = ["accountId", "conversationId"])
data class LocalChatSyncMetadata(
    val accountId: String,
    val conversationId: String,
    val newestMessageId: String?,
    val oldestMessageId: String?,
    val historyMigrationComplete: Boolean
)

@Dao
interface ChatLocalDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertConversation(conversation: LocalChatConversation): Long

    @Update
    suspend fun updateConversation(conversation: LocalChatConversation)

    // REPLACE deletes the parent first, cascading into saved history and attachments.
    @Transaction
    suspend fun putConversation(conversation: LocalChatConversation) {
        if (insertConversation(conversation) == -1L) updateConversation(conversation)
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessage(message: LocalChatMessage): Long

    @Update
    suspend fun updateMessage(message: LocalChatMessage)

    @Transaction
    suspend fun putMessages(messages: List<LocalChatMessage>) {
        for (message in messages) {
            if (insertMessage(message) == -1L) updateMessage(message)
        }
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAttachments(attachments: List<LocalChatAttachment>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPending(pending: LocalPendingOutgoing)

    @Query("DELETE FROM chat_pending_outgoing WHERE accountId = :accountId AND messageId = :messageId")
    suspend fun removePending(accountId: String, messageId: String)

    @Query("SELECT messageId FROM chat_pending_outgoing WHERE accountId = :accountId")
    suspend fun pendingIds(accountId: String): List<String>

    @Query("SELECT * FROM chat_pending_outgoing WHERE accountId = :accountId ORDER BY retryAtMillis")
    suspend fun getPending(accountId: String): List<LocalPendingOutgoing>

    @Query("SELECT conversationId FROM chat_drafts WHERE accountId = :accountId")
    suspend fun draftConversationIds(accountId: String): List<String>

    @Query("DELETE FROM chat_drafts WHERE accountId = :accountId AND conversationId = :conversationId")
    suspend fun removeDraft(accountId: String, conversationId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putDraft(draft: LocalChatDraft)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSyncMetadata(metadata: LocalChatSyncMetadata)

    @Query("SELECT * FROM chat_messages WHERE accountId = :accountId AND conversationId = :conversationId ORDER BY createdAtMillis DESC, messageId DESC LIMIT :limit")
    suspend fun latestMessages(accountId: String, conversationId: String, limit: Int): List<LocalChatMessage>

    @Query("SELECT * FROM chat_messages WHERE accountId = :accountId AND conversationId = :conversationId ORDER BY createdAtMillis DESC, messageId DESC LIMIT 1")
    suspend fun latestMessage(accountId: String, conversationId: String): LocalChatMessage?

    @Query("SELECT * FROM chat_messages WHERE accountId = :accountId AND messageId = :messageId LIMIT 1")
    suspend fun getMessage(accountId: String, messageId: String): LocalChatMessage?

    @Query("SELECT * FROM chat_messages WHERE accountId = :accountId AND conversationId = :conversationId ORDER BY createdAtMillis ASC, messageId ASC")
    fun observeMessages(accountId: String, conversationId: String): Flow<List<LocalChatMessage>>

    @Query("SELECT * FROM chat_messages WHERE accountId = :accountId AND conversationId = :conversationId AND payloadJson LIKE '%' || :query || '%' ORDER BY createdAtMillis DESC LIMIT :limit")
    suspend fun searchMessages(accountId: String, conversationId: String, query: String, limit: Int): List<LocalChatMessage>

    @Query("""
        SELECT EXISTS(SELECT 1 FROM chat_messages WHERE accountId = :accountId AND conversationId = :conversationId
            AND createdAtMillis > :afterMillis AND payloadJson LIKE '%' || :query || '%')
    """)
    suspend fun hasMessageMatch(accountId: String, conversationId: String, query: String, afterMillis: Long): Boolean

    @Query("SELECT * FROM chat_conversations WHERE accountId = :accountId ORDER BY activityAtMillis DESC")
    fun observeConversations(accountId: String): Flow<List<LocalChatConversation>>

    @Query("SELECT * FROM chat_conversations WHERE accountId = :accountId ORDER BY activityAtMillis DESC")
    suspend fun getConversations(accountId: String): List<LocalChatConversation>

    @Query("SELECT * FROM chat_drafts WHERE accountId = :accountId AND conversationId = :conversationId LIMIT 1")
    suspend fun getDraft(accountId: String, conversationId: String): LocalChatDraft?

    @Query("SELECT * FROM chat_drafts WHERE accountId = :accountId ORDER BY updatedAtMillis DESC")
    suspend fun getDrafts(accountId: String): List<LocalChatDraft>

    @Query("SELECT * FROM chat_attachments WHERE accountId = :accountId AND conversationId = :conversationId AND attachmentId = :attachmentId LIMIT 1")
    suspend fun getAttachment(accountId: String, conversationId: String, attachmentId: String): LocalChatAttachment?

    @Query("SELECT * FROM chat_sync_metadata WHERE accountId = :accountId AND conversationId = :conversationId LIMIT 1")
    suspend fun getSyncMetadata(accountId: String, conversationId: String): LocalChatSyncMetadata?

    @Query("DELETE FROM chat_messages WHERE accountId = :accountId AND messageId = :messageId")
    suspend fun removeMessage(accountId: String, messageId: String)

    @Query("UPDATE chat_messages SET deliveryState = :state WHERE accountId = :accountId AND messageId = :messageId")
    suspend fun setDeliveryState(accountId: String, messageId: String, state: String)

    @Transaction
    suspend fun persistHistory(
        conversation: LocalChatConversation,
        messages: List<LocalChatMessage>,
        attachments: List<LocalChatAttachment>,
        sync: LocalChatSyncMetadata
    ) {
        putConversation(conversation)
        if (messages.isNotEmpty()) putMessages(messages)
        if (attachments.isNotEmpty()) putAttachments(attachments)
        putSyncMetadata(sync)
    }
}

@Database(
    entities = [
        LocalChatConversation::class,
        LocalChatMessage::class,
        LocalChatAttachment::class,
        LocalPendingOutgoing::class,
        LocalChatDraft::class,
        LocalChatSyncMetadata::class
    ],
    version = 1,
    exportSchema = false
)
abstract class ChatLocalDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatLocalDao
}

/** One encrypted database per account; key or database failures propagate and never trigger deletion. */
internal object ChatLocalDatabaseProvider {
    private val lock = Any()
    private val opened = mutableMapOf<String, ChatLocalDatabase>()

    fun get(context: Context, userId: String, crypto: ChatCryptoManager): ChatLocalDatabase = synchronized(lock) {
        val app = context.applicationContext
        val fileKey = sha256(userId)
        opened[fileKey]?.let { return@synchronized it }
        System.loadLibrary("sqlcipher")
        val key = crypto.databaseEncryptionKey(userId)
        val databaseFile = app.getDatabasePath("herebuy-chat-$fileKey.db")
        databaseFile.parentFile?.mkdirs()
        val database = Room.databaseBuilder(app, ChatLocalDatabase::class.java, databaseFile.absolutePath)
            .openHelperFactory(SupportOpenHelperFactory(key))
            .enableMultiInstanceInvalidation()
            .build()
        opened[fileKey] = database
        database
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
