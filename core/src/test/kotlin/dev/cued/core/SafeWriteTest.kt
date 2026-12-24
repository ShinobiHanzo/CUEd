package dev.cued.core

import dev.cued.core.tag.SafeWrite
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Renaming a saved song rewrites its file; a failure must leave the original bytes. */
class SafeWriteTest {
    private val original = byteArrayOf(1, 2, 3)
    private var file = original
    private fun run(write: () -> Unit, check: () -> String?) = SafeWrite.run(write, check) { file = original }

    @Test fun `a good write stays`() {
        assertEquals(SafeWrite.Result.Written, run({ file = byteArrayOf(9) }, { null }))
        assertContentEquals(byteArrayOf(9), file)
    }

    @Test fun `an unreadable result is undone`() {
        val r = run({ file = byteArrayOf(0) }, { "duration=0ms" })
        assertEquals(SafeWrite.Result.Undone("duration=0ms", restored = true), r)
        assertContentEquals(original, file)
    }

    @Test fun `a write that dies half way is undone`() {
        val r = run({ file = byteArrayOf(9); throw IOException("disk full") }, { null })
        assertEquals(SafeWrite.Result.Undone("disk full", restored = true), r)
        assertContentEquals(original, file)
    }

    @Test fun `a refused open changes nothing and reaches the caller`() {
        val thrown = runCatching { SafeWrite.run({ throw SecurityException("ask first") }, { null }) { error("must not restore") } }.exceptionOrNull()
        assertTrue(thrown is SecurityException)
    }

    @Test fun `a failed undo says so`() {
        val r = SafeWrite.run({ throw IOException("disk full") }, { null }) { throw IOException("gone") }
        assertEquals(SafeWrite.Result.Undone("disk full", restored = false), r)
    }
}
