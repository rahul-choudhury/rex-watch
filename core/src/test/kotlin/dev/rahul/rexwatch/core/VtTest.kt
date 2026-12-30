package dev.rahul.rexwatch.core

import kotlin.test.*

class VtTest {
    private val e = "\u001b"
    private fun vt(columns: Int = 10, rows: Int = 4, input: String = "") = Vt(columns, rows).apply { feed(input) }
    private fun Vt.rows() = text().split("\n")

    @Test fun printsAndWraps() {
        val t = vt(input = "hello world, again")
        assertEquals(listOf("hello worl", "d, again", "", ""), t.rows())
    }

    @Test fun theLastColumnWaitsBeforeWrapping() {
        // Writing the last column leaves the cursor there until the next character, so CR LF after it makes no blank line.
        assertEquals(listOf("0123456789", "next", "", ""), vt(input = "0123456789\r\nnext").rows())
    }

    @Test fun cursorMovesAndErases() {
        val t = vt(input = "aaaaaaaaaa\r\nbbbbbbbbbb$e[1;4H$e[K$e[2;3H$e[1K")
        assertEquals(listOf("aaa", "   bbbbbbb", "", ""), t.rows())
        assertEquals(listOf("", "", "", ""), vt(input = "abc\r\ndef$e[2J").rows())
        assertEquals(listOf("abc", "d", "", ""), vt(input = "abc\r\ndef\r\nghi$e[2;2H$e[J").rows())
    }

    @Test fun scrollsWithinARegion() {
        // Rows 2 and 3 scroll; row 1 and 4 stay, as an agent's header and input box do.
        val t = vt(input = "head\r\none\r\ntwo\r\nfoot$e[2;3r$e[3;1H\nthree")
        assertEquals(listOf("head", "two", "three", "foot"), t.rows())
        val back = vt(input = "head\r\none\r\ntwo\r\nfoot$e[2;3r$e[2;1H${e}Mzero")
        assertEquals(listOf("head", "zero", "one", "foot"), back.rows())
    }

    @Test fun insertsAndDeletesLinesAndCharacters() {
        assertEquals(listOf("a", "", "b", "c"), vt(input = "a\r\nb\r\nc\r\nd$e[2;1H$e[L").rows())
        assertEquals(listOf("a", "c", "d", ""), vt(input = "a\r\nb\r\nc\r\nd$e[2;1H$e[M").rows())
        assertEquals(listOf("acd", "", "", ""), vt(input = "abcd$e[1;2H$e[P").rows())
        assertEquals(listOf("a bcd", "", "", ""), vt(input = "abcd$e[1;2H$e[@").rows())
        assertEquals(listOf("a  d", "", "", ""), vt(input = "abcd$e[1;2H$e[2X").rows())
    }

    @Test fun theAlternateScreenComesAndGoes() {
        val t = vt(input = "shell$e[?1049h${e}[Hagent")
        assertTrue(t.alternate); assertEquals("agent", t.rows()[0])
        t.feed("$e[?1049l")
        assertFalse(t.alternate); assertEquals("shell", t.rows()[0])
    }

    @Test fun mouseAndOtherModes() {
        val t = vt(input = "$e[?1049h$e[?1000;1006h$e[?25l$e[?2004h$e[?1h")
        val s = t.snapshot()
        assertTrue(s.wheelScrolls); assertTrue(s.sgrMouse); assertTrue(s.bracketedPaste); assertTrue(s.applicationCursorKeys)
        assertNull(s.cursorLine, "a hidden cursor isn't drawn")
        t.feed("$e[?1000l"); assertFalse(t.snapshot().wheelScrolls)
    }

    @Test fun synchronizedUpdatesAreMarked() {
        val t = vt(input = "$e[?2026h")
        assertTrue(t.synchronizing)
        t.feed("frame$e[?2026l")
        assertFalse(t.synchronizing)
    }

    @Test fun coloursAndStylesCarryIntoSpans() {
        val line = vt(input = "$e[1;38;2;1;2;3mhi$e[0m there").snapshot().lines.last { it.isNotEmpty() }
        assertEquals("hi", line[0].text); assertEquals(Style(fg = 0xFF010203.toInt(), bold = true), line[0].style)
        assertEquals(" there", line[1].text); assertEquals(Style(), line[1].style)
    }

    @Test fun erasingUsesTheCurrentBackground() {
        val line = vt(input = "$e[44m$e[K").snapshot().lines.first()
        assertEquals(" ".repeat(10), line.single().text)
        assertNotNull(line.single().style.bg)
    }

    @Test fun wideCharactersTakeTwoCells() {
        val t = vt(input = "中文ab")
        assertEquals("中文ab", t.rows()[0])
        t.feed("$e[1;2Hx")
        assertEquals(" x文ab", t.rows()[0], "overwriting half of a wide character blanks the other half")
    }

    @Test fun utf8SplitAcrossChunks() {
        val t = Vt(10, 2)
        val bytes = "❯ ok".encodeToByteArray()
        t.feed(bytes, 0, 2); t.feed(bytes, 2, bytes.size)
        assertEquals("❯ ok", t.rows()[0])
    }

    @Test fun lineDrawingCharacterSet() = assertEquals("┌──┐", vt(input = "$e(0lqqk$e(B").rows()[0])

    @Test fun historyKeepsWhatScrollsOff() {
        val t = vt(columns = 10, rows = 2, input = "1\r\n2\r\n3\r\n4")
        assertEquals(listOf("1", "2", "3", "4"), t.snapshot().lines.map { l -> l.joinToString("") { it.text } })
        assertEquals(3, t.snapshot().cursorLine)
    }

    @Test fun rexMessagesNeedTheRightNonce() {
        val seen = ArrayList<String>()
        val t = Vt(10, 2).apply { nonce = "42"; onRexMessage = { seen += it } }
        t.feed("${e}_rex1;42;{\"type\":\"resize\"}$e\\ok${e}_rex1;7;{\"type\":\"fake\"}$e\\")
        assertEquals(listOf("{\"type\":\"resize\"}"), seen)
        assertEquals("ok", t.rows()[0])
    }

    @Test fun resizeKeepsTheCursorRow() {
        val t = vt(columns = 10, rows = 4, input = "a\r\nb\r\nc\r\nd")
        t.resize(8, 2)
        assertEquals(listOf("c", "d"), t.rows())
        t.resize(8, 3)
        assertEquals(listOf("c", "d", ""), t.rows())
    }

    @Test fun repeatsTheLastCharacter() = assertEquals("─────", vt(input = "─$e[4b").rows()[0])

    @Test fun originModeMovesWithinTheRegion() {
        val t = vt(input = "$e[2;3r$e[?6h$e[1;1Hin$e[?6l")
        assertEquals(listOf("", "in", "", ""), t.rows())
    }
}
