package com.nx.android.data.library

import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * nx2arm-c3: moves the game's own files (the RomFS in the build workspace, most of what a port takes) to a folder on
 * another drive, and back. Their place in the workspace becomes a symbolic link: the host, the porter and the
 * per-game changes at launch all keep the path they know.
 *
 * Nothing is taken away before the copy is whole and in place. File times travel too: game_mods compares them to
 * tell whether the copies it derives are up to date.
 *
 * Plain file operations, so the tests run on the JVM.
 */
object GameDataMover {
    /** The folder made in the one the player picks: ours alone, so replacing it never touches their other files */
    const val FOLDER = "Crysis 3 game data"
    private const val PARTIAL = ".partial"
    private const val OLD = ".old"
    private const val LINK = ".link"
    private const val MARGIN = 256L shl 20
    private const val FAT32_MAX = (1L shl 32) - 1
    private const val STEP = 8L shl 20

    enum class Why { MISSING, NO_SPACE, NOT_OURS, READ_ONLY, FILE_TOO_BIG, COPY }
    class Failed(val why: Why, message: String, val needBytes: Long = 0) : IOException(message)

    /** Where the files really are when they were moved away; null while they are in the workspace. The drive may be out. */
    fun movedTo(romfs: File): File? = runCatching {
        val p = romfs.toPath()
        if (Files.isSymbolicLink(p)) Files.readSymbolicLink(p).toFile() else null
    }.getOrNull()

    /** A move cut short between its last steps (the process died): the old folder goes back under its name */
    fun recover(romfs: File) {
        val old = File(romfs.path + OLD)
        val there = Files.exists(romfs.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
        if (old.isDirectory && !there) old.renameTo(romfs)
        Files.deleteIfExists(File(romfs.path + LINK).toPath())
    }

    /** Moves the files to [folder]/[FOLDER]; [onProgress]: bytes done and the total. */
    fun moveOut(romfs: File, folder: File, onProgress: (Long, Long) -> Unit) {
        recover(romfs)
        val before = movedTo(romfs)
        if (!romfs.isDirectory) throw Failed(Why.MISSING, "the game's files are not there: ${romfs.path}")
        val target = File(folder, FOLDER)
        if (target.canonicalFile == romfs.canonicalFile) return
        if (target.exists() && !ours(target)) throw Failed(Why.NOT_OURS, "${target.path} holds other files")
        val part = File(folder, FOLDER + PARTIAL)
        copy(romfs, part, onProgress)
        if (target.exists() && !target.deleteRecursively()) { part.deleteRecursively(); throw Failed(Why.COPY, "the old ${target.path} cannot be replaced") }
        if (!part.renameTo(target)) { part.deleteRecursively(); throw Failed(Why.COPY, "the copy cannot be put in place") }
        val link = File(romfs.path + LINK)
        Files.deleteIfExists(link.toPath())
        Files.createSymbolicLink(link.toPath(), target.toPath())
        if (link.listFiles() == null) { Files.delete(link.toPath()); target.deleteRecursively(); throw Failed(Why.COPY, "the moved files cannot be read back") }
        if (before != null) {
            Files.move(link.toPath(), romfs.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            before.deleteRecursively()
        } else {
            val old = File(romfs.path + OLD)
            old.deleteRecursively()
            if (!romfs.renameTo(old)) { Files.delete(link.toPath()); target.deleteRecursively(); throw Failed(Why.COPY, "the game's folder is in use") }
            if (!link.renameTo(romfs)) { old.renameTo(romfs); Files.deleteIfExists(link.toPath()); target.deleteRecursively(); throw Failed(Why.COPY, "the link cannot be made") }
            old.deleteRecursively()
        }
    }

    /** Brings the files back into the workspace. */
    fun moveBack(romfs: File, onProgress: (Long, Long) -> Unit) {
        recover(romfs)
        val from = movedTo(romfs) ?: return
        if (!from.isDirectory) throw Failed(Why.MISSING, "the drive is not connected: ${from.path}")
        val part = File(romfs.path + PARTIAL)
        copy(from, part, onProgress)
        Files.delete(romfs.toPath())   // the link alone
        if (!part.renameTo(romfs)) {
            Files.createSymbolicLink(romfs.toPath(), from.toPath()); part.deleteRecursively()
            throw Failed(Why.COPY, "the copy cannot be put in place")
        }
        from.deleteRecursively()
    }

    /** Empty, or what an earlier move left: Crysis 3's own top folders and nothing else beside them */
    private fun ours(dir: File): Boolean {
        val names = dir.list() ?: return false
        return names.isEmpty() || ("c3" in names && "engine" in names)
    }

    private fun copy(src: File, part: File, onProgress: (Long, Long) -> Unit) {
        part.deleteRecursively()
        if (!part.mkdirs()) throw Failed(Why.READ_ONLY, "${part.parent} cannot be written")
        try {
            val files = src.walkTopDown().onFail { f, e -> throw Failed(Why.COPY, "${f.name}: ${e.message}") }.filter { it.isFile }.toList()
            if (files.isEmpty()) throw Failed(Why.MISSING, "no files in ${src.path}")
            val total = files.sumOf { it.length() }
            if (part.usableSpace < total + MARGIN) throw Failed(Why.NO_SPACE, "not enough space", total + MARGIN)
            src.walkTopDown().filter { it.isDirectory }.forEach { File(part, it.relativeTo(src).path).mkdirs() }
            var done = 0L; var told = 0L
            onProgress(0, total)
            val buf = ByteArray(1 shl 20)
            for (f in files) {
                val out = File(part, f.relativeTo(src).path)
                try {
                    f.inputStream().use { i -> out.outputStream().use { o ->
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            done += n
                            if (done - told >= STEP) { told = done; onProgress(done, total) }
                        }
                        o.fd.sync()   // on the drive, not in memory: the original goes when all is copied
                    } }
                } catch (e: IOException) {
                    // FAT32 holds no file of 4 GB
                    if (f.length() > FAT32_MAX) throw Failed(Why.FILE_TOO_BIG, "${f.name}: ${e.message}")
                    throw Failed(Why.COPY, "${f.name}: ${e.message}")
                }
                if (out.length() != f.length()) throw Failed(Why.COPY, "${f.name}: the copy is incomplete")
                out.setLastModified(f.lastModified())
            }
            onProgress(total, total)
        } catch (e: Throwable) {
            part.deleteRecursively()
            throw e
        }
    }
}
