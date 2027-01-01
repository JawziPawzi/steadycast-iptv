package app.steadycast.player.core

/** Backups the app makes by itself, on this device only: none of this goes into a backup. */
data class BackupPlan(
    /** Days between backups. 0 is off. */
    val every: Int = 0,
    /** To Google Drive, or else to [place]. */
    val drive: Boolean = false,
    /** Which of the device's storage places, as an index into its list. */
    val place: Int = 0,
    val keep: Int = 5,
    val password: String = "",
    /** Google's permission to use the files this app made. Blank when signed out. */
    val token: String = "",
    /** Tells this device's backups from another's on the same account. */
    val device: String = "",
    val madeAt: Long = 0,
    val triedAt: Long = 0,
    /** What went wrong last time, or blank. */
    val problem: String = "",
) {
    fun due(now: Long): Boolean {
        // Times in the future mean the clock has been put right since.
        fun since(t: Long) = if (t > now) Long.MAX_VALUE else now - t
        return every > 0 && password.isNotEmpty() && since(madeAt) >= every * DAY && (problem.isEmpty() || since(triedAt) >= HOUR)
    }

    companion object {
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
    }
}
