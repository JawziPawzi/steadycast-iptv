package com.iveyc905.understudy

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.google.gson.Gson
import com.iveyc905.understudy.core.CustomGroup
import com.iveyc905.understudy.core.Progress
import com.iveyc905.understudy.core.Reminder
import com.iveyc905.understudy.core.Settings
import com.iveyc905.understudy.core.Source
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class AppConfig(
    val sources: List<Source> = emptyList(),
    val favorites: Set<String> = emptySet(),
    val lastChannel: String = "",
    val hiddenGroups: Set<String> = emptySet(),
    val hiddenChannels: Set<String> = emptySet(),
    val knownGroups: Set<String> = emptySet(),
    val lockedGroups: Set<String> = emptySet(),
    val lockedChannels: Set<String> = emptySet(),
    val names: Map<String, String> = emptyMap(),
    val guideShifts: Map<String, Int> = emptyMap(),
    val history: List<String> = emptyList(),
    val reminders: List<Reminder> = emptyList(),
    val pin: String = "",
    val customGroups: List<CustomGroup> = emptyList(),
    /** Channel orders people chose, by group key, or [FAVORITES]. */
    val orders: Map<String, List<String>> = emptyMap(),
    val favoriteFilms: Set<String> = emptySet(),
    val progress: Map<String, Progress> = emptyMap(),
    val settings: Settings = Settings(),
) {
    companion object { const val FAVORITES = "favorites" }
}

/** Settings on this device only, encrypted with a key held by the Android Keystore. */
class Store(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "config.bin"))
    private val gson = Gson()

    /** Returns null if saved settings exist but can't be read. */
    fun load(): AppConfig? = synchronized(LOCK) {
        if (!file.baseFile.exists()) return AppConfig()
        try {
            val bytes = file.readFully()
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
            fromJson(cipher.doFinal(bytes, IV, bytes.size - IV))
        } catch (e: Exception) {
            null
        }
    }

    fun toJson(config: AppConfig) = gson.toJson(config).toByteArray(Charsets.UTF_8)
    fun fromJson(json: ByteArray): AppConfig = gson.fromJson(String(json, Charsets.UTF_8), AppConfig::class.java)

    fun save(config: AppConfig) = synchronized(LOCK) {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val body = cipher.doFinal(toJson(config))
        val out = file.startWrite()
        try {
            out.write(cipher.iv)
            out.write(body)
            file.finishWrite(out)
        } catch (e: java.io.IOException) {
            file.failWrite(out)
            throw e
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        // For every Store, as a recording has its own: AtomicFile drops a save that a read overlaps.
        val LOCK = Any()
        const val CIPHER = "AES/GCM/NoPadding"
        const val ALIAS = "config"
        const val IV = 12
    }
}
