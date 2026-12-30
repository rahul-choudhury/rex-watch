package dev.rahul.rexwatch.core

/**
 * A small terminal emulator: enough of what full-screen agents print (Claude Code, Codex, pi) to
 * keep their screen up to date from the terminal stream, without asking the server for each frame.
 * It answers nothing back: the server's own terminal already does that for the program.
 *
 * Feed it bytes in order with [feed]; read the screen with [snapshot]. Not thread-safe.
 */
class Vt(columns: Int = 80, rows: Int = 24) {
    var columns = columns; private set
    var rows = rows; private set

    /** Messages Rex places in the stream, as `ESC _ rex1;<nonce>;<json> ESC \`. */
    var nonce: String? = null
    var onRexMessage: (String) -> Unit = {}

    private class Cell(var text: String = " ", var style: Style = Style(), var width: Int = 1)

    private inner class Buffer(val keepsHistory: Boolean) {
        var lines = MutableList(rows) { blankLine(Style()) }
        val history = ArrayDeque<Array<Cell>>()
        var saved: Saved? = null
    }

    private data class Saved(val x: Int, val y: Int, val style: Style, val wrap: Boolean, val origin: Boolean, val graphics: Boolean)

    private var main = Buffer(keepsHistory = true)
    private var alt = Buffer(keepsHistory = false)
    private var buf = main
    val alternate get() = buf === alt

    private var x = 0
    private var y = 0
    private var wrapPending = false
    private var style = Style()
    private var top = 0
    private var bottom = rows - 1
    private var tabs = BooleanArray(columns) { it % 8 == 0 }
    private var lastPrinted: String? = null

    private var autowrap = true
    private var origin = false
    private var insert = false
    private var graphics = false
    private var g0Graphics = false
    private var g1Graphics = false
    var cursorVisible = true; private set
    var applicationCursorKeys = false; private set
    var bracketedPaste = false; private set
    var sgrMouse = false; private set
    private val mouse = HashSet<Int>()
    /** Inside a synchronized update (mode 2026): the program is part way through a frame. */
    var synchronizing = false; private set
    val mouseTracking get() = mouse.isNotEmpty()

    // Parser state.
    private enum class State { Ground, Escape, EscapeIntermediate, Csi, Osc, Str, StrEscape, OscEscape }
    private var state = State.Ground
    private val params = StringBuilder()
    private var intermediate = StringBuilder()
    private var strKind = ' '
    private val str = StringBuilder()
    private var escIntermediate = ' '
    // UTF-8 decoding across chunks.
    private var utfNeed = 0
    private var utfCp = 0

    private fun blankLine(s: Style) = Array(columns) { Cell(" ", s, 1) }
    private fun eraseStyle() = Style(bg = style.bg)

    fun feed(bytes: ByteArray, from: Int = 0, to: Int = bytes.size) {
        for (i in from until to) {
            val b = bytes[i].toInt() and 0xFF
            if (utfNeed > 0) {
                if (b and 0xC0 == 0x80) {
                    utfCp = (utfCp shl 6) or (b and 0x3F)
                    if (--utfNeed == 0) step(utfCp)
                    continue
                }
                utfNeed = 0; step(0xFFFD)
            }
            when {
                b < 0x80 -> step(b)
                b and 0xE0 == 0xC0 -> { utfCp = b and 0x1F; utfNeed = 1 }
                b and 0xF0 == 0xE0 -> { utfCp = b and 0x0F; utfNeed = 2 }
                b and 0xF8 == 0xF0 -> { utfCp = b and 0x07; utfNeed = 3 }
                else -> step(0xFFFD)
            }
        }
    }

    fun feed(text: String) = feed(text.encodeToByteArray())

