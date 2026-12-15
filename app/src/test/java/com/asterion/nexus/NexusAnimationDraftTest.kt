package com.asterion.nexus

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationDraftTest{
    private val p=NexusCorpusProtocol
    private val entry=NexusAnimationDraft
    private val shot=E04Shot(instruction="Raise the lantern",frames=9)
    private val later=E04Shot(instruction="Look up",frames=6)
    private val take=E04Take("local",name="Light",shots=listOf(shot,later))

    @Test fun inProcessEditsCannotReplaceAnotherProjectOrReleaseProtectedFrames(){
        val edit=NexusDirectorEditMemory.Edit(take.copy(name="Changed"),p.digest(take.json()),true,1,null,null,true)
        assertTrue(edit.applies(take,p.digest(take.json()),true))
        assertFalse(edit.applies(take.copy(project="other"),p.digest(take.json()),true))
        assertFalse(edit.applies(take,p.digest(take.json()),false))
        assertFalse(edit.applies(take,null,true))
        val lock=take.copy(reviseOnly=shot.id,parent=p.digest(take.json()))
        val pointer=p.digest(lock.json())
        val target=edit.copy(take=lock,retained=false,base=pointer,target=shot.id)
        assertTrue(target.applies(lock,pointer,false))
        assertFalse(target.copy(target=null).applies(lock,pointer,false))
        assertFalse(target.copy(target=later.id).applies(lock,pointer,false))
    }

    @Test fun repeatedPlateComparisonRejectsDifferentBytesAtEachChunkBoundary(){
        val file=File.createTempFile("e04-plate-",".rgba").canonicalFile
        val data=ByteArray(131073){(it*37).toByte()}
        try{
            file.writeBytes(data)
            NexusAnimationTakes.requireSame(file,data)
            for(index in listOf(0,65535,65536,131072)){
                val changed=data.copyOf()
                changed[index]=(changed[index].toInt() xor 1).toByte()
                assertTrue(runCatching{NexusAnimationTakes.requireSame(file,changed)}.isFailure)
            }
            assertTrue(runCatching{NexusAnimationTakes.requireSame(file,data.copyOf(data.size-1))}.isFailure)
            assertTrue(runCatching{NexusAnimationTakes.requireSame(file,data.copyOf(data.size+1))}.isFailure)
        }finally{file.delete()}
    }

    @Test fun draftNeverChangesTheSelectedShotClockOrStartsAProtectedEdit(){
        val selection=NexusAnimationDraft.Selection(1,3)
        selection.check(take)
        assertTrue(selection.needsOpening(0,false))
        assertFalse(selection.needsOpening(0,true))
        assertFalse(selection.needsOpening(1,false))
        assertFalse(selection.copy(index=0).needsOpening(0,false))
        assertTrue(runCatching{selection.copy(frames=7).check(take)}.isFailure)
        assertTrue(runCatching{selection.copy(frames=0).check(take)}.isFailure)
        assertTrue(runCatching{selection.copy(index=2).check(take)}.isFailure)
        assertTrue(runCatching{selection.check(take.copy(reviseOnly=later.id,parent=p.digest("prior")))}.isFailure)
        val camera=later.camera(0,3)
        assertEquals(6,camera.getInt("duration"))
        assertEquals(3,camera.getInt("count"))
    }

    @Test fun aFinalPassCannotChangeEvenOneProjectedByteOrMoveTheSource(){
        val layout=JSONObject().put("width",1).put("height",1)
        val closure=JSONArray().put(JSONObject().put("sha256",p.digest("knowledge")))
        val plan=p.digest(take.json())
        val scope=entry.scope(p.digest("producer"),plan,layout,closure)
        val codec=NexusAnimationFrames(1,1,2,24)
        val a=byteArrayOf(1,2,3,4)
        val b=byteArrayOf(5,6,7,8)
        val appearance=p.digest("appearance")
        val file=File.createTempFile("e04-draft-",".apng").canonicalFile
        try{
            val proof=codec.write(file){it.frame(a);it.frame(b)}
            val draft=NexusAnimationDraft.Saved(plan,later.id,codec,file,p.hex(proof),appearance,scope,0,p.digest("receipt"))
            draft.verify{}
            val full=NexusAnimationFrames(1,1,15,24)
            fun guard()=NexusAnimationDraft.Guard(draft,scope,full,later.frames)
            val ok=guard().apply{accept(a);accept(b);accept(a)}
            assertEquals(2,ok.finish(appearance).getInt("frames"))
            assertTrue(runCatching{guard().apply{accept(a)}.finish(appearance)}.isFailure)
            assertTrue(runCatching{guard().apply{accept(b);accept(a)}.finish(appearance)}.isFailure)
            assertTrue(runCatching{guard().apply{accept(a);accept(b)}.finish(p.digest("other"))}.isFailure)
            assertTrue(runCatching{NexusAnimationDraft.Guard(draft,scope,full,1)}.isFailure)
            assertTrue(runCatching{NexusAnimationDraft.Guard(draft,scope,NexusAnimationFrames(1,1,2,25),2)}.isFailure)
            val changed=entry.scope(p.digest("producer"),plan,layout,JSONArray())
            assertTrue(runCatching{NexusAnimationDraft.Guard(draft,changed,full,6)}.isFailure)
            file.appendBytes(byteArrayOf(1))
            assertTrue(runCatching{draft.verify{}}.isFailure)
        }finally{file.delete()}
    }
}
