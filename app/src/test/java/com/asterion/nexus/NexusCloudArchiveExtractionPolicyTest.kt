package com.asterion.nexus

import com.azrael.pixivdumpsync.NduCloudQueue
import org.junit.Assert.*
import org.junit.Test

class NexusCloudArchiveExtractionPolicyTest {
    @Test fun folderIdentityIsPartOfEveryExplicitReservation(){
        val d=NexusCloudArchiveExtraction.Destination("browser","upload","Account")
        val sha="a".repeat(64)
        val folder=NexusCloudArchiveExtraction.Folder("/Books",101)
        val id=NexusCloudArchiveExtraction.bindingId(sha,"source",d,folder,"Pages")
        assertNotEquals(id,NexusCloudArchiveExtraction.bindingId(sha,"source",d,folder.copy(id=102),"Pages"))
        assertNotEquals(id,NexusCloudArchiveExtraction.bindingId(sha,"source",d.copy(upload="other"),folder,"Pages"))
        val legacy=NduCloudQueue.publicationObligation("page.png","/Books/Pages",null)
        assertEquals(NexusOriginalStore.sourceKey("page.png\n/Books/Pages"),legacy)
        val pinned=NduCloudQueue.publicationObligation("page.png","/Books/Pages",201)
        assertNotEquals(legacy,pinned)
        assertNotEquals(pinned,NduCloudQueue.publicationObligation("page.png","/Books/Pages",202))
        assertNotEquals(NexusCloudPublication.pinnedStageName(201,sha,"page.png"),
            NexusCloudPublication.pinnedStageName(202,sha,"page.png"))
    }
    @Test fun selectedMemberCannotReuseTheWholeArchiveOrAnotherMembersPublication(){
        val d=NexusCloudArchiveExtraction.Destination("browser","upload","Account")
        val dst=NexusCloudArchiveExtraction.Folder("/Books",101)
        val sha="a".repeat(64)
        val selected=NexusArchiveSession.Member("Story/Pages/a.png",42L,71L,Any())
        val sibling=NexusArchiveSession.Member("Story/Pages/b.png",42L,71L,Any())
        val plan=NexusArchiveSession.Plan("ZIP",listOf(selected,sibling),
            listOf("Story/Pages","Unrelated empty","Story"),84L)
        val pin=NexusArchiveFolderExtraction.MemberPin("ZIP",selected.originalPath,42L,71L)
        val partial=NexusCloudArchiveExtraction.scopedPlan(plan,pin)
        assertSame(selected,partial.files.single())
        assertEquals(listOf("Story","Story/Pages"),partial.directories)
        val full=NexusCloudArchiveExtraction.scopedPlan(plan,null)
        assertEquals(listOf(selected,sibling),full.files)
        assertTrue("Unrelated empty" in full.directories)
        val partialId=NexusCloudArchiveExtraction.bindingId(sha,"source",d,dst,"Pages",pin)
        assertNotEquals(partialId,NexusCloudArchiveExtraction.bindingId(sha,"source",d,dst,"Pages"))
        assertNotEquals(partialId,NexusCloudArchiveExtraction.bindingId(sha,"source",d,dst,"Pages",pin.copy(path=sibling.originalPath)))
        assertNotEquals(partialId,NexusCloudArchiveExtraction.bindingId(sha,"source",d,dst,"Pages",pin.copy(crc=72L)))
        assertTrue(runCatching{NexusCloudArchiveExtraction.scopedPlan(plan,pin.copy(bytes=41L))}.isFailure)
        assertTrue(runCatching{NexusCloudArchiveExtraction.scopedPlan(plan,pin.copy(format="RAR"))}.isFailure)
    }
    @Test fun disjointSelectedMembersRetainOnlyTheirOwnAncestorsAndStableScope(){
        val d=NexusCloudArchiveExtraction.Destination("browser","upload","Account")
        val dst=NexusCloudArchiveExtraction.Folder("/Books",101)
        val sha="a".repeat(64)
        val one=NexusArchiveSession.Member("Story/A/a.png",42L,71L,Any())
        val two=NexusArchiveSession.Member("Story/B/b.png",43L,72L,Any())
        val other=NexusArchiveSession.Member("Elsewhere/c.png",44L,73L,Any())
        val plan=NexusArchiveSession.Plan("ZIP",listOf(one,two,other),
            listOf("Story/A","Story/B","Story","Elsewhere","Empty"),129L)
        val first=NexusArchiveFolderExtraction.MemberPin("ZIP",one.originalPath,one.length,one.crc)
        val second=NexusArchiveFolderExtraction.MemberPin("ZIP",two.originalPath,two.length,two.crc)
        val selected=NexusCloudArchiveExtraction.scopedSelection(plan,listOf(second,first))
        assertEquals(listOf(one,two),selected.files)
        assertEquals(listOf("Story","Story/A","Story/B"),selected.directories)
        val id=NexusCloudArchiveExtraction.selectedBindingId(sha,"source",d,dst,"Pages",listOf(first,second))
        assertEquals(id,NexusCloudArchiveExtraction.selectedBindingId(sha,"source",d,dst,"Pages",listOf(second,first)))
        assertNotEquals(id,NexusCloudArchiveExtraction.bindingId(sha,"source",d,dst,"Pages"))
        assertEquals(NexusCloudArchiveExtraction.bindingId(sha,"source",d,dst,"Pages",first),
            NexusCloudArchiveExtraction.selectedBindingId(sha,"source",d,dst,"Pages",listOf(first)))
        assertTrue(runCatching{NexusCloudArchiveExtraction.scopedSelection(plan,listOf(first,second.copy(bytes=0L)))}.isFailure)
        assertTrue(runCatching{NexusCloudArchiveExtraction.scopedSelection(plan,listOf(first,first))}.isFailure)
    }
    @Test fun exactPathSpellingAndTraversal(){
        assertEquals("/Books/日本語/Pages",NexusCloudArchiveExtraction.childPath("/Books/日本語","Pages"))
        assertEquals("/Archives",NexusCloudArchiveExtraction.childPath("/","Archives"))
        for(name in listOf("..","a/b","a\\b","name ","name.")){
            assertTrue(runCatching{NexusCloudArchiveExtraction.childPath("/Books",name)}.isFailure)
        }
    }
}
