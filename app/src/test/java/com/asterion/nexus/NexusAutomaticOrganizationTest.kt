package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAutomaticOrganizationTest {
    @Test fun selectedFolderNeverFollowsAReplacementOrAnotherAccount(){
        val folder=NexusOrganizationFolders.Folder("a","/Inbox",37L)
        assertTrue(folder.matches("a","/Inbox",37L))
        assertFalse(folder.matches("b","/Inbox",37L))
        assertFalse(folder.matches("a","/inbox",37L))
        assertFalse(folder.matches("a","/Inbox",38L))
        assertFalse(folder.copy(id=0L).matches("a","/Inbox",0L))
        assertFalse(folder.copy(path="/").matches("a","/",37L))
        assertFalse(folder.copy(account="").matches("","/Inbox",37L))
    }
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
    @Test fun nonLatinAndLateCompanionsRetainOnlyThisPagesCandidates(){
        val protection=NexusAutomaticOrganization.Companions(listOf("Épisode 07.mkv","Film.mp4","Song.flac","Song2.flac"))
        repeat(15000){protection.observe("Unrelated $it.srt")}
        protection.observe("Ｅ\u0301pisode ０７ [English].ass")
        protection.observe("Film_en.forced.srt")
        protection.observe("SONG - lyrics.lrc")
        assertTrue(protection.protects("Épisode 07.mkv"))
        assertTrue(protection.protects("Film.mp4"))
        assertTrue(protection.protects("Song.flac"))
        assertFalse(protection.protects("Song2.flac"))
        assertFalse(protection.protects("Unrelated 123.mp4"))
    }
}
