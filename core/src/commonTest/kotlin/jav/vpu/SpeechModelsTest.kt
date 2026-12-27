package jav.vpu

import kotlin.test.Test
import kotlin.test.assertEquals

class SpeechModelsTest {
    @Test fun listsOnePerModelSmallestFirst() {
        val got = speechModels(listOf("ggml-large-v3-turbo-q5_0.bin", "ggml-base.en.bin", "ggml-base.en-q8_0.bin", "ggml-small.en.bin",
            "ggml-base-q8_0.bin", "ggml-medium.en-q5_0.bin", "notes.txt", "ggml-tiny-for-tests.bin"))
        assertEquals(listOf("whisper/ggml-base-q8_0.bin", "whisper/ggml-base.en-q8_0.bin", "whisper/ggml-small.en.bin",
            "whisper/ggml-medium.en-q5_0.bin", "whisper/ggml-large-v3-turbo-q5_0.bin"), got)
        assertEquals("large-v3-turbo", speechModelName(got.last()))
        assertEquals("base (English only)", speechModelName("whisper/ggml-base.en-q8_0.bin"))
    }
}
