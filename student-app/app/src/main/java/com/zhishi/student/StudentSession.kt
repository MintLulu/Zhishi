package com.zhishi.student

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One device-local snapshot. Never back up credentials or reuse them on another origin. */
internal class StudentSession(context: Context, origin: String) {
    private val file = AtomicFile(context.noBackupFilesDir.resolve("student.session"))
    private val domain = origin.toByteArray()
    private val alias = "zhishi.student.session.v1"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    fun read(): String? {
        if (!file.baseFile.exists()) return null
        return runCatching {
            val bytes = file.readFully()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD(domain)
            cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
        }.getOrElse {
            file.delete()
            null
        }
    }

    fun save(value: String?) {
        if (value == null) {
            file.delete()
            return
        }
        runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(domain)
            val encrypted = cipher.iv + cipher.doFinal(value.toByteArray())
            val stream = file.startWrite()
            try {
                stream.write(encrypted)
                file.finishWrite(stream)
            } catch (ex: Exception) {
                file.failWrite(stream)
                throw ex
            }
        }.onFailure { file.delete() }
    }
}
