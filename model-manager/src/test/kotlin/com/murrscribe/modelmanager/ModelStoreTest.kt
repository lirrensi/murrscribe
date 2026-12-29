package com.murrscribe.modelmanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModelStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun sha256AndVerify() {
        val f = tmp.newFile("model.bin").apply { writeBytes("murrscribe".toByteArray()) }
        val hash = ModelStore.sha256(f)
        assertEquals(64, hash.length)
        assertTrue(ModelStore.verify(f, f.length(), hash))
        assertFalse(ModelStore.verify(f, f.length() + 1, hash))
        assertFalse(ModelStore.verify(f, f.length(), "0".repeat(64)))
    }

    @Test
    fun atomicInstallProducesTargetAndNoTmpLeftovers() {
        val src = tmp.newFile("src.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val dir = tmp.newFolder("models")
        val installed = ModelStore.installAtomically(src, dir, "model.bin")
        assertEquals("model.bin", installed.name)
        assertEquals(3, installed.readBytes().size)
        assertTrue(dir.listFiles()?.none { it.name.startsWith(".") } == true)
    }
}