    private fun step(c: Int) {
        when (state) {
            State.Ground -> when {
                c == 0x1B -> { state = State.Escape }
                c < 0x20 || c == 0x7F -> control(c)
                c in 0x80..0x9F -> {}
                else -> print(c)
            }
            State.Escape -> escape(c)
            State.EscapeIntermediate -> { designate(escIntermediate, c); state = State.Ground }
            State.Csi -> when {
                c == 0x1B -> state = State.Escape
                c in 0x40..0x7E -> { csi(c.toChar()); state = State.Ground }
                c in 0x20..0x2F -> intermediate.append(c.toChar())
                c in 0x30..0x3F -> params.append(c.toChar())
                c < 0x20 -> control(c)
                else -> state = State.Ground
            }
            State.Osc -> when (c) {
                0x07 -> { osc(); state = State.Ground }
                0x1B -> state = State.OscEscape
                else -> if (str.length < 4096) str.appendCodePoint(c)
            }
            State.OscEscape -> { osc(); state = State.Ground; if (c != '\\'.code) step(c) }
            State.Str -> when (c) {
                0x1B -> state = State.StrEscape
                else -> if (str.length < 65_536) str.appendCodePoint(c)
            }
            State.StrEscape -> {
                if (c == '\\'.code) { string(); state = State.Ground }
                else { str.append('\u001b').appendCodePoint(c); state = State.Str }
            }
        }
    }

    private fun escape(c: Int) {
        state = State.Ground
        when (c.toChar()) {
            '[' -> { params.clear(); intermediate.clear(); state = State.Csi }
            ']' -> { str.clear(); state = State.Osc }
            'P', '_', '^', 'X' -> { str.clear(); strKind = c.toChar(); state = State.Str }
            '(', ')', '*', '+', '#', '%' -> { escIntermediate = c.toChar(); state = State.EscapeIntermediate }
            '7' -> saveCursor()
            '8' -> restoreCursor()
            'D' -> { wrapPending = false; index() }
            'E' -> { wrapPending = false; x = 0; index() }
            'M' -> { wrapPending = false; reverseIndex() }
            'H' -> if (x < columns) tabs[x] = true
            'c' -> reset()
            '\\', '=', '>' -> {}
            else -> {}
        }
    }

    private fun designate(which: Char, c: Int) {
        val lines = c == '0'.code
        when (which) { '(' -> g0Graphics = lines; ')' -> g1Graphics = lines }
        if (which == '(') graphics = g0Graphics
    }

    private fun control(c: Int) {
        when (c) {
            0x08 -> { if (x > 0) x--; wrapPending = false }
            0x09 -> { wrapPending = false; x = nextTab(x) }
            0x0A, 0x0B, 0x0C -> { wrapPending = false; index() }
            0x0D -> { x = 0; wrapPending = false }
            0x0E -> graphics = g1Graphics
            0x0F -> graphics = g0Graphics
            else -> {}
        }
    }

    private fun nextTab(from: Int): Int {
        var i = from + 1
        while (i < columns - 1 && !tabs[i]) i++
        return i.coerceAtMost(columns - 1)
    }

    private fun print(c0: Int) {
        val c = if (graphics && c0 in 0x60..0x7E) DEC_GRAPHICS[c0 - 0x60].code else c0
        val width = cellWidth(c)
        val text = String(Character.toChars(c))
        if (width == 0) {
            // A combining mark or joiner belongs to the character before it.
            val at = if (wrapPending) x else x - 1
            val line = buf.lines[y]
            var i = at.coerceIn(0, columns - 1)
            while (i > 0 && line[i].width == 0) i--
            if (at >= 0) line[i].text += text
            return
        }
        if (wrapPending && autowrap) { x = 0; index() }
        wrapPending = false
        if (width == 2 && x == columns - 1) {
            if (!autowrap) return
            put(x, " ", 1); x = 0; index()
        }
        if (insert) shiftRight(x, width)
        put(x, text, width)
        lastPrinted = text
        if (x + width >= columns) { x = columns - 1; wrapPending = autowrap } else x += width
    }

    private fun put(at: Int, text: String, width: Int) {
        val line = buf.lines[y]
        unsplit(line, at)
        if (width == 2 && at + 1 < columns) unsplit(line, at + 1)
        line[at] = Cell(text, style, width)
        if (width == 2 && at + 1 < columns) line[at + 1] = Cell("", style, 0)
    }

    /** Overwriting half of a wide character blanks the other half. */
    private fun unsplit(line: Array<Cell>, at: Int) {
        val cell = line[at]
        if (cell.width == 0 && at > 0) line[at - 1] = Cell(" ", line[at - 1].style, 1)
        if (cell.width == 2 && at + 1 < columns) line[at + 1] = Cell(" ", cell.style, 1)
    }

