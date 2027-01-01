package app.steadycast.player

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.google.gson.Gson
import app.steadycast.player.core.BackupPlan
import app.steadycast.player.core.CustomGroup
import app.steadycast.player.core.Progress
import app.steadycast.player.core.Reminder
import app.steadycast.player.core.SavedCopies
import app.steadycast.player.core.Settings
import app.steadycast.player.core.Source
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.GeneralSecurityException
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
    /** Orders people chose for the provider's groups, by name, under [GROUPS] or a kind of film. Sources share them. */
    val groupOrders: Map<String, List<String>> = emptyMap(),
    val favoriteFilms: Set<String> = emptySet(),
    val progress: Map<String, Progress> = emptyMap(),
    val settings: Settings = Settings(),
    val backup: BackupPlan = BackupPlan(),
    /** Locks the saved channel lists and guides. Never leaves the device. */
    val listKey: String = "",
) {
    companion object { const val FAVORITES = "favorites"; const val GROUPS = "channels" }
}

/** Settings on this device only, encrypted with a key held by the Android Keystore. */
class Store(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "config.bin"))
    private val copies = SavedCopies(file.baseFile)
    private val gson = Gson()
    private var unread = false
    /** Whether [load] had to use an older copy. */
    var fromCopy = false
        private set

    /** Returns null if saved settings exist but can't be read. */
    fun load(): AppConfig? = synchronized(LOCK) {
        unread = false
        fromCopy = false
        repeat(3) { attempt ->
            // The Keystore sometimes fails for a moment, mostly just after the device starts.
            if (attempt > 0) Thread.sleep(300)
            // Reading first also brings back what AtomicFile kept from an unfinished save.
            val bytes = try { file.readFully() } catch (e: FileNotFoundException) { null } catch (e: IOException) { ByteArray(0) }
            if (bytes == null && !copies.any()) return AppConfig()
            copies.load(bytes, ::decrypt) { it.sources.isEmpty() }?.let { found ->
                // Before settling for a copy, give the file itself every chance.
                if (!found.fromCopy || attempt == 2) { fromCopy = found.fromCopy; return found.value }
            }
        }
        unread = true
        null
    }

    private fun decrypt(bytes: ByteArray): AppConfig {
        val key = savedKey() ?: throw GeneralSecurityException("No key")
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV))
        return fromJson(cipher.doFinal(bytes, IV, bytes.size - IV))
    }

    fun toJson(config: AppConfig) = gson.toJson(config).toByteArray(Charsets.UTF_8)
    fun fromJson(json: ByteArray): AppConfig = gson.fromJson(String(json, Charsets.UTF_8), AppConfig::class.java)

    fun save(config: AppConfig) = synchronized(LOCK) {
        if (unread) copies.setAside()
        unread = false
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val body = cipher.doFinal(toJson(config))
        val out = file.startWrite()
        try {
            out.write(cipher.iv)
            out.write(body)
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
    }

    private fun savedKey(): SecretKey? =
        known ?: (KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS, null) as? SecretKey)?.also { known = it }

    /** Makes one if there isn't any. Only for saving: a new key would leave everything saved before unreadable. */
    private fun key(): SecretKey {
        savedKey()?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey().also { known = it }
        }
    }

    private companion object {
        // For every Store, as a recording has its own: AtomicFile drops a save that a read overlaps.
        val LOCK = Any()
        /** Kept so that a passing Keystore fault can't lead to a second key. */
        var known: SecretKey? = null
        const val CIPHER = "AES/GCM/NoPadding"
        const val ALIAS = "config"
        const val IV = 12
    }
}
