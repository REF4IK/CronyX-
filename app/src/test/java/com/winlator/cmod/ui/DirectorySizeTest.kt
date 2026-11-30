package com.winlator.cmod.ui

import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DirectorySizeTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun sumsNestedFilesAndIgnoresMissingPaths() {
        val root = temporary.newFolder("container")
        root.resolve("config").writeBytes(ByteArray(3))
        root.resolve("drive_c").mkdir()
        root.resolve("drive_c/game").writeBytes(ByteArray(7))
        assertEquals(10L, scanDirectorySize(root) {})
        assertEquals(0L, scanDirectorySize(root.resolve("missing")) {})
        assertEquals(3L, scanDirectorySize(root.resolve("config")) {})
    }

    @Test
    fun cancellationStopsAnActiveTraversal() {
        val root = temporary.newFolder("cancelled")
        repeat(10) { root.resolve("$it.dat").writeBytes(ByteArray(1)) }
        var checks = 0
        try {
            scanDirectorySize(root) {
                if (++checks == 4) throw CancellationException("screen closed")
            }
            fail("A cancelled screen must not finish the filesystem traversal")
        } catch (_: CancellationException) {
            assertEquals(4, checks)
        }
    }

    @Test
    fun driveLinksCannotRevisitTheContainerOrCountExternalFiles() {
        val root = temporary.newFolder("linked")
        val external = temporary.newFolder("outside")
        root.resolve("local").writeBytes(ByteArray(3))
        external.resolve("external").writeBytes(ByteArray(100))
        try {
            Files.createSymbolicLink(root.resolve("back").toPath(), root.toPath())
            Files.createSymbolicLink(root.resolve("z-drive").toPath(), external.toPath())
        } catch (error: java.io.IOException) {
            assumeNoException("Host cannot create symbolic links", error)
        } catch (error: UnsupportedOperationException) {
            assumeNoException("Host cannot create symbolic links", error)
        }
        var checks = 0
        assertEquals(3L, scanDirectorySize(root) {
            if (++checks > 20) fail("A drive link caused a traversal loop")
        })
    }
}
