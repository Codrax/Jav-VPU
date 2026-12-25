package jav.vpu

import kotlin.test.Test
import kotlin.test.assertEquals

class UtilTest {
    @Test fun collapsesLoops() {
        assertEquals("Turn the volume.", collapseRepeats(List(40) { "Turn the volume." }.joinToString(" ")))
        assertEquals("ok ok", collapseRepeats("ok ok"))
        assertEquals("Hey Jav, play music.", collapseRepeats("Hey Jav, play music."))
        assertEquals("a b c then d", collapseRepeats("a b c a b c a b c then d"))
    }
}
