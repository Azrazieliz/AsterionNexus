package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAutomaticOrganizationTest {
    @Test fun standaloneFormatsAreConservative(){
        for(name in listOf("Book.epub","Comic.cbz","Music.FLAC","Film.mp4","Scan.pdf"))
            assertTrue(name,NexusAutomaticOrganization.standalone(name))
        for(name in listOf("model.obj","texture.png","scene.blend","asset.zip","film.srt","project.psd","application.apk","archive.rar","file.json","unknown"))
            assertFalse(name,NexusAutomaticOrganization.standalone(name))
    }

    @Test fun neverDetachEncodedLanguageOrAccessibilitySidecars(){
        val stems=NexusAutomaticOrganization.companionStems(listOf(
            "Show.en.srt","Special.E02.zh-Hant.forced.ASS","Film.mkv.pt-BR.sdh.vtt","Album.cue","Unrelated.mp4"))
        assertTrue(stems.containsAll(listOf("show","special.e02","film","album")))
        assertFalse("show2" in stems)
        assertFalse("unrelated" in stems)
    }
}
