package com.iveyc905.understudy.core

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Backups hold server logins, so they are always encrypted with a password the person picks. */
object Backup {
    private val MAGIC = "STDYCST1".toByteArray()
    private const val SALT = 16
    private const val IV = 12

    // SHA-1 here because Android 6 and 7 have no PBKDF2 with SHA-256; the round count makes up for it.
    private fun key(password: String, salt: ByteArray) = SecretKeySpec(
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(PBEKeySpec(password.toCharArray(), salt, 300_000, 256)).encoded, "AES",
    )

    fun seal(data: ByteArray, password: String): ByteArray {
        val salt = ByteArray(SALT).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv))
        return MAGIC + salt + iv + cipher.doFinal(data)
    }

    /** Null means a wrong password, or a file that isn't a backup. */
    fun open(file: ByteArray, password: String): ByteArray? {
        val head = MAGIC.size + SALT + IV
        if (file.size <= head || !file.copyOf(MAGIC.size).contentEquals(MAGIC)) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val salt = file.copyOfRange(MAGIC.size, MAGIC.size + SALT)
            cipher.init(Cipher.DECRYPT_MODE, key(password, salt), GCMParameterSpec(128, file, MAGIC.size + SALT, IV))
            cipher.doFinal(file, head, file.size - head)
        } catch (e: GeneralSecurityException) {
            null
        }
    }
}
