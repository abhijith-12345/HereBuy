package com.nearnest.data.remote

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatLocalDatabaseTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun sqlCipherStoresMessagesEncryptedAndSeparatesAccounts() = runBlocking {
        val suffix = SecureRandom().nextInt().toUInt().toString(16)
        val firstAccount = "instrumented-first-$suffix"
        val secondAccount = "instrumented-second-$suffix"
        val crypto = ChatCryptoManager(context)
        val firstDatabase = ChatLocalDatabaseProvider.get(context, firstAccount, crypto)
        val secondDatabase = ChatLocalDatabaseProvider.get(context, secondAccount, crypto)
        val conversationId = "conversation-$suffix"
        val messageId = "message-$suffix"
        val secret = "private-chat-sentinel-$suffix"

        try {
            firstDatabase.chatDao().persistHistory(
                LocalChatConversation(firstAccount, conversationId, 1L, "{}"),
                listOf(LocalChatMessage(
                    firstAccount, messageId, conversationId, "sender", firstAccount,
                    1L, "DELIVERED_LOCAL", "{\"text\":\"$secret\"}"
                )),
                emptyList(),
                LocalChatSyncMetadata(firstAccount, conversationId, messageId, messageId, true)
            )

            assertNotNull(firstDatabase.chatDao().getMessage(firstAccount, messageId))
            assertNull(secondDatabase.chatDao().getMessage(secondAccount, messageId))

            val databaseFile = context.getDatabasePath("herebuy-chat-${sha256(firstAccount)}.db")
            assertTrue("SQLCipher database file should exist", databaseFile.isFile)
            val encryptedBytes = databaseFile.readBytes()
            try {
                assertFalse("Database file must not expose saved plaintext", String(encryptedBytes, Charsets.ISO_8859_1).contains(secret))
            } finally {
                encryptedBytes.fill(0)
            }

            var openedAsPlainSqlite = false
            try {
                SQLiteDatabase.openDatabase(databaseFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use {
                    openedAsPlainSqlite = true
                }
            } catch (_: SQLiteException) {
                // Expected: the file has no plaintext SQLite header and requires its SQLCipher key.
            }
            assertFalse("Unkeyed Android SQLite must not open the encrypted database", openedAsPlainSqlite)
        } finally {
            firstDatabase.close()
            secondDatabase.close()
            deleteDatabaseFiles(firstAccount)
            deleteDatabaseFiles(secondAccount)
        }
    }

    @Test
    fun databaseKeysAreRandomAccountScopedAndKeystoreWrappedInPreferences() {
        val suffix = SecureRandom().nextInt().toUInt().toString(16)
        val accountA = "instrumented-key-a-$suffix"
        val accountB = "instrumented-key-b-$suffix"
        val crypto = ChatCryptoManager(context)
        val keyA = crypto.databaseEncryptionKey(accountA)
        val keyBAgain = crypto.databaseEncryptionKey(accountA)
        val keyB = crypto.databaseEncryptionKey(accountB)
        val storedA = context.getSharedPreferences("herebuy_chat_private_keys", Context.MODE_PRIVATE)
            .getString("db_${sha256(accountA)}", null)

        try {
            assertArrayEquals(keyA, keyBAgain)
            assertTrue("Each account receives a different random database key", !keyA.contentEquals(keyB))
            assertNotNull("Wrapped database key should be persisted", storedA)
            assertFalse("SharedPreferences must not contain the plaintext database key", storedA!!.let {
                Base64.decode(it, Base64.NO_WRAP).contentEquals(keyA)
            })
        } finally {
            keyA.fill(0)
            keyBAgain.fill(0)
            keyB.fill(0)
            context.getSharedPreferences("herebuy_chat_private_keys", Context.MODE_PRIVATE).edit()
                .remove("db_${sha256(accountA)}").remove("db_${sha256(accountB)}").commit()
        }
    }

    private fun deleteDatabaseFiles(accountId: String) {
        val file = context.getDatabasePath("herebuy-chat-${sha256(accountId)}.db")
        listOf(file, File(file.path + "-wal"), File(file.path + "-shm"), File(file.path + "-journal"))
            .forEach { it.delete() }
        context.getSharedPreferences("herebuy_chat_private_keys", Context.MODE_PRIVATE).edit()
            .remove("db_${sha256(accountId)}").commit()
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
