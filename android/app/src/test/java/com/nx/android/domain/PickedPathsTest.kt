package com.nx.android.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PickedPathsTest {
    private val home = "/storage/emulated/0"
    private fun ext(id: String, vol: Map<String, String> = emptyMap()) = PickedPaths.candidates(PickedPaths.EXTERNAL_STORAGE, id, home, vol)

    @Test fun internalStorage() {
        assertEquals(listOf("$home/Games/a b.nsp"), ext("primary:Games/a b.nsp"))
        assertEquals(listOf("$home/Documents/prod.keys"), ext("home:prod.keys"))
    }

    @Test fun removableVolumes() {
        assertEquals(listOf("/storage/1A2B-3C4D/g.nsz", "/mnt/media_rw/1A2B-3C4D/g.nsz"), ext("1A2B-3C4D:g.nsz"))
        assertEquals("/mnt/media_rw/usb/g.nsz", ext("1A2B-3C4D:g.nsz", mapOf("1a2b-3c4d" to "/mnt/media_rw/usb")).first())
    }

    @Test fun colonsInNamesStay() = assertEquals(listOf("$home/a:b.nsp"), ext("primary:a:b.nsp"))

    @Test fun nothingToProposeForRootsTraversalOrOtherProviders() {
        assertEquals(emptyList<String>(), ext("primary:"))
        assertEquals(emptyList<String>(), ext("primary:../../data/x"))
        assertEquals(emptyList<String>(), PickedPaths.candidates("com.google.android.apps.docs.storage", "doc=1", home))
        assertEquals(emptyList<String>(), PickedPaths.candidates(PickedPaths.DOWNLOADS, "msf:42", home))
    }

    @Test fun aFolderMayBeADrivesRoot() =
        assertEquals(listOf("/storage/1A2B-3C4D", "/mnt/media_rw/1A2B-3C4D"),
            PickedPaths.candidates(PickedPaths.EXTERNAL_STORAGE, "1A2B-3C4D:", home, allowRoot = true))

    @Test fun rawDownloads() =
        assertEquals(listOf("$home/Download/g.nsp"), PickedPaths.candidates(PickedPaths.DOWNLOADS, "raw:$home/Download/g.nsp", home))

    @Test fun descriptorLinks() {
        assertEquals("$home/Download/g.nsp", PickedPaths.fromLink("/mnt/user/0/emulated/0/Download/g.nsp").first())
        assertEquals(listOf("/mnt/media_rw/AB/g.nsp"), PickedPaths.fromLink("/mnt/media_rw/AB/g.nsp"))
        assertEquals(emptyList<String>(), PickedPaths.fromLink("pipe:[123]"))
        assertEquals(emptyList<String>(), PickedPaths.fromLink("/data/x (deleted)"))
    }

    @Test fun namesAreNeverPaths() {
        assertEquals("evil.nsp", PickedPaths.safeName("../../evil.nsp"))
        assertEquals("picked.bin", PickedPaths.safeName(".."))
        assertEquals("picked.bin", PickedPaths.safeName(null))
    }

    @Test fun theBaseGameIsChosenWhateverTheOrder() {
        val base = "Crysis 3 Remastered [0100CD3010AE2000][v0].nsp" to 9L
        val update = "Crysis 3 Remastered [0100CD3010AE2800][v262144].nsp" to 99L
        assertEquals(1, PickedPaths.baseOf(listOf(update, base)))
        assertEquals(0, PickedPaths.baseOf(listOf(base, update)))
        assertEquals(-1, PickedPaths.baseOf(listOf(update)))
        assertEquals(1, PickedPaths.baseOf(listOf("patch.nsp" to 1L, "game.nsp" to 5L)))
        assertNull(PickedPaths.titleId("game.nsp"))
    }
}
