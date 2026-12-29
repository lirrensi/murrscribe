package com.murrscribe.engine.fake

import com.murrscribe.core.DictationCoordinator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FakeAsrEngineTest {
    @Test
    fun coordinatorTranscribesThroughFakeEngine() = runBlocking {
        val coordinator = DictationCoordinator(FakeAsrEngine())
        val transcript = coordinator.transcribe(shortArrayOf(1, 2, 3), "en")
        assertEquals("this is a fake dictation test", transcript.text)
        assertEquals("en", transcript.language)
    }
}