    private fun shiftRight(at: Int, n: Int) {
        val line = buf.lines[y]
        for (i in columns - 1 downTo at + n) line[i] = line[i - n]
        for (i in at until (at + n).coerceAtMost(columns)) line[i] = Cell(" ", eraseStyle(), 1)
        if (line[columns - 1].width == 2) line[columns - 1] = Cell(" ", line[columns - 1].style, 1)
    }

    private fun index() {
        if (y == bottom) scrollUp(1) else if (y < rows - 1) y++
    }

    private fun reverseIndex() {
        if (y == top) scrollDown(1) else if (y > 0) y--
    }

    private fun scrollUp(n: Int) {
        repeat(n.coerceAtMost(bottom - top + 1)) {
            val gone = buf.lines.removeAt(top)
            if (buf.keepsHistory && top == 0 && buf === main) {
                buf.history.addLast(gone)
                while (buf.history.size > HISTORY) buf.history.removeFirst()
            }
            buf.lines.add(bottom, blankLine(eraseStyle()))
        }
    }

    private fun scrollDown(n: Int) {
        repeat(n.coerceAtMost(bottom - top + 1)) {
            buf.lines.removeAt(bottom)
            buf.lines.add(top, blankLine(eraseStyle()))
        }
    }

    private fun args(): List<Int?> = if (params.isEmpty()) emptyList() else
        params.toString().trimStart('?', '>', '<', '=').split(';').map { it.substringBefore(':').toIntOrNull() }

    private fun arg(list: List<Int?>, i: Int, default: Int) = list.getOrNull(i)?.takeIf { it != 0 } ?: default

    private fun csi(f: Char) {
        val p = params.toString()
        val prefix = p.firstOrNull()?.takeIf { it in "?><=" }
        val a = args()
        val inter = intermediate.toString()
        if (inter.isNotEmpty()) {
            if (inter == "!" && f == 'p') softReset()
            return
        }
        if (prefix == '?') { if (f == 'h' || f == 'l') privateMode(a, f == 'h'); return }
        if (prefix != null) return
        when (f) {
            '@' -> { wrapPending = false; shiftRight(x, arg(a, 0, 1).coerceAtMost(columns - x)) }
            'A' -> { wrapPending = false; y = (y - arg(a, 0, 1)).coerceAtLeast(if (y >= top) top else 0) }
            'B' -> { wrapPending = false; y = (y + arg(a, 0, 1)).coerceAtMost(if (y <= bottom) bottom else rows - 1) }
            'C', 'a' -> { wrapPending = false; x = (x + arg(a, 0, 1)).coerceAtMost(columns - 1) }
            'D' -> { wrapPending = false; x = (x - arg(a, 0, 1)).coerceAtLeast(0) }
            'E' -> { wrapPending = false; x = 0; y = (y + arg(a, 0, 1)).coerceAtMost(if (y <= bottom) bottom else rows - 1) }
            'F' -> { wrapPending = false; x = 0; y = (y - arg(a, 0, 1)).coerceAtLeast(if (y >= top) top else 0) }
            'G', '`' -> { wrapPending = false; x = (arg(a, 0, 1) - 1).coerceIn(0, columns - 1) }
            'H', 'f' -> moveTo(arg(a, 0, 1) - 1, arg(a, 1, 1) - 1)
            'I' -> { wrapPending = false; repeat(arg(a, 0, 1)) { x = nextTab(x) } }
            'Z' -> { wrapPending = false; repeat(arg(a, 0, 1)) { var i = x - 1; while (i > 0 && !tabs[i]) i--; x = i.coerceAtLeast(0) } }
            'J' -> eraseDisplay(a.getOrNull(0) ?: 0)
            'K' -> eraseLine(a.getOrNull(0) ?: 0)
            'L' -> if (y in top..bottom) { wrapPending = false; val n = arg(a, 0, 1).coerceAtMost(bottom - y + 1); repeat(n) { buf.lines.removeAt(bottom); buf.lines.add(y, blankLine(eraseStyle())) }; x = 0 }
            'M' -> if (y in top..bottom) { wrapPending = false; val n = arg(a, 0, 1).coerceAtMost(bottom - y + 1); repeat(n) { buf.lines.removeAt(y); buf.lines.add(bottom, blankLine(eraseStyle())) }; x = 0 }
            'P' -> {
                wrapPending = false
                val line = buf.lines[y]; val n = arg(a, 0, 1).coerceAtMost(columns - x)
                unsplit(line, x)
                for (i in x until columns) line[i] = if (i + n < columns) line[i + n] else Cell(" ", eraseStyle(), 1)
                if (line[x].width == 0) line[x] = Cell(" ", line[x].style, 1)
            }
            'S' -> scrollUp(arg(a, 0, 1))
            'T' -> scrollDown(arg(a, 0, 1))
            'X' -> {
                wrapPending = false
                val line = buf.lines[y]; val n = arg(a, 0, 1)
                for (i in x until (x + n).coerceAtMost(columns)) { unsplit(line, i); line[i] = Cell(" ", eraseStyle(), 1) }
            }
            'b' -> lastPrinted?.let { t -> repeat(arg(a, 0, 1).coerceAtMost(columns * rows)) { t.codePoints().forEach(::print) } }
            'd' -> { wrapPending = false; y = (arg(a, 0, 1) - 1 + if (origin) top else 0).coerceIn(0, rows - 1) }
            'e' -> { wrapPending = false; y = (y + arg(a, 0, 1)).coerceAtMost(rows - 1) }
            'g' -> when (a.getOrNull(0) ?: 0) { 0 -> if (x < columns) tabs[x] = false; 3 -> tabs.fill(false) }
            'h', 'l' -> if ((a.getOrNull(0) ?: 0) == 4) insert = f == 'h'
            'm' -> style = ScreenParser.sgr(style, p)
            'r' -> {
                val t = arg(a, 0, 1) - 1; val b = arg(a, 1, rows) - 1
                if (t < b && b < rows) { top = t; bottom = b } else { top = 0; bottom = rows - 1 }
                moveTo(0, 0)
            }
            's' -> saveCursor()
            'u' -> restoreCursor()
            else -> {}
        }
    }

