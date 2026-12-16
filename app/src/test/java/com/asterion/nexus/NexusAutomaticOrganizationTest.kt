package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAutomaticOrganizationTest {
    @Test fun noLegacyOrChangedIngressCanSilentlyInheritAMoveGrant(){
        val state=mapOf("root:enabled" to true,"root:ticket" to "41ae752d-d354-433b-9252-f8c522ecd980",
            "root:source_path" to "/Incoming","root:source_id" to 9007199254740993L)
        fun allowed(saved:Map<String,*>,root:String="/Incoming")=
            NexusAutomaticOrganization.approved(saved,"root",root)
        assertTrue(allowed(state))
        assertFalse(allowed(state,"/Other"))
        assertFalse(allowed(state-"root:ticket"))
        assertFalse(allowed(state-"root:source_id"))
        assertFalse(allowed(state+("root:source_id" to 0L)))
        assertFalse(allowed(state+("root:hold" to true)))
        assertFalse(allowed(state+("root:enabled" to false)))
    }
    @Test fun aListingEditInvalidatesOffsetsButDoesNotChangeTheChosenFolder(){
        val step=NexusAutomaticOrganization.Frame("/Inbox/Series",77,12,"/Inbox/Series/A",true,56)
        step.observe(56)
        assertEquals(12,step.page)
        step.observe(57)
        assertEquals(NexusAutomaticOrganization.Frame("/Inbox/Series",77,epoch=57),step)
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
