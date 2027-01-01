package dev.rahul.rexwatch.core

import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicReference

/**
 * Which results the person has looked at, one rule for every agent. Left to themselves they differ:
 * Codex turns "done" into "idle" at the first key or scroll, while Claude and pi stay "done" until
 * their next task. Here a finished or failed run is news until its terminal has been looked at.
 *
 * Applied as statuses arrive from the server, so nothing after that needs to know about it.
 */
class Seen(known: Set<String> = emptySet(), private val save: (Set<String>) -> Unit = {}) {
    private val keys = AtomicReference(known)

    /** [s] with what the person has seen in it marked. */
    internal fun applyTo(s: Session): Session = s.copy(tabs = s.tabs.map { t -> t.copy(panes = t.panes.map(::applyTo)) })

    private fun applyTo(p: Pane) = p.copy(statuses = p.statuses.mapValues { (_, st) -> st.copy(seen = key(p.id, st) in keys.get()) })

    /** A status that just arrived. The same result reported again, as with a new message, is not news. */
    internal fun arrived(paneId: String, old: ProgramStatus?, new: ProgramStatus): ProgramStatus {
        if (old?.seen == true && old.reported == new.reported) add(setOf(key(paneId, new)))
        return new.copy(seen = key(paneId, new) in keys.get())
    }

    /** The person has looked at this pane, as it is now. */
    internal fun look(p: Pane): Pane {
        add(p.statuses.values.filter { it.settled }.map { key(p.id, it) }.toSet())
        return applyTo(p)
    }

    /** Forgets results that are gone, so the list stays as short as the sessions' own. */
    internal fun prune(sessions: List<Session>) {
        val now = sessions.flatMap { it.panes }.flatMap { p -> p.statuses.values.map { key(p.id, it) } }.toSet()
        change { it intersect now }
    }

    private fun add(new: Set<String>) = change { it + new }

    private fun change(f: (Set<String>) -> Set<String>) {
        val before = keys.get()
        val after = keys.updateAndGet(f)
        if (after != before) save(after)
    }

    /** A result is known by when it was reported. */
    private fun key(paneId: String, s: ProgramStatus) = "$paneId ${s.id} ${s.moment}"
}

/** When it was reported, to compare: the server writes one moment in more than one time zone. */
internal val ProgramStatus.moment: String get() = runCatching { OffsetDateTime.parse(updatedAt).toInstant().toString() }.getOrDefault(updatedAt)
