package dev.rahul.rexwatch.core

import kotlinx.serialization.json.JsonObject

/** Ordered by how much it wants the person: the first is what the home screen puts on top. */
enum class Activity { Blocked, Failed, Finished, Working, Idle }

data class ProgramStatus(
    val id: String,
    /** What the program says. Screens want [activity]. */
    val reported: Activity,
    val app: String?,
    /** permission, question or auth, when a blocked program said. */
    val waitingFor: String?,
    val title: String?,
    val message: String?,
    val progress: Int?,
    val updatedAt: String,
    /** The person has looked at this result: see [Seen]. */
    val seen: Boolean = false,
) {
    /** The run is over, for better or worse. */
    internal val settled: Boolean get() = reported == Activity.Finished || reported == Activity.Failed
    /** What it means for the person: a result already looked at is idle. */
    val activity: Activity get() = if (seen && settled) Activity.Idle else reported

    /**
     * An approval prompt that takes single letters as answers, as Codex's does: `y` anywhere in a
     * message approves the command, and a pasted path is thrown away. Claude keeps what is typed
     * at its prompt in its message box, so it needs no such care.
     */
    val lettersAnswer: Boolean get() = activity == Activity.Blocked && waitingFor == "permission" && app == "codex"
}

data class Pane(
    val id: String,
    val sessionId: String,
    val label: String,
    val program: String? = null,
    val cwd: String? = null,
    val title: String? = null,
    val statuses: Map<String, ProgramStatus> = emptyMap(),
) {
    val status: ProgramStatus? get() = statuses.values.minWithOrNull(compareBy<ProgramStatus> { it.activity }.thenByDescending { it.updatedAt })
    val activity: Activity get() = status?.activity ?: Activity.Idle
    /** See [ProgramStatus.lettersAnswer]. */
    val lettersAnswer: Boolean get() = statuses.values.any { it.lettersAnswer }
    val name: String get() = status?.app ?: program?.removePrefix("-") ?: label
}

data class Tab(val id: String, val label: String, val panes: List<Pane>)

data class Session(val id: String, val label: String, val tabs: List<Tab>) {
    val panes: List<Pane> get() = tabs.flatMap { it.panes }
    val activity: Activity get() = panes.minOfOrNull { it.activity } ?: Activity.Idle
    /** The pane worth opening first: the one that wants the person most. */
    val leadPane: Pane? get() = panes.minByOrNull { it.activity }
}

internal fun parseStatus(o: JsonObject, id: String = o.str("id").orEmpty()) = ProgramStatus(
    id = id,
    reported = when (o.str("state")) {
        "blocked" -> Activity.Blocked
        "error" -> Activity.Failed
        "done" -> Activity.Finished
        "working" -> Activity.Working
        else -> Activity.Idle
    },
    app = o.str("effective_app") ?: o.str("app"),
    waitingFor = o.str("kind"),
    title = o.str("title"),
    message = o.str("msg"),
    progress = o.int("progress"),
    updatedAt = o.str("updated_at").orEmpty(),
)
