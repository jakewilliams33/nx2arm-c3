package com.nx.android.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.Os
import com.nx.android.domain.PickedPaths
import java.io.File
import java.io.IOException

/** Turns what the system file picker gives (content URIs) into files the porter can open. */
class PickedFiles(private val ctx: Context) {

    /** One picked document. [file]: its own path when the app can read it there, null when it has to be copied. */
    data class Item(val uri: Uri, val name: String, val size: Long, val file: File?)

    class NoSpace(val needBytes: Long, val freeBytes: Long) : IOException("not enough space for the copy")

    fun inspect(uri: Uri): Item {
        var name: String? = null
        var size = -1L
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    if (!c.isNull(0)) name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        val file = path(uri, size)
        return Item(uri, PickedPaths.safeName(file?.name ?: name), if (size >= 0) size else file?.length() ?: -1L, file)
    }

    /** The folder behind a picked tree, when the app can list it by its path; null otherwise (a cloud drive has none) */
    fun folder(tree: Uri): File? {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
        val primary = Environment.getExternalStorageDirectory().path
        return PickedPaths.candidates(tree.authority, id, primary, volumeRoots(), allowRoot = true).map(::File)
            .firstOrNull { it.isDirectory && it.listFiles() != null }
    }

    private fun path(uri: Uri, size: Long): File? {
        if (uri.scheme == "file") return uri.path?.let(::File)?.takeIf { readable(it, size) }
        val id = runCatching { if (DocumentsContract.isDocumentUri(ctx, uri)) DocumentsContract.getDocumentId(uri) else null }.getOrNull()
        val primary = Environment.getExternalStorageDirectory().path
        PickedPaths.candidates(uri.authority, id, primary, volumeRoots()).map(::File).firstOrNull { readable(it, size) }?.let { return it }
        // any other provider: the descriptor it opens may still be a plain file of the shared storage
        return runCatching {
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                PickedPaths.fromLink(Os.readlink("/proc/self/fd/${fd.fd}")).map(::File).firstOrNull { readable(it, size) }
            }
        }.getOrNull()
    }

    /** Reading one byte is the proof: canRead() alone says yes to files a removable volume then refuses. */
    private fun readable(f: File, size: Long): Boolean = try {
        f.isFile && (size < 0 || f.length() == size) && f.inputStream().use { it.read() >= 0 }
    } catch (e: Exception) {
        false
    }

    private fun volumeRoots(): Map<String, String> {
        if (Build.VERSION.SDK_INT < 30) return emptyMap()
        val sm = ctx.getSystemService(StorageManager::class.java) ?: return emptyMap()
        return sm.storageVolumes.mapNotNull { v ->
            val id = v.uuid ?: return@mapNotNull null
            v.directory?.let { id.lowercase() to it.path }
        }.toMap()
    }

    /**
     * Copies [items] into the app's folder [slot], for files with no path of their own (a cloud drive, a USB drive
     * only the system can read). Games share one folder, so an update picked later lands beside its base game;
     * a dump of the same title, or a file of the same name, replaces the one before.
     *
     * [cancelled] is asked between blocks; [onProgress] gets the bytes done and the total (-1: not known).
     */
    fun copy(slot: String, items: List<Item>, cancelled: () -> Boolean, onProgress: (Long, Long) -> Unit): List<File> {
        val dir = File(root(ctx), slot)
        if (slot == IMPORTS) dir.deleteRecursively()   // the earlier package was unpacked long ago
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create ${dir.path}")
        dir.listFiles().orEmpty().filter { it.name.endsWith(PART) }.forEach { it.delete() }
        val total = if (items.any { it.size < 0 }) -1L else items.sumOf { it.size }
        val replaced = items.associateWith { item ->
            val title = PickedPaths.titleId(item.name)
            dir.listFiles().orEmpty().filter { it.name == item.name || (title != null && PickedPaths.titleId(it.name) == title) }
        }
        // the older copies go only when the new one is whole, so both have to fit for a while
        if (total > 0 && dir.usableSpace < total + MARGIN) throw NoSpace(total + MARGIN, dir.usableSpace)
        var done = 0L
        return items.map { item ->
            val part = File(dir, item.name + PART)
            try {
                val input = ctx.contentResolver.openInputStream(item.uri) ?: throw IOException("cannot open ${item.name}")
                input.use { src ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(1 shl 20)
                        var told = 0L
                        while (true) {
                            if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
                            val n = src.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (done - told >= STEP) { told = done; onProgress(done, total) }
                        }
                    }
                }
                if (item.size >= 0 && part.length() != item.size) throw IOException("${item.name}: the copy is incomplete")
                replaced[item].orEmpty().forEach { it.delete() }
                val target = File(dir, item.name)
                if (!part.renameTo(target)) throw IOException("cannot write ${target.path}")
                target
            } finally {
                part.delete()
            }
        }
    }

    companion object {
        const val GAMES = "games"
        private const val IMPORTS = "imports"

        /** Where a single file is copied: a package is read once, anything else (the keys, a font) stays for later ports */
        fun slotOf(name: String): String = if (name.endsWith(".zip", ignoreCase = true)) IMPORTS else "files"

        private const val PART = ".part"
        private const val MARGIN = 256L shl 20
        private const val STEP = 8L shl 20

        private fun root(ctx: Context) = File(ctx.filesDir, "picked")

        /** The dumps copied so far (the base game a later pick of the update belongs to) */
        fun games(ctx: Context): List<File> = File(root(ctx), GAMES).listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(PART) }

        /** A finished port no longer reads the dumps: the app's own copies go, the player's files are never touched. */
        fun clearGames(ctx: Context) { File(root(ctx), GAMES).deleteRecursively() }
    }
}
