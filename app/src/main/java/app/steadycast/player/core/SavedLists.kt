package app.steadycast.player.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.IdentityHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A source's channels as they last loaded, and what it takes to play them before any server has answered. */
class SavedChannels(
    val at: Long,
    /** The address and login they came from. With any other, channel ids may mean something else. */
    val owner: String,
    /** The guide the playlist pointed to. */
    val guideUrl: String,
    val channels: List<Channel>,
    /** Ids of the servers that offer HLS. */
    val hls: Set<String> = emptySet(),
    /** Time zones by server id, for catch-up. */
    val zones: Map<String, String> = emptyMap(),
)

/** A guide as it last loaded. [from] says where, so it's never shown for another provider. */
class SavedGuide(val from: String, val programmes: Map<String, List<Programme>>)

/**
 * Keeps channel lists and guides between runs. They're encrypted, because playlists have logins in their addresses.
 * Losing one only means waiting for the server, so trouble is never reported: it's as if nothing was saved.
 */
class SavedLists(private val dir: File, key: String) {
    private val key = SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).copyOf(16), "AES")

    fun keep(sourceId: String, c: SavedChannels) = write(file(sourceId, CHANNELS)) { out ->
        out.writeLong(c.at)
        out.text(c.owner)
        out.text(c.guideUrl)
        out.writeInt(c.hls.size)
        c.hls.forEach { out.text(it) }
        out.writeInt(c.zones.size)
        c.zones.forEach { (k, v) -> out.text(k); out.text(v) }
        out.writeInt(c.channels.size)
        for (x in c.channels) {
            out.text(x.key); out.text(x.sourceId); out.writeInt(x.number); out.text(x.name); out.text(x.category); out.text(x.streamId)
            out.text(x.directUrl); out.text(x.epgId); out.text(x.logo); out.text(x.catchup); out.text(x.catchupSource); out.writeInt(x.catchupDays)
        }
    }

    fun channels(sourceId: String): SavedChannels? = read(file(sourceId, CHANNELS)) { r ->
        // Thousands of channels share a few groups, so keep one copy of each name.
        val same = HashMap<String, String>()
        fun shared() = r.text().let { same.getOrPut(it) { it } }
        val at = r.readLong()
        val owner = r.text()
        val guideUrl = r.text()
        val hls = (1..r.count()).mapTo(HashSet()) { r.text() }
        val zones = (1..r.count()).associate { r.text() to r.text() }
        val n = r.count()
        val list = ArrayList<Channel>()
        repeat(n) {
            list += Channel(r.text(), shared(), r.readInt(), r.text(), shared(), r.text(), r.text(), r.text(), r.text(), shared(), shared(), r.readInt())
        }
        SavedChannels(at, owner, guideUrl, list, hls, zones)
    }

    /** One channel's programmes can go by several names, so lists are written once and the names point to them. */
    fun keep(sourceId: String, g: SavedGuide) = write(file(sourceId, GUIDE)) { out ->
        val numbers = IdentityHashMap<List<Programme>, Int>()
        val lists = ArrayList<List<Programme>>()
        val names = g.programmes.map { (name, list) -> name to numbers.getOrPut(list) { lists += list; lists.size - 1 } }
        out.text(g.from)
        out.writeInt(lists.size)
        for (list in lists) {
            out.writeInt(list.size)
            for (p in list) { out.writeLong(p.start); out.writeLong(p.stop); out.text(p.title); out.text(p.description) }
        }
        out.writeInt(names.size)
        for ((name, i) in names) { out.text(name); out.writeInt(i) }
    }

    /** Leaves out what ended before [since]. */
    fun guide(sourceId: String, since: Long): SavedGuide? = read(file(sourceId, GUIDE)) { r ->
        val from = r.text()
        val lists = ArrayList<List<Programme>>()
        repeat(r.count()) {
            val list = ArrayList<Programme>()
            repeat(r.count()) { Programme(r.readLong(), r.readLong(), r.text(), r.text()).let { if (it.stop > since) list += it } }
            lists += list
        }
        val out = HashMap<String, List<Programme>>()
        repeat(r.count()) {
            val name = r.text()
            val list = lists.getOrNull(r.readInt()) ?: throw IOException("Damaged")
            if (list.isNotEmpty()) out[name] = list
        }
        SavedGuide(from, out)
    }

    /** Deletes what was saved for any other source. */
    @Synchronized fun only(sourceIds: Collection<String>) {
        val wanted = sourceIds.flatMapTo(HashSet()) { listOf(file(it, CHANNELS).name, file(it, GUIDE).name) }
        dir.listFiles()?.forEach { if (it.name !in wanted) it.delete() }
    }

    // Ids can come from a backup file, so they don't go into a path as they are.
    private fun file(sourceId: String, kind: String) =
        File(dir, MessageDigest.getInstance("SHA-256").digest(sourceId.toByteArray()).take(12).joinToString("") { "%02x".format(it) } + "." + kind)

    private fun cipher(mode: Int, iv: ByteArray) = Cipher.getInstance("AES/CTR/NoPadding").apply { init(mode, key, IvParameterSpec(iv)) }

    @Synchronized private fun write(to: File, body: (DataOutputStream) -> Unit) {
        val part = File(to.path + ".part")
        try {
            dir.mkdirs()
            val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
            part.outputStream().use { raw ->
                raw.write(iv)
                DataOutputStream(GZIPOutputStream(CipherOutputStream(raw.buffered(BUFFER), cipher(Cipher.ENCRYPT_MODE, iv)), BUFFER).buffered(BUFFER)).use { it.writeInt(VERSION); body(it) }
            }
            if (!part.renameTo(to)) part.delete()
        } catch (e: IOException) {
            part.delete()
        } catch (e: GeneralSecurityException) {
            part.delete()
        }
    }

    @Synchronized private fun <T> read(from: File, body: (DataInputStream) -> T): T? {
        if (!from.exists()) return null
        try {
            return from.inputStream().use { raw ->
                val iv = ByteArray(16)
                DataInputStream(raw).readFully(iv)
                DataInputStream(GZIPInputStream(CipherInputStream(raw.buffered(BUFFER), cipher(Cipher.DECRYPT_MODE, iv)), BUFFER).buffered(BUFFER)).use { r ->
                    if (r.readInt() != VERSION) throw IOException("From another version")
                    // Reading on to the end is what checks the whole file.
                    body(r).also { if (r.read() >= 0) throw IOException("Damaged") }
                }
            }
        } catch (e: IOException) {
            from.delete()
        } catch (e: GeneralSecurityException) {
            from.delete()
        }
        return null
    }

    // writeUTF stops at 64 KB, and some logos are whole pictures.
    private fun DataOutputStream.text(s: String) { val b = s.toByteArray(); writeInt(b.size); write(b) }
    private fun DataInputStream.text(): String {
        val n = readInt()
        if (n == 0) return ""
        if (n !in 0..MOST) throw IOException("Damaged")
        return String(ByteArray(n).also { readFully(it) })
    }
    private fun DataInputStream.count() = readInt().also { if (it < 0) throw IOException("Damaged") }

    companion object {
        private const val VERSION = 1
        private const val CHANNELS = "channels"
        private const val GUIDE = "guide"
        private const val BUFFER = 1 shl 16
        private const val MOST = 1 shl 24

        fun newKey() = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }
}
