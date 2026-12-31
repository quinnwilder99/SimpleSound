package com.simplesound.app.data

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** Past this the re-scan goes ahead with whatever MediaStore has by then. */
private const val INDEX_TIMEOUT_MS = 30_000L

/**
 * Asks Android to re-index the folders the library lives in (plus Music and Download),
 * so files MediaStore hasn't noticed yet are picked up. Folders are walked recursively
 * on Android 10+; older versions ignore them, leaving just the MediaStore query.
 */
internal suspend fun refreshMediaIndex(
    context: Context,
    trackPaths: List<String>,
) {
    val standard =
        listOf(Environment.DIRECTORY_MUSIC, Environment.DIRECTORY_DOWNLOADS)
            .map { Environment.getExternalStoragePublicDirectory(it) }
            .filter { it.isDirectory }
            .map { it.path }
    val roots = scanRoots(trackPaths, standard)
    if (roots.isEmpty()) return
    val remaining = AtomicInteger(roots.size)
    val done = CompletableDeferred<Unit>()
    MediaScannerConnection.scanFile(context.applicationContext, roots.toTypedArray(), null) { _, _ ->
        if (remaining.decrementAndGet() == 0) done.complete(Unit)
    }
    withTimeoutOrNull(INDEX_TIMEOUT_MS) { done.await() }
}

/**
 * The fewest folders covering every track and [standard]. A track sitting directly in a
 * storage volume's root is left out: that would mean walking the whole volume.
 */
internal fun scanRoots(
    trackPaths: List<String>,
    standard: List<String>,
): List<String> {
    val folders =
        trackPaths
            .filter { MediaStoreScanner.folderOf(it).isNotEmpty() }
            .map { it.substringBeforeLast('/') }
    val roots = mutableListOf<String>()
    // Shortest first, so a parent is always kept before its children are checked.
    for (folder in (folders + standard).distinct().sortedBy { it.length }) {
        if (roots.none { folder.startsWith("$it/") }) roots += folder
    }
    return roots
}
