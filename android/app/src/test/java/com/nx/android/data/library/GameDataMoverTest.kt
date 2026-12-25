package com.nx.android.data.library

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GameDataMoverTest {
    @get:Rule val tmp = TemporaryFolder()
    private val romfs by lazy { File(tmp.root, "work/x_build/extract/v1/RomFS") }
    private val drive by lazy { tmp.newFolder("drive") }

    private fun game() {
        for ((n, s) in listOf("c3/objects.pak" to 9_000_000, "engine/config/nx.cfg" to 10, "patch/patch4.pak" to 0)) {
            val f = File(romfs, n); f.parentFile!!.mkdirs(); f.writeBytes(ByteArray(s) { (it % 251).toByte() }); f.setLastModified(1_600_000_000_000)
        }
    }
    private fun whole() {
        val f = File(romfs, "c3/objects.pak")
        assertEquals(9_000_000, f.length()); assertEquals(1_600_000_000_000, f.lastModified()); assertEquals((250).toByte(), f.readBytes()[250])
        assertTrue(File(romfs, "patch/patch4.pak").isFile)
    }

    @Test fun outAndBack() {
        game(); File(drive, "holiday.jpg").writeText("mine")
        var last = 0L to 0L
        GameDataMover.moveOut(romfs, drive) { d, t -> last = d to t }
        assertEquals(9_000_010L to 9_000_010L, last)
        assertEquals(File(drive, GameDataMover.FOLDER), GameDataMover.movedTo(romfs))
        whole()
        assertEquals(listOf("RomFS"), romfs.parentFile!!.list()!!.toList())   // no copy left behind
        // a launch-time change goes through the link
        File(romfs, "c3/new.pak").writeText("x"); assertTrue(File(drive, "${GameDataMover.FOLDER}/c3/new.pak").isFile)
        // the same place again: nothing to do
        GameDataMover.moveOut(romfs, drive) { _, _ -> fail() }
        // another drive: the first one is emptied of ours only
        val second = tmp.newFolder("second")
        GameDataMover.moveOut(romfs, second) { _, _ -> }
        whole(); assertEquals(listOf("holiday.jpg"), drive.list()!!.toList())
        GameDataMover.moveBack(romfs) { _, _ -> }
        assertNull(GameDataMover.movedTo(romfs)); whole(); assertEquals(0, second.list()!!.size)
    }

    @Test fun someoneElsesFolderIsLeftAlone() {
        game(); File(drive, "${GameDataMover.FOLDER}/notes.txt").apply { parentFile!!.mkdirs(); writeText("mine") }
        try { GameDataMover.moveOut(romfs, drive) { _, _ -> }; fail() } catch (e: GameDataMover.Failed) { assertEquals(GameDataMover.Why.NOT_OURS, e.why) }
        assertNull(GameDataMover.movedTo(romfs)); whole(); assertTrue(File(drive, "${GameDataMover.FOLDER}/notes.txt").isFile)
    }

    @Test fun aFailedCopyChangesNothing() {
        game()
        try { GameDataMover.moveOut(romfs, drive) { d, _ -> if (d > 0) throw java.io.IOException("unplugged") }; fail() } catch (e: java.io.IOException) {}
        assertNull(GameDataMover.movedTo(romfs)); whole(); assertEquals(0, drive.list()!!.size)
    }

    @Test fun theDriveIsOut() {
        game(); GameDataMover.moveOut(romfs, drive) { _, _ -> }
        val away = File(tmp.root, "away"); drive.renameTo(away)
        assertFalse(romfs.isDirectory); assertNotNull(GameDataMover.movedTo(romfs))
        try { GameDataMover.moveBack(romfs) { _, _ -> }; fail() } catch (e: GameDataMover.Failed) { assertEquals(GameDataMover.Why.MISSING, e.why) }
        away.renameTo(drive); whole()
    }

    @Test fun aMoveCutShortIsPutRight() {
        game(); romfs.renameTo(File(romfs.path + ".old"))
        GameDataMover.recover(romfs); whole()
    }
}
