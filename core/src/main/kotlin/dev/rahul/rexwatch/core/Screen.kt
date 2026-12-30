package dev.rahul.rexwatch.core

/** ARGB, or null for the terminal's default. */
data class Style(
    val fg: Int? = null, val bg: Int? = null,
    val bold: Boolean = false, val dim: Boolean = false, val italic: Boolean = false,
    val underline: Boolean = false, val strike: Boolean = false, val inverse: Boolean = false,
)

data class Span(val text: String, val style: Style)

data class Screen(
    val lines: List<List<Span>>,
    val cursorLine: Int?, val cursorColumn: Int?,
    val applicationCursorKeys: Boolean, val bracketedPaste: Boolean,
    /**
     * The program draws full screen and reads the mouse, as Claude Code does: its history lives
     * inside the program, not in the terminal's scrollback, so scrolling means sending it the wheel.
     */
    val wheelScrolls: Boolean = false,
    /** Mouse reports in the SGR form, which has no limit on the column or row. */
    val sgrMouse: Boolean = false,
) {
    fun lineText(i: Int) = lines[i].joinToString("") { it.text }

    companion object {
        val Empty = Screen(emptyList(), null, null, applicationCursorKeys = false, bracketedPaste = false)
    }
}

/**
 * Reads what `terminal.format` returns as `vt`: text already laid out line by line, with colours,
 * cursor-forward for runs of blanks, mode switches, and one final cursor position. The server did
 * the terminal emulation, so this only has to understand what it writes, and skips the rest.
 */
object ScreenParser {
    fun parse(vt: String, rows: Int): Screen {
        val lines = ArrayList<List<Span>>()
        var line = ArrayList<Span>()
        val text = StringBuilder()
        var style = Style()
        var cursor: Pair<Int, Int>? = null
        var appKeys = false
        var paste = false
        var alternate = false
        var sgr = false
        val mouse = HashSet<String>()

        fun flush() { if (text.isNotEmpty()) { line.add(Span(text.toString(), style)); text.clear() } }

        var i = 0
        while (i < vt.length) {
            val c = vt[i]
            when {
                c == '\u001b' && i + 1 < vt.length -> when (vt[i + 1]) {
                    '[' -> {
                        var end = i + 2
                        while (end < vt.length && vt[end] !in '@'..'~') end++
                        if (end >= vt.length) { i = vt.length; continue }
                        val args = vt.substring(i + 2, end)
                        when (vt[end]) {
                            'm' -> if (args.firstOrNull() !in PRIVATE) { flush(); style = sgr(style, args) }
                            'C' -> repeat((args.toIntOrNull() ?: 1).coerceIn(1, 2000)) { text.append(' ') }
                            'H' -> {
                                val p = args.split(';')
                                cursor = (p.getOrNull(0)?.toIntOrNull() ?: 1) to (p.getOrNull(1)?.toIntOrNull() ?: 1)
                            }
                            'h', 'l' -> if (args.startsWith("?")) args.drop(1).split(';').forEach {
                                if (it == "1") appKeys = vt[end] == 'h'
                                if (it == "2004") paste = vt[end] == 'h'
                                if (it == "1006") sgr = vt[end] == 'h'
                                if (it == "1049" || it == "1047" || it == "47") alternate = vt[end] == 'h'
                                if (it == "1000" || it == "1002" || it == "1003") { if (vt[end] == 'h') mouse += it else mouse -= it }
                            }
                        }
                        i = end + 1
                    }
                    ']', 'P', '_', '^', 'X' -> {
                        var end = i + 2
                        while (end < vt.length && vt[end] != '\u0007' && !(vt[end] == '\u001b' && vt.getOrNull(end + 1) == '\\')) end++
                        i = if (vt.getOrNull(end) == '\u001b') end + 2 else end + 1
                    }
                    '(', ')', '*', '+' -> i += 3
                    else -> i += 2
                }
                c == '\n' -> { flush(); lines.add(line); line = ArrayList(); i++ }
                c < ' ' -> i++
                else -> { text.append(c); i++ }
            }
        }
        flush(); lines.add(line)
        val at = cursor?.let { (row, _) -> (lines.size - rows).coerceAtLeast(0) + row - 1 }
        return Screen(lines, at, cursor?.let { it.second - 1 }, appKeys, paste, wheelScrolls = alternate && mouse.isNotEmpty(), sgrMouse = sgr)
    }