    private fun moveTo(row: Int, column: Int) {
        wrapPending = false
        val base = if (origin) top else 0
        y = (row + base).coerceIn(if (origin) top else 0, if (origin) bottom else rows - 1)
        x = column.coerceIn(0, columns - 1)
    }

    private fun eraseDisplay(mode: Int) {
        wrapPending = false
        when (mode) {
            0 -> { eraseLine(0); for (r in y + 1 until rows) buf.lines[r] = blankLine(eraseStyle()) }
            1 -> { eraseLine(1); for (r in 0 until y) buf.lines[r] = blankLine(eraseStyle()) }
            2 -> for (r in 0 until rows) buf.lines[r] = blankLine(eraseStyle())
            3 -> buf.history.clear()
        }
    }

    private fun eraseLine(mode: Int) {
        val line = buf.lines[y]
        val range = when (mode) { 0 -> x until columns; 1 -> 0..x.coerceAtMost(columns - 1); else -> 0 until columns }
        for (i in range) { unsplit(line, i); line[i] = Cell(" ", eraseStyle(), 1) }
    }

    private fun privateMode(a: List<Int?>, on: Boolean) {
        for (m in a) when (m) {
            1 -> applicationCursorKeys = on
            6 -> { origin = on; moveTo(0, 0) }
            7 -> autowrap = on
            25 -> cursorVisible = on
            47, 1047 -> switchScreen(on, clear = m == 1047 && !on)
            1049 -> if (on) { saveCursor(); switchScreen(true, clear = false); clearAlt() } else { switchScreen(false, clear = false); restoreCursor() }
            1000, 1002, 1003 -> if (on) mouse += m else mouse -= m
            1006 -> sgrMouse = on
            2004 -> bracketedPaste = on
            2026 -> synchronizing = on
            else -> {}
        }
    }

    private fun clearAlt() { for (r in 0 until rows) alt.lines[r] = blankLine(Style()) }

    private fun switchScreen(toAlt: Boolean, clear: Boolean) {
        if (toAlt == alternate) return
        if (clear && alternate) clearAlt()
        buf = if (toAlt) alt else main
        wrapPending = false
    }

    private fun saveCursor() { buf.saved = Saved(x, y, style, wrapPending, origin, graphics) }

    private fun restoreCursor() {
        val s = buf.saved ?: Saved(0, 0, Style(), false, false, false)
        x = s.x.coerceIn(0, columns - 1); y = s.y.coerceIn(0, rows - 1)
        style = s.style; wrapPending = s.wrap; origin = s.origin; graphics = s.graphics
    }

