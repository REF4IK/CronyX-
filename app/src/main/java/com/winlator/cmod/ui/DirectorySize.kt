package com.winlator.cmod.ui

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val directorySizeDispatcher = Dispatchers.IO.limitedParallelism(1)

/** UI metadata must stop with its screen and must not occupy every IO worker. */
internal suspend fun calculateDirectorySize(root: File): Long = withContext(directorySizeDispatcher) {
    val context = coroutineContext
    scanDirectorySize(root) { context.ensureActive() }
}

/** Counts regular files once per path, without following Wine drive links out of the tree. */
internal fun scanDirectorySize(root: File, checkCancelled: () -> Unit): Long {
    val pending = ArrayDeque<java.nio.file.Path>()
    pending.addLast(root.toPath())
    var size = 0L
    while (pending.isNotEmpty()) {
        checkCancelled()
        val path = pending.removeLast()
        try {
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            when {
                attributes.isDirectory -> Files.newDirectoryStream(path).use { entries ->
                    for (entry in entries) {
                        checkCancelled()
                        pending.addLast(entry)
                    }
                }
                attributes.isRegularFile -> size += attributes.size()
            }
        } catch (_: IOException) {
            // Files can disappear or become unreadable while the list is open.
        } catch (_: SecurityException) {
            // Preserve the previous behaviour of ignoring inaccessible entries.
        }
    }
    return size
}