    private val PRIVATE = setOf('?', '>', '<', '=')

    internal fun sgr(from: Style, args: String): Style {
        if (args.isEmpty()) return Style()
        var s = from
        val groups = args.split(';')
        var i = 0
        while (i < groups.size) {
            val sub = groups[i].split(':')
            when (val n = sub[0].toIntOrNull() ?: 0) {
                0 -> s = Style()
                1 -> s = s.copy(bold = true)
                2 -> s = s.copy(dim = true)
                3 -> s = s.copy(italic = true)
                4 -> s = s.copy(underline = sub.getOrNull(1) != "0")
                7 -> s = s.copy(inverse = true)
                9 -> s = s.copy(strike = true)
                21 -> s = s.copy(underline = true)
                22 -> s = s.copy(bold = false, dim = false)
                23 -> s = s.copy(italic = false)
                24 -> s = s.copy(underline = false)
                27 -> s = s.copy(inverse = false)
                29 -> s = s.copy(strike = false)
                in 30..37 -> s = s.copy(fg = palette(n - 30))
                39 -> s = s.copy(fg = null)
                in 40..47 -> s = s.copy(bg = palette(n - 40))
                49 -> s = s.copy(bg = null)
                in 90..97 -> s = s.copy(fg = palette(n - 82))
                in 100..107 -> s = s.copy(bg = palette(n - 92))
                38, 48, 58 -> {
                    val inline = sub.size > 1
                    val v = if (inline) sub.drop(1) else groups.subList(i + 1, groups.size)
                    val color = when (v.getOrNull(0)) {
                        "5" -> { if (!inline) i += 2; v.getOrNull(1)?.toIntOrNull()?.let(::palette) }
                        "2" -> {
                            if (!inline) i += 4
                            // The colon form may carry an empty colour space before the channels.
                            val rgb = (if (inline) v.drop(1).takeLast(3) else v.drop(1).take(3)).mapNotNull { it.toIntOrNull() }
                            if (rgb.size == 3) argb(rgb[0], rgb[1], rgb[2]) else null
                        }
                        else -> null
                    }
                    if (n == 38) s = s.copy(fg = color) else if (n == 48) s = s.copy(bg = color)
                }
            }
            i++
        }
        return s
    }

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    private val BASE = intArrayOf(
        0x3B4048, 0xE06C75, 0x98C379, 0xE5C07B, 0x61AFEF, 0xC678DD, 0x56B6C2, 0xD0D4DC,
        0x6B7280, 0xF28B94, 0xB5E890, 0xF5D78E, 0x8CC8FF, 0xDDA0F0, 0x7FD5E0, 0xFFFFFF,
    )

    private fun cube(x: Int): Int = if (x == 0) 0 else 55 + 40 * x

    fun palette(n: Int): Int {
        if (n in 0..15) return BASE[n] or (0xFF shl 24)
        if (n in 16..231) return argb(cube((n - 16) / 36), cube((n - 16) / 6 % 6), cube((n - 16) % 6))
        val grey = 8 + 10 * (n.coerceIn(232, 255) - 232)
        return argb(grey, grey, grey)
    }
}

/**
 * Cells a character takes: two for wide East Asian text and emoji, none for combining marks.
 * The emulator and the renderer both use it, so text and its cells always agree.
 */
fun cellWidth(cp: Int): Int = when {
    Character.getType(cp) == Character.NON_SPACING_MARK.toInt() || Character.getType(cp) == Character.ENCLOSING_MARK.toInt() ||
        cp == 0x200D || cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF -> 0
    cp in 0x1100..0x115F || cp in 0x2E80..0x303E || cp in 0x3041..0x33FF || cp in 0x3400..0x4DBF || cp in 0x4E00..0x9FFF ||
        cp in 0xA000..0xA4CF || cp in 0xAC00..0xD7A3 || cp in 0xF900..0xFAFF || cp in 0xFE30..0xFE4F ||
        cp in 0xFF00..0xFF60 || cp in 0xFFE0..0xFFE6 || cp in 0x1F300..0x1F64F || cp in 0x1F900..0x1F9FF || cp in 0x20000..0x3FFFD -> 2
    else -> 1
}

