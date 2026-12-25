package jav.vpu

import kotlin.test.Test
import kotlin.test.assertEquals

class WakePhraseTest {
    @Test fun restoresDroppedWakePhrase() {
        assertEquals("Yo Javy, what devices do I have connected?",
            WakePhrase.restore("Yo Javy, what devices do I have connected", ", what devices do I have connected?"))
        assertEquals("Hey Jav, what time is it?", WakePhrase.restore("Hey Jav what time is it", "What time is it?"))
    }

    @Test fun leavesGoodFinalsAlone() {
        assertEquals("Yo Javy, what time is it?", WakePhrase.restore("Yo Jeevey what time", "Yo Javy, what time is it?"))
        assertEquals("Pass the salt.", WakePhrase.restore("pass the salt", "Pass the salt."))
        assertEquals("What time is it?", WakePhrase.restore(null, "What time is it?"))
        // Name at the end: nothing was dropped at the start.
        assertEquals("Can you change this song, Jav?", WakePhrase.restore("Can you change this song Jav", "Can you change this song, Jav?"))
    }

    @Test fun clippedFinalWithMangledLiveName() {
        assertEquals("Yo Jeevey, what devices do I have?", WakePhrase.restore("Yo Jeevey, what devices do I have", ", what devices do I have?"))
    }
}
