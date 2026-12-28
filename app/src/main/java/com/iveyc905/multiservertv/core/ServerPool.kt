package com.iveyc905.multiservertv.core

/** Decides which address to use next. Safe to call from any thread. */
class ServerPool(
    private val source: Source,
    private val now: () -> Long = System::currentTimeMillis,
    private val cooldownMs: Long = 60_000,
) {
    private val statuses = HashMap<String, EndpointStatus>()
    private var active: String? = null

    @Synchronized fun status(id: String) = statuses[id] ?: EndpointStatus()
    @Synchronized fun snapshot(): Map<String, EndpointStatus> = HashMap(statuses)
    @Synchronized fun activeId() = active
    @Synchronized fun use(id: String) { active = id }

    @Synchronized fun report(id: String, status: EndpointStatus) {
        statuses[id] = status.copy(checkedAt = now())
    }

    @Synchronized fun markDown(id: String) = report(id, status(id).copy(health = Health.DOWN, latencyMs = null))
    @Synchronized fun markRejected(id: String) = report(id, status(id).copy(health = Health.REJECTED, latencyMs = null))

    /**
     * Every address, best first. Failed ones go last rather than being dropped, so if all of them
     * look down the app still tries. A failed one regains its place after the cooldown.
     */
    @Synchronized fun candidates(): List<Endpoint> {
        val order = if (source.returnToPrimary) source.endpoints
        else source.endpoints.sortedByDescending { it.id == active }
        return order.sortedBy { e ->
            val s = status(e.id)
            when {
                s.health == Health.REJECTED -> 2
                s.health == Health.DOWN && now() - s.checkedAt < cooldownMs -> 1
                else -> 0
            }
        }
    }
}

/** Stops endless switching when every server keeps failing. */
class FailureBudget(private val limit: Int, private val windowMs: Long = 90_000, private val now: () -> Long = System::currentTimeMillis) {
    private val hits = ArrayDeque<Long>()
    fun reset() = hits.clear()

    /** Records a failure. Returns false once there have been too many in the window. */
    fun spend(): Boolean {
        val t = now()
        while (hits.isNotEmpty() && t - hits.first() > windowMs) hits.removeFirst()
        hits.addLast(t)
        return hits.size <= limit
    }
}
