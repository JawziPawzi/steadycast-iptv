package app.steadycast.player.core

import java.io.File
import java.io.IOException

/**
 * Spare copies of a saved file: the last one that could be read, and one that couldn't but was about to be
 * replaced. [main] is the file itself, which the caller reads and writes.
 */
class SavedCopies(private val main: File) {
    private val good = File(main.path + ".good")
    private val aside = File(main.path + ".unread")

    fun any() = good.exists() || aside.exists()

    class Loaded<T>(val value: T, /** True if this isn't what was saved last. */ val fromCopy: Boolean)

    /**
     * Null if nothing could be read. [bytes] is what's in the main file. [open] throws for something unreadable,
     * and [blank] says whether a value holds nothing worth keeping.
     */
    fun <T : Any> load(bytes: ByteArray?, open: (ByteArray) -> T, blank: (T) -> Boolean): Loaded<T>? {
        fun read(b: ByteArray?): T? = b?.let { try { open(it) } catch (e: Exception) { null } }
        fun read(f: File): T? = read(try { if (f.exists()) f.readBytes() else null } catch (e: IOException) { null })
        val now = read(bytes)
        if (now == null || blank(now)) {
            // Set aside at a time it couldn't be read. If it can be now, it beats the blank one that took its place.
            read(aside)?.takeIf { !blank(it) }?.let { return Loaded(it, true) }
            if (now == null) return read(good)?.let { Loaded(it, true) }
        } else aside.delete()
        keep(good, bytes!!)
        return Loaded(now, false)
    }

    /** Call before replacing a main file that couldn't be read. */
    fun setAside() {
        // An older one is still there only because nothing worth keeping was saved since.
        if (main.exists() && !aside.exists()) keep(aside, main.readBytes())
    }

    private fun keep(to: File, bytes: ByteArray) {
        val part = File(to.path + ".part")
        try {
            if (to.exists() && to.readBytes().contentEquals(bytes)) return
            part.writeBytes(bytes)
            if (!part.renameTo(to)) part.delete()
        } catch (e: IOException) {
            part.delete()
        }
    }
}
