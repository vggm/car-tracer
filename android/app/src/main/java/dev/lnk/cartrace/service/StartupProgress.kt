package dev.lnk.cartrace.service

import dev.lnk.cartrace.core.Session

enum class Milestone { GPS, OBD, UPLOAD }

/** A new instance on every wake. Callbacks for a previous session must not count. */
class StartupProgress(val startedMs: Long, val session: Session = Session()) {
    private val last = mutableMapOf<Milestone, Long>()

    /** True only for the first observation in this session. */
    @Synchronized
    fun mark(id: String, kind: Milestone, nowMs: Long): Boolean {
        if (id != session.id) return false
        return last.put(kind, nowMs) == null
    }

    @Synchronized
    fun missing(nowMs: Long): Set<Milestone> = Milestone.entries.filterTo(mutableSetOf()) { kind ->
        val at = last[kind]
        at == null || nowMs - at > 60_000L
    }
}
