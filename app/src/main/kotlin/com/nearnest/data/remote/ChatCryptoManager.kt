package com.nearnest.data.remote

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.hybrid.HybridConfig
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Creates per-account HPKE and ECDSA keys. Private HPKE keysets are wrapped by an AES key in
 * Android Keystore; signing private keys are non-exportable Android Keystore keys.
 */
class ChatCryptoManager(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(KEY_PREFERENCES, Context.MODE_PRIVATE)

    init {
        HybridConfig.register()
    }

    fun localKeyVersion(userId: String): Int? =
        if (preferences.contains(versionPreferenceKey(userId))) preferences.getInt(versionPreferenceKey(userId), 0) else null

    fun rememberKeyVersion(userId: String, keyVersion: Int) {
        check(preferences.edit().putInt(versionPreferenceKey(userId), keyVersion).commit()) { "Could not save the chat key version." }
    }

    fun publicIdentity(userId: String, keyVersion: Int, persistVersion: Boolean = false, createIfMissing: Boolean = true): ChatLocalIdentity {
        val privateKeyset = getPrivateKeyset(userId, keyVersion, createIfMissing = createIfMissing)
        val publicKeyset = privateKeyset.publicKeysetHandle
        val publicJson = TinkJsonProtoKeysetFormat.serializeKeysetWithoutSecret(publicKeyset)
        val signingPair = getOrCreateSigningKeyPair(userId, keyVersion, createIfMissing)
        if (persistVersion) rememberKeyVersion(userId, keyVersion)
        return ChatLocalIdentity(
            keyVersion = keyVersion,
            encryptionPublicKey = publicJson,
            signingPublicKey = Base64.encodeToString(signingPair.public.encoded, Base64.NO_WRAP)
        )
    }

    fun encrypt(plainText: ByteArray, publicKeyJson: String, contextInfo: ByteArray): ByteArray {
        return ChatProtocol.encrypt(plainText, publicKeyJson, contextInfo)
    }

    fun decrypt(userId: String, keyVersion: Int, ciphertext: ByteArray, contextInfo: ByteArray): ByteArray {
        val keyset = getPrivateKeyset(userId, keyVersion, createIfMissing = false)
        return ChatProtocol.decrypt(keyset, ciphertext, contextInfo)
    }

    fun sign(userId: String, keyVersion: Int, data: ByteArray): ByteArray {
        val alias = signingAlias(userId, keyVersion)
        val keyStore = loadKeyStore()
        val privateKey = keyStore.getKey(alias, null) as? java.security.PrivateKey
            ?: throw ChatCryptoException("The chat signing key is missing on this device.")
        return Signature.getInstance(SIGNATURE_ALGORITHM).run {
            initSign(privateKey)
            update(data)
            sign()
        }
    }

    fun verify(publicKeyBase64: String, data: ByteArray, signatureBytes: ByteArray): Boolean = runCatching {
        val publicBytes = Base64.decode(publicKeyBase64, Base64.DEFAULT)
        val publicKey = KeyFactory.getInstance(EC_ALGORITHM).generatePublic(X509EncodedKeySpec(publicBytes))
        Signature.getInstance(SIGNATURE_ALGORITHM).run {
            initVerify(publicKey)
            update(data)
            verify(signatureBytes)
        }
    }.getOrDefault(false)

    /** Encrypts account-scoped drafts/outbox JSON with the same non-exportable Android Keystore key. */
    fun protectLocalData(userId: String, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateWrappingKey(userId))
        cipher.updateAAD("herebuy-chat-local-v1\n$userId".toByteArray(Charsets.UTF_8))
        return cipher.iv + cipher.doFinal(plaintext)
    }

    fun unprotectLocalData(userId: String, encrypted: ByteArray): ByteArray {
        require(encrypted.size >= 28) { "Encrypted chat data is incomplete." }
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateWrappingKey(userId),
            GCMParameterSpec(128, encrypted.copyOfRange(0, 12))
        )
        cipher.updateAAD("herebuy-chat-local-v1\n$userId".toByteArray(Charsets.UTF_8))
        return cipher.doFinal(encrypted.copyOfRange(12, encrypted.size))
    }

    fun protectLocalFile(userId: String, fileId: String, plaintext: ByteArray): ByteArray =
        Cipher.getInstance(AES_GCM_TRANSFORMATION).run {
            init(Cipher.ENCRYPT_MODE, getOrCreateWrappingKey(userId))
            updateAAD("herebuy-chat-file-v1\n$userId\n$fileId".toByteArray(Charsets.UTF_8))
            iv + doFinal(plaintext)
        }

    fun unprotectLocalFile(userId: String, fileId: String, encrypted: ByteArray): ByteArray {
        require(encrypted.size >= 28) { "Encrypted chat file is incomplete." }
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateWrappingKey(userId),
            GCMParameterSpec(128, encrypted.copyOfRange(0, 12)))
        cipher.updateAAD("herebuy-chat-file-v1\n$userId\n$fileId".toByteArray(Charsets.UTF_8))
        return cipher.doFinal(encrypted.copyOfRange(12, encrypted.size))
    }

    /** Returns a random SQLCipher passphrase kept only in Android Keystore-wrapped form. */
    @Synchronized
    fun databaseEncryptionKey(userId: String): ByteArray {
        val preferenceKey = "db_${identityHash(userId)}"
        val stored = preferences.getString(preferenceKey, null)
        if (stored != null) {
            val wrapped = runCatching { Base64.decode(stored, Base64.NO_WRAP) }
                .getOrElse { throw ChatCryptoException("The encrypted chat database key is damaged.") }
            val key = runCatching { unprotectLocalData(userId, wrapped) }
                .getOrElse { throw ChatCryptoException("The encrypted chat database key is unavailable on this device.") }
            if (key.size != 32) {
                key.fill(0)
                throw ChatCryptoException("The encrypted chat database key is invalid.")
            }
            return key
        }
        val key = ByteArray(32)
        SecureRandom().nextBytes(key)
        val wrapped = protectLocalData(userId, key)
        val saved = preferences.edit().putString(preferenceKey, Base64.encodeToString(wrapped, Base64.NO_WRAP)).commit()
        wrapped.fill(0)
        if (!saved) {
            key.fill(0)
            throw ChatCryptoException("Could not protect the local chat database key.")
        }
        return key
    }

    private fun getPrivateKeyset(userId: String, keyVersion: Int, createIfMissing: Boolean): KeysetHandle {
        require(keyVersion > 0)
        val prefKey = keysetPreferenceKey(userId, keyVersion)
        val stored = preferences.getString(prefKey, null)
        if (stored != null) {
            val plain = decryptKeyset(userId, keyVersion, stored)
            return TinkJsonProtoKeysetFormat.parseKeyset(
                String(plain, Charsets.UTF_8),
                InsecureSecretKeyAccess.get()
            )
        }
        if (!createIfMissing) throw ChatCryptoException("This message uses a chat key that is not on this device.")

        val handle = KeysetHandle.generateNew(KeyTemplates.get(HPKE_KEY_TEMPLATE).toParameters())
        val serialized = TinkJsonProtoKeysetFormat.serializeKeyset(handle, InsecureSecretKeyAccess.get())
            .toByteArray(Charsets.UTF_8)
        check(preferences.edit().putString(prefKey, encryptKeyset(userId, keyVersion, serialized)).commit()) { "Could not save the private chat key." }
        serialized.fill(0)
        return handle
    }

    private fun encryptKeyset(userId: String, keyVersion: Int, plain: ByteArray): String {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateWrappingKey(userId))
        cipher.updateAAD(keysetAssociatedData(userId, keyVersion))
        val encrypted = cipher.doFinal(plain)
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decryptKeyset(userId: String, keyVersion: Int, encoded: String): ByteArray {
        val payload = runCatching { Base64.decode(encoded, Base64.DEFAULT) }
            .getOrElse { throw ChatCryptoException("The saved chat key is damaged.") }
        if (payload.size <= GCM_IV_BYTES) throw ChatCryptoException("The saved chat key is damaged.")
        val keyStore = loadKeyStore()
        val wrappingKey = keyStore.getKey(wrappingAlias(userId), null) as? SecretKey
            ?: throw ChatCryptoException("The saved chat key is unavailable on this device.")
        return runCatching {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                wrappingKey,
                GCMParameterSpec(GCM_TAG_BITS, payload.copyOfRange(0, GCM_IV_BYTES))
            )
            cipher.updateAAD(keysetAssociatedData(userId, keyVersion))
            cipher.doFinal(payload.copyOfRange(GCM_IV_BYTES, payload.size))
        }.getOrElse { throw ChatCryptoException("The saved chat key cannot be opened on this device.") }
    }

    private fun getOrCreateWrappingKey(userId: String): SecretKey {
        val keyStore = loadKeyStore()
        (keyStore.getKey(wrappingAlias(userId), null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    wrappingAlias(userId),
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            generateKey()
        }
    }

    private fun getOrCreateSigningKeyPair(userId: String, keyVersion: Int, createIfMissing: Boolean): java.security.KeyPair {
        val keyStore = loadKeyStore()
        val alias = signingAlias(userId, keyVersion)
        if (keyStore.containsAlias(alias)) {
            val privateKey = keyStore.getKey(alias, null) as java.security.PrivateKey
            val publicKey = keyStore.getCertificate(alias).publicKey
            return java.security.KeyPair(publicKey, privateKey)
        }
        if (!createIfMissing) throw ChatCryptoException("The chat signing key is missing on this device.")

        return KeyPairGenerator.getInstance(EC_ALGORITHM, ANDROID_KEYSTORE).run {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec(EC_CURVE))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build()
            )
            generateKeyPair()
        }
    }

    private fun loadKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun keysetAssociatedData(userId: String, keyVersion: Int) =
        "herebuy-chat-private-key-v1:$userId:$keyVersion".toByteArray(Charsets.UTF_8)

    private fun identityHash(userId: String): String = Base64.encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(userId.toByteArray(Charsets.UTF_8)),
        Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
    ).take(32)

    private fun wrappingAlias(userId: String) = "herebuy_chat_wrap_${identityHash(userId)}"
    private fun signingAlias(userId: String, keyVersion: Int) = "herebuy_chat_sign_${identityHash(userId)}_$keyVersion"
    private fun versionPreferenceKey(userId: String) = "version_${identityHash(userId)}"
    private fun keysetPreferenceKey(userId: String, keyVersion: Int) = "hpke_${identityHash(userId)}_$keyVersion"

    class ChatCryptoException(message: String) : Exception(message)

    private companion object {
        const val KEY_PREFERENCES = "herebuy_chat_private_keys"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
        const val EC_ALGORITHM = "EC"
        const val EC_CURVE = "secp256r1"
        const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
        const val HPKE_KEY_TEMPLATE = "DHKEM_X25519_HKDF_SHA256_HKDF_SHA256_AES_256_GCM"
    }
}

data class ChatLocalIdentity(
    val keyVersion: Int,
    val encryptionPublicKey: String,
    val signingPublicKey: String
)