    private fun softReset() {
        cursorVisible = true; origin = false; autowrap = true; insert = false; applicationCursorKeys = false
        top = 0; bottom = rows - 1; style = Style(); graphics = false; g0Graphics = false; g1Graphics = false
        main.saved = null; alt.saved = null
    }

    private fun reset() {
        main = Buffer(true); alt = Buffer(false); buf = main
        x = 0; y = 0; wrapPending = false; softReset()
        bracketedPaste = false; sgrMouse = false; mouse.clear(); synchronizing = false
        tabs = BooleanArray(columns) { it % 8 == 0 }
    }

    private fun osc() { str.clear() }

    private fun string() {
        val body = str.toString(); str.clear()
        if (strKind != '_' || !body.startsWith("rex1;")) return
        val rest = body.removePrefix("rex1;")
        // A look-alike the program printed carries the wrong nonce, or none.
        if (nonce == null || rest.substringBefore(';') != nonce) return
        onRexMessage(rest.substringAfter(';'))
    }

    /** Takes a new size. Full-screen programs redraw themselves after one, so this keeps it simple. */
    fun resize(newColumns: Int, newRows: Int) {
        if (newColumns == columns && newRows == rows) return
        for (b in listOf(main, alt)) {
            val lines = b.lines.map { old -> Array(newColumns) { i -> if (i < old.size) old[i] else Cell(" ", Style(), 1) } }.toMutableList()
            for (l in lines) if (newColumns > 0 && l[newColumns - 1].width == 2) l[newColumns - 1] = Cell(" ", l[newColumns - 1].style, 1)
            // Fewer rows: drop from the top above the cursor first, as terminals do, keeping the cursor's row.
            val cursorRow = if (b === buf) y else lines.size - 1
            var drop = (lines.size - newRows).coerceAtLeast(0)
            val fromTop = (cursorRow - newRows + 1).coerceIn(0, drop)
            repeat(fromTop) { val gone = lines.removeAt(0); if (b.keepsHistory) b.history.addLast(gone) }
            drop -= fromTop
            repeat(drop) { lines.removeAt(lines.size - 1) }
            while (lines.size < newRows) lines.add(Array(newColumns) { Cell(" ", Style(), 1) })
            b.lines = lines
            if (b === buf) y = (y - fromTop).coerceIn(0, newRows - 1)
        }
        columns = newColumns; rows = newRows
        x = x.coerceIn(0, columns - 1); wrapPending = false
        top = 0; bottom = rows - 1
        tabs = BooleanArray(columns) { it % 8 == 0 }
    }

    /** The screen as plain text, one line per row, trailing blanks dropped. */
    fun text(): String = buf.lines.joinToString("\n") { line -> line.joinToString("") { it.text }.trimEnd() }

    /** The screen as the renderer draws it, with the history above it on the main screen. */
    fun snapshot(): Screen {
        val shown = (if (buf.keepsHistory) buf.history.toList() else emptyList()) + buf.lines
        val lines = shown.map(::spans)
        val above = shown.size - rows
        return Screen(
            lines, if (cursorVisible) above + y else null, if (cursorVisible) x else null,
            applicationCursorKeys, bracketedPaste, wheelScrolls = alternate && mouseTracking, sgrMouse = sgrMouse,
        )
    }

    private fun spans(line: Array<Cell>): List<Span> {
        // Trailing blanks in the default style carry nothing to draw.
        var end = line.size
        while (end > 0 && line[end - 1].let { it.width == 1 && it.text == " " && it.style.bg == null && !it.style.inverse }) end--
        val out = ArrayList<Span>()
        val text = StringBuilder()
        var style: Style? = null
        for (i in 0 until end) {
            val c = line[i]
            if (c.width == 0) continue
            if (c.style != style && text.isNotEmpty()) { out.add(Span(text.toString(), style!!)); text.clear() }
            style = c.style
            text.append(c.text)
        }
        if (text.isNotEmpty()) out.add(Span(text.toString(), style!!))
        return out
    }

    private companion object {
        const val HISTORY = 2_000
        /** DEC special graphics, for `ESC ( 0`: the line-drawing set, from ` to ~. */
        val DEC_GRAPHICS = "◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·".toCharArray()
    }
}
