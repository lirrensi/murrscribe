package com.murrscribe.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class CompositeTextPostProcessorTest {

    private fun stage(id: String, transform: (String) -> String) = object : TextPostProcessor {
        override val id: String = id
        override suspend fun process(transcript: Transcript, language: String?): Transcript =
            transcript.copy(text = transform(transcript.text))
    }

    private fun failingStage(id: String) = object : TextPostProcessor {
        override val id: String = id
        override suspend fun process(transcript: Transcript, language: String?): Transcript =
            throw IllegalStateException("boom")
    }

    @Test
    fun stagesRunInOrder() = runBlocking {
        val chain = CompositeTextPostProcessor(
            listOf(
                stage("a") { "$it-A" },
                stage("b") { "$it-B" },
            ),
        )
        val out = chain.process(Transcript(text = "base", rawText = "base"), "en")
        assertEquals("base-A-B", out.text)
        assertEquals("base", out.rawText)
        assertEquals("a+b", chain.id)
    }

    @Test
    fun failingStageKeepsPreviousOutput() = runBlocking {
        val chain = CompositeTextPostProcessor(
            listOf(
                stage("a") { "$it-A" },
                failingStage("boom"),
                stage("c") { "$it-C" },
            ),
        )
        val out = chain.process(Transcript(text = "base"), null)
        assertEquals("base-A-C", out.text)
    }
}
