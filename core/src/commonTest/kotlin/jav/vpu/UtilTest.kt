package jav.vpu

import kotlin.test.Test
import kotlin.test.assertEquals

class UtilTest {
    @Test fun collapsesLoops() {
        assertEquals("Turn the volume.", collapseRepeats(List(40) { "Turn the volume." }.joinToString(" ")))
        assertEquals("ok ok", collapseRepeats("ok ok"))
        assertEquals("Hey Jav, play music.", collapseRepeats("Hey Jav, play music."))
        assertEquals("a b c then d", collapseRepeats("a b c a b c a b c then d"))
        assertEquals("Open music.", collapseRepeats("Open music. Open music."))
        assertEquals("Open music.", collapseRepeats("Open music. - Open music! - Open music, Open music Open music."))
        assertEquals("Jav, open music, please", collapseRepeats("Jav, open music, open music, please"))
        assertEquals("bye bye", collapseRepeats("bye bye"))
        assertEquals("Run this script.", collapseRepeats(List(7) { "Run this script." }.joinToString(" ")))
        assertEquals("Run this script.", collapseRepeats("Run this script.Run this script.Run this script.\nRun this script."))
        assertEquals("Jav, run this script.", collapseRepeats("Jav, run this script. Run this script!  run this script, Run this script."))
        assertEquals("e.g. 3.5 kg, U.S.A. too", collapseRepeats("e.g. 3.5 kg, U.S.A. too"))
        // Owner's screenshot: a 9-word question looped in the live text.
        assertEquals("Yo, what is in my task list on my phone?", collapseRepeats(List(7) { "Yo, what is in my task list on my phone?" }.joinToString(" ")))
    }
}
