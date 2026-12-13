package com.freefile.vfs.remote

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.freefile.data.db.NetworkLocation
import com.freefile.vfs.VfsException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** 使用 Android Keystore 加密网络位置凭据；数据库中只保存带版本标记的密文。 */
object RemoteCredentials {
    private const val PREFIX = "enc:v1:"
    private const val KEY_ALIAS = "freefile.remote.credentials.v1"
    private const val IV_BYTES = 12

    fun encrypt(location: NetworkLocation): NetworkLocation =
        location.copy(password = encryptPassword(location.id, location.password))

    fun decrypt(location: NetworkLocation): NetworkLocation =
        location.copy(password = decryptPassword(location.id, location.password))

    fun isEncrypted(location: NetworkLocation): Boolean = location.password.startsWith(PREFIX)

    private fun encryptPassword(id: String, password: String): String {
        if (password.isEmpty() || password.startsWith(PREFIX)) return password
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
            val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
            val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val payload = Base64.encodeToString(encrypted, Base64.NO_WRAP)
            "$PREFIX$iv.$payload"
        } catch (e: Exception) {
            throw VfsException("无法加密网络位置凭据", e)
        }
    }

    private fun decryptPassword(id: String, stored: String): String {
        if (!stored.startsWith(PREFIX)) return stored
        return try {
            val parts = stored.removePrefix(PREFIX).split('.', limit = 2)
            require(parts.size == 2) { "凭据密文格式损坏" }
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            require(iv.size == IV_BYTES) { "凭据 IV 格式损坏" }
            val payload = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(payload), Charsets.UTF_8)
        } catch (e: Exception) {
            throw VfsException("网络位置凭据解密失败，请重新保存该位置", e)
        }
    }

    private fun key(): javax.crypto.SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? javax.crypto.SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}
