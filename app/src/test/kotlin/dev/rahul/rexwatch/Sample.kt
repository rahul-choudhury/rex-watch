package dev.rahul.rexwatch

import dev.rahul.rexwatch.core.*
import java.time.Instant
import java.time.ZoneOffset

/** Made-up sessions for screenshots, at a fixed moment so pictures don't change between runs. */
object Sample {
    val now: Instant = Instant.parse("2026-12-30T14:07:00Z")
    private fun ago(minutes: Long) = now.minusSeconds(minutes * 60).atOffset(ZoneOffset.ofHoursMinutes(5, 30)).toString()

    private fun pane(id: String, session: String, app: String?, state: Activity?, msg: String? = null, kind: String? = null, minutes: Long = 1, cwd: String) = Pane(
        id = "block:$id", sessionId = "session:$session", label = "shell", program = app, cwd = cwd,
        statuses = if (state == null) emptyMap() else mapOf("s" to ProgramStatus("s", state, app, kind, null, msg, null, ago(minutes))),
    )

    private fun session(id: String, label: String, vararg panes: Pane) = Session("session:$id", label, listOf(Tab("tab:$id", "1", panes.toList())))

    val codexAsking = session("g", "api-server", pane("g1", "g", "codex", Activity.Blocked, "Run go test ./...", "permission", 1, "/home/opc/code/work/api-server"))

    val sessions = listOf(
        session("a", "rex-android", pane("a1", "a", "claude-code", Activity.Blocked, "Run ./gradlew :app:assembleDebug", "permission", 2, "/home/opc/code/personal/rex-android")),
        session("b", "api-server", pane("b1", "b", "codex", Activity.Failed, "3 tests failed in auth_test.go", minutes = 6, cwd = "/home/opc/code/work/api-server")),
        session("c", "dotfiles", pane("c1", "c", "codex", Activity.Working, "Editing .zshrc, step 4 of 7", minutes = 1, cwd = "/home/opc/dotfiles")),
        session("d", "blog", pane("d1", "d", "pi", Activity.Working, "Drafting the post outline", minutes = 3, cwd = "/home/opc/code/personal/blog"),
            pane("d2", "d", "zsh", null, cwd = "/home/opc/code/personal/blog")),
        session("e", "infra", pane("e1", "e", "claude-code", Activity.Finished, "Opened pull request #41", minutes = 12, cwd = "/home/opc/code/work/infra")),
        session("f", "scratch", pane("f1", "f", "zsh", Activity.Idle, minutes = 64, cwd = "/home/opc/tmp")),
    )
}

/** A made-up Claude Code permission prompt, as escape sequences, the way Rex sends a screen. */
object SampleScreen {
    private const val e = "\u001b"
    private val orange = "$e[38;2;215;119;87m"; private val dim = "$e[2m"; private val bold = "$e[1m"; private val blue = "$e[38;2;125;170;255m"
    private val green = "$e[38;2;120;200;140m"; private val r = "$e[0m"
    private val vt = listOf(
        "$orange●$r Build the debug APK so we can check the new home screen.",
        "",
        "$orange●$r ${bold}Bash$r(./gradlew :app:assembleDebug)",
        "  ⎿  ${dim}Running…$r",
        "",
        "$orange●$r The Kotlin compiled cleanly. I'll assemble the APK next.",
        "",
        "${blue}╭──────────────────────────────────────────────╮$r",
        "$blue│$r ${bold}Bash command$r                                 $blue│$r",
        "$blue│$r                                              $blue│$r",
        "$blue│$r   ./gradlew :app:assembleDebug               $blue│$r",
        "$blue│$r   ${dim}Build the debug APK$r                        $blue│$r",
        "$blue│$r                                              $blue│$r",
        "$blue│$r Do you want to proceed?                      $blue│$r",
        "$blue│$r $green❯ 1. Yes$r                                     $blue│$r",
        "$blue│$r   2. Yes, and don't ask again for gradlew    $blue│$r",
        "$blue│$r   3. No, and tell Claude what to do          $blue│$r",
        "${blue}╰──────────────────────────────────────────────╯$r",
    ).joinToString("\r\n")
    val screen = ScreenParser.parse(vt + "$e[15;4H", 18)
    /** The same screen drawn the way Claude Code does it: full screen, reading the mouse. */
    val fullScreen = ScreenParser.parse("$e[?1049h$e[?1000h$e[?1006h" + vt + "$e[15;4H", 18)
}

/** Claude Code scrolled back: its prompt pinned at the top, the input box and footer fixed below. */
object ScrolledClaude {
    private const val e = "\u001b"
    private val dim = "$e[2m"; private val r = "$e[0m"; private val bold = "$e[1m"
    private fun transcript(first: Int) = (first until first + 25).map { n ->
        when {
            n % 7 == 0 -> "$e[38;2;215;119;87m●$r ${bold}Step $n$r of the build finished cleanly."
            n % 7 == 1 -> "  ${dim}⎿  Ran ./gradlew :app:assembleDebug in ${n}s$r"
            else -> "  Line $n of the conversation, long enough to wrap on a phone screen."
        }
    }
    fun at(first: Int) = ScreenParser.parse(
        "$e[?1049h$e[?1000h$e[?1006h" + (listOf("$dim› a bit better. still slow compared to the mac client$r") + transcript(first) +
            listOf("", "────────────────────────────────────────────", "❯ ", "────────────────────────────────────────────", "  ${dim}auto mode on · 1 shell$r")).joinToString("\r\n") + "$e[29;3H", 31)
}

