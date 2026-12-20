package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSearchSelectionTest {
    private val seconds=1_800_000_000L
    private fun current()=JSONObject().put("path","/a").put("size",12L).put("fs_id",73L)
        .put("server_mtime",seconds).put("isdir",0)

    @Test fun fileActionsDoNotAcceptFoldersOrDepartedRows(){
        val item=NexusSearchSelection.Row("mine","/s/A.epub","/s","A.epub","application/epub+zip",
            12L,false,"73",seconds*1000L,"ab".repeat(16))
        val folder=item.copy(directory=true)
        val actions=NexusSearchSelection.Action.FILE_ACTIONS
        assertTrue(actions.accepts(item,setOf(item)))
        assertFalse(actions.accepts(item,emptySet()))
        assertFalse(actions.accepts(folder,setOf(folder)))
        assertTrue(NexusSearchSelection.Action.OPEN.accepts(folder,setOf(folder)))
    }

    @Test fun fileActionsCannotFollowSamePathIntoAnotherAccountOrRevision(){
        val selected=NexusSearchSelection.Row("mine","/s/A.epub","/s","A.epub","application/epub+zip",
            12L,false,"73",seconds*1000L,"ab".repeat(16))
        val replacements=setOf(selected.copy(scope="other"),selected.copy(objectId="74"),
            selected.copy(modified=selected.modified+1),selected.copy(checksum="cd".repeat(16)),
            selected.copy(bytes=13L),selected.copy(mime="application/zip"),selected.copy(parent="/"))
        assertFalse(NexusSearchSelection.Action.FILE_ACTIONS.accepts(selected,replacements))
        assertFalse(NexusSearchSelection.Action.OPEN.accepts(selected,replacements))
    }

    @Test fun completeSelectionDoesNotProbe(){
        val pin=NexusSearchSelection.pin("/a",12L,"73",seconds*1000L){error("unexpected lookup")}
        assertEquals(73L,pin.objectId)
        assertEquals(seconds*1000L,pin.modified)
    }
    @Test fun catalogueChecksumIsPreservedBeforeViewerAndAcrossPageBoundaries(){
        val hash="ab".repeat(16)
        val complete=NexusSearchSelection.pin("/a",12L,"73",seconds,hash.uppercase()){error("unexpected lookup")}
        assertEquals(hash,complete.md5)
        val row=current().put("md5",hash)
        val partial=NexusSearchSelection.pin("/a",12L,"73",0L,hash){row}
        assertEquals(complete.suffix(),partial.suffix())
        val rows=org.json.JSONArray().put(row)
        val before=NexusCloudPlaybackCursor.providerFingerprint("/",rows)
        val legacy=NexusCloudPlaybackCursor.providerFingerprint("/",rows,false)
        row.put("md5","ab".repeat(15)+"ff")
        assertNotEquals(before,NexusCloudPlaybackCursor.providerFingerprint("/",rows))
        assertEquals(legacy,NexusCloudPlaybackCursor.providerFingerprint("/",rows,false))
        assertTrue(runCatching{complete.requireDetails(row)}.isFailure)
        assertTrue(runCatching{NexusSearchSelection.pin("/a",12L,"73",0L,hash){row}}.isFailure)
        assertTrue(runCatching{NexusSearchSelection.pin("/a",12L,"73",0L,hash){current()}}.isFailure)
    }
    @Test fun quotedRemoteIdsAndObservedChecksumSurviveThePartialLookup(){
        val id=9_007_199_254_740_993L
        val row=current().put("fs_id",id.toString()).put("server_mtime",seconds.toString())
            .put("md5","AB".repeat(16))
        val byId=NexusSearchSelection.pin("/a",12L,id.toString(),0L){row}
        val byTime=NexusSearchSelection.pin("/a",12L,"",seconds){row}
        assertEquals(id,byId.objectId)
        assertEquals("ab".repeat(16),byId.md5)
        assertEquals(byId.suffix(),byTime.suffix())
        assertTrue(runCatching{NexusSearchSelection.pin("/a",12L,(id-1L).toString(),0L){row}}.isFailure)
        for(invalid in listOf("9007199254740993.0","9e3","9223372036854775808",id.toDouble())){
            assertTrue(runCatching{NexusSearchSelection.pin("/a",12L,"",seconds){current().put("fs_id",invalid)}}.isFailure)
        }
        assertTrue(runCatching{NexusSearchSelection.pin("/a",12L,"73",0L){
            current().put("server_mtime",Long.MAX_VALUE.toString())
        }}.isFailure)
    }
    @Test fun partialObservationCanOnlyGainMatchingEvidence(){
        val byId=NexusSearchSelection.pin("/a",12L,"73",0L){current()}
        val byTime=NexusSearchSelection.pin("/a",12L,"0",seconds){current()}
        assertEquals(byId.suffix(),byTime.suffix())
        for(row in listOf(current().put("fs_id",74),current().put("size",14),current().put("path","/b"),
            current().put("isdir",1),current().put("server_mtime",0))){
            assertTrue(runCatching{NexusSearchSelection.pin("/a",12L,"73",0L){row}}.isFailure)
        }
        assertTrue(runCatching{NexusSearchSelection.pin("/a",12L,"",seconds+1L){current()}}.isFailure)
        assertTrue(runCatching{NexusSearchSelection.pin("/a",12L,"",0L){current()}}.isFailure)
    }
}
