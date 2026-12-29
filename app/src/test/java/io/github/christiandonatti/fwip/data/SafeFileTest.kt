package io.github.christiandonatti.fwip.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SafeFileTest {
    private val dir = Files.createTempDirectory("fwip").toFile()
    private val file = File(dir, "progress.json")

    /** Stands for a parser: a file cut short is refused. */
    private val whole = { s: String -> require(s.endsWith("}")); s }

    @After
    fun clean() { dir.deleteRecursively() }

    @Test
    fun readsWhatWasWritten() {
        assertTrue(SafeFile.write(file, "{1}"))
        assertTrue(SafeFile.write(file, "{2}"))
        assertEquals("{2}", SafeFile.read(file, whole))
    }

    @Test
    fun aDamagedFileFallsBackToThePreviousOne() {
        SafeFile.write(file, "{1}")
        SafeFile.write(file, "{2}")
        file.writeText("{2")
        assertEquals("{1}", SafeFile.read(file, whole))
        file.delete()
        assertTrue(SafeFile.exists(file))
        assertEquals("{1}", SafeFile.read(file, whole))
    }

    @Test
    fun aLateSaveIsSeenByTheNextRead() {
        repeat(50) { i -> SafeFile.writeLater(file) { "{$i}" } }
        assertEquals("{49}", SafeFile.read(file, whole))
        SafeFile.flush()
        assertEquals("{49}", file.readText())
    }

    @Test
    fun deletedMeansGone() {
        SafeFile.write(file, "{1}")
        SafeFile.write(file, "{2}")
        SafeFile.delete(file)
        assertFalse(SafeFile.exists(file))
        assertNull(SafeFile.read(file, whole))
    }
}
