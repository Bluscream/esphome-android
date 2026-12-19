package io.esphome.app.logs

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LogBookTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /**
     * Regression (audit 4): a channel file was only cut back after a full cap of lines written by one process, so
     * with restarts in between it grew without bound. Loading now cuts an overlong file back to its cap.
     */
    @Test
    fun loadingCutsAnOverlongFileBackToItsCap() {
        val dir = tmp.newFolder("logs")
        File(dir, "kitchen.log").writeText((1..1_000).joinToString("\n", postfix = "\n") { "line $it" })
        File(dir, "core.log").writeText((1..3_000).joinToString("\n", postfix = "\n") { "core $it" })
        File(dir, "short.log").writeText("only\n")
        File(dir, "notes.txt").writeText("not a channel\n")

        val loaded = LogBook.load(dir)

        assertEquals(setOf("kitchen", "core", "short"), loaded.keys)
        assertEquals(400, loaded.getValue("kitchen").size)
        assertEquals("line 1000", loaded.getValue("kitchen").last())
        assertEquals(1_000, loaded.getValue("core").size)
        // On disk too, newest lines kept.
        assertEquals(loaded.getValue("kitchen"), File(dir, "kitchen.log").readLines())
        assertEquals(loaded.getValue("core"), File(dir, "core.log").readLines())
        assertEquals("line 601", File(dir, "kitchen.log").readLines().first())
        assertEquals(listOf("only"), File(dir, "short.log").readLines())
    }
}
