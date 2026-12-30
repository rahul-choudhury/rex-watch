package dev.rahul.rexwatch.core

import kotlin.test.*

class ScreenParserTest {
    private val e = "\u001b"

    @Test fun coloursAndGaps() {
        val s = ScreenParser.parse("$e[1m$e[38;2;1;2;3mhi$e[0m$e[3Cthere\r\nnext$e[2;5H", 2)
        assertEquals("hi   there", s.lineText(0))
        assertEquals(Style(fg = 0xFF010203.toInt(), bold = true), s.lines[0][0].style)
        assertEquals(Style(), s.lines[0][1].style)
        assertEquals(1 to 4, s.cursorLine to s.cursorColumn)
    }

    @Test fun cursorCountsFromTheVisibleScreen() =
        assertEquals(3, ScreenParser.parse("a\r\nb\r\nc\r\nd\r\ne$e[2;1H", 3).cursorLine)

    @Test fun colonColoursAnd256() {
        val s = ScreenParser.parse("$e[38:2::10:20:30ma$e[48;5;196;4mb$e[39;49;24mc", 1).lines[0]
        assertEquals(0xFF0A141E.toInt(), s[0].style.fg)
        assertEquals(0xFFFF0000.toInt(), s[1].style.bg); assertTrue(s[1].style.underline)
        assertEquals(Style(), s[2].style)
    }

    @Test fun fullScreenProgramsWithTheMouseScrollThemselves() {
        assertTrue(ScreenParser.parse("$e[?1049h$e[?1000h$e[?1006hhi", 1).wheelScrolls)
        assertFalse(ScreenParser.parse("$e[?1049hhi", 1).wheelScrolls, "full screen without the mouse")
        assertFalse(ScreenParser.parse("$e[?1000hhi", 1).wheelScrolls, "mouse in the normal screen")
        assertFalse(ScreenParser.parse("$e[?1049h$e[?1002h$e[?1002lhi", 1).wheelScrolls, "mouse turned off again")
    }

    @Test fun wheelNotchesGoInTheFormTheProgramAskedFor() {
        val sgr = ScreenParser.parse("$e[?1049h$e[?1000h$e[?1006h", 1)
        assertEquals("$e[<64;31;21M$e[<64;31;21M", LivePane.wheelReport(-2, sgr, 60 to 40))
        assertEquals("$e[<65;31;21M", LivePane.wheelReport(1, sgr, 60 to 40))
        val legacy = ScreenParser.parse("$e[?1049h$e[?1000h", 1)
        assertEquals("$e[M" + (32 + 64).toChar() + (32 + 31).toChar() + (32 + 21).toChar(), LivePane.wheelReport(-1, legacy, 60 to 40))
    }

    @Test fun modesAndUnknownSequencesLeaveNoText() {
        val s = ScreenParser.parse("$e[?1h$e[?2004h$e]8;;http://x$e\\link$e]8;;\u0007$e(B$e[>4;1mok", 1)
        assertEquals("linkok", s.lineText(0)); assertTrue(s.applicationCursorKeys); assertTrue(s.bracketedPaste)
        ScreenParser.parse("cut off $e[38;2", 1); ScreenParser.parse("$e", 1); ScreenParser.parse("$e]8;;x", 1)
    }
}
