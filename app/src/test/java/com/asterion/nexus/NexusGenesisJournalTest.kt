package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CancellationException

/** Storage and denial regressions. Neutral bytes exercise a private
 * transaction only, never a production lowering, signature or model. */
class NexusGenesisJournalTest {
    @get:Rule val temporary=TemporaryFolder()
    private val assignment=NexusCorpusProtocol.digest("request + checkpoint + exact owner policy")
    private val chunk="abcdef".toByteArray()
    private val root get()=File(temporary.root,"journal")
    private val journal get()=NexusGenesisJournal(root)
    private var generations=0
    private fun payload(out:OutputStream):NexusGenesisJournal.Material{
        generations++
        out.write(chunk)
        return NexusGenesisJournal.Material(byteArrayOf(1),byteArrayOf(2),byteArrayOf(3),byteArrayOf(4))
    }
    private fun verify(row:NexusGenesisJournal.Ready):Boolean{
        assertArrayEquals(chunk,row.pack.readBytes())
        assertArrayEquals(byteArrayOf(1),row.material.plan)
        assertArrayEquals(byteArrayOf(2),row.material.signature)
        assertArrayEquals(byteArrayOf(3),row.material.lineage)
        assertArrayEquals(byteArrayOf(4),row.material.lineageSignature)
        return row.resumed
    }

    @Test fun aPreviouslyAvailableSourceCannotOverrideAReopenedVerificationDenial(){
        val p=NexusCorpusProtocol
        val namespace="5147efc9-3d25-479e-aab9-50b70f0933f5"
        val operator=p.digest("operator")
        val plan=p.digest("plan")
        val lineage=p.digest("lineage")
        val row=JSONObject().put("schema","asterion.initial-native-genesis-verification/1")
            .put("namespace",namespace).put("operatorSpkiPin",operator)
            .put("lineageSha256",lineage).put("planSha256",plan)
        for(flag in listOf(null,false,"true",1,JSONObject.NULL)){
            row.put("productionSourceBound",flag)
            assertThrows(IllegalArgumentException::class.java){
                NexusGenesisJobs.checkVerification(row,namespace,operator,lineage,plan)
            }
        }
        row.put("productionSourceBound",true)
        assertThrows(IllegalArgumentException::class.java){
            NexusGenesisJobs.checkVerification(row,namespace,operator,lineage,p.digest("other plan"))
        }
    }

    @Test fun processRestartReopensOnlyTheExactAssignmentAndNeverReplaysTheProducer(){
        assertFalse(journal.use(assignment,6,{},::payload,::verify))
        assertTrue(journal.use(assignment,6,{},::payload,::verify))
        assertTrue(journal.use(assignment,6,{},null,::verify))
        assertThrows(IllegalArgumentException::class.java){
            journal.use(NexusCorpusProtocol.digest("other grant"),6,{},::payload,::verify)
        }
        assertEquals(1,generations)
    }

    @Test fun preparationRequiresOneCreateAndNeverRegeneratesOnReadOrDamage(){
        assertThrows(IllegalArgumentException::class.java){journal.prepareOnce(assignment,6,{},null,::verify)}
        assertFalse(journal.prepareOnce(assignment,6,{},::payload,::verify))
        assertThrows(IllegalArgumentException::class.java){journal.prepareOnce(assignment,6,{},::payload,::verify)}
        assertTrue(journal.prepareOnce(assignment,6,{},null,::verify))
        assertThrows(IllegalArgumentException::class.java){
            journal.prepareOnce(NexusCorpusProtocol.digest("swapped owner"),6,{},null,::verify)
        }
        assertTrue(File(root,"ready/lineage.sig").delete())
        assertThrows(IllegalArgumentException::class.java){journal.prepareOnce(assignment,6,{},null,::verify)}
        assertEquals(1,generations)
    }

    @Test fun failedPreparationOrCancellationRetainsNoPackOrPlan(){
        assertThrows(SecurityException::class.java){
            journal.prepareOnce(assignment,6,{},::payload){throw SecurityException("independent readback rejected")}
        }
        assertFalse(File(root,"writing").exists())
        assertFalse(File(root,"ready").exists())
        var revoked=false
        assertThrows(CancellationException::class.java){
            journal.prepareOnce(assignment,6,{if(revoked)throw CancellationException()},::payload){
                verify(it);revoked=true
            }
        }
        assertFalse(File(root,"writing").exists())
        assertFalse(File(root,"ready").exists())
    }

    @Test fun racingWriterCannotEnterForegroundLease(){
        journal.use(assignment,6,{},{
            assertThrows(IllegalStateException::class.java){journal.use(assignment,6,{},::payload,::verify)}
            payload(it)
        },::verify)
        assertEquals(1,generations)
    }

    @Test fun crashAfterPartialOutputRequiresExplicitRecoveryNotCreation(){
        assertThrows(IOException::class.java){
            journal.use(assignment,6,{},{ it.write(chunk,0,3);throw IOException("interrupted") },::verify)
        }
        assertFalse(File(root,"ready").exists())
        assertThrows(IllegalArgumentException::class.java){journal.use(assignment,6,{},null,::verify)}
        assertTrue(journal.use(assignment,6,{},::payload,::verify))
        assertEquals(1,generations)
    }

    @Test fun failedOrCancelledVerificationNeverPublishesThePrivateDirectory(){
        assertThrows(SecurityException::class.java){
            journal.use(assignment,6,{},::payload){ throw SecurityException("independent read failed") }
        }
        assertFalse(File(root,"ready").exists())
        var stopped=false
        assertThrows(CancellationException::class.java){
            journal.use(assignment,6,{if(stopped)throw CancellationException()},::payload){ verify(it);stopped=true }
        }
        assertFalse(File(root,"ready").exists())
        assertTrue(journal.use(assignment,6,{},::payload,::verify))
    }

    @Test fun staleOutputOrSizeLimitCannotCauseSilentRegeneration(){
        assertThrows(IllegalArgumentException::class.java){journal.use(assignment,5,{},::payload,::verify)}
        assertFalse(File(root,"ready").exists())
        journal.use(assignment,6,{},::payload,::verify)
        val count=generations
        assertTrue(File(root,"ready/plan.sig").delete())
        assertThrows(IllegalArgumentException::class.java){journal.use(assignment,6,{},::payload,::verify)}
        assertEquals(count,generations)
    }

    @Test fun cleanupNeverFollowsASubstitutedPath(){
        assertThrows(IOException::class.java){
            journal.use(assignment,6,{},{throw IOException("interrupted")},::verify)
        }
        val unrelated=temporary.newFile("unrelated")
        unrelated.writeText("retain")
        val link=File(root,"writing/chunks")
        assertTrue(link.delete())
        Files.createSymbolicLink(link.toPath(),unrelated.toPath())
        assertThrows(IllegalArgumentException::class.java){journal.use(assignment,6,{},::payload,::verify)}
        assertEquals("retain",unrelated.readText())
        assertEquals(0,generations)
    }

    @Test fun typedChunkPlanRejectsReplacedOrUnselectedBytes(){
        fun chunk(offset:Int,value:String)=JSONObject().put("offset",offset).put("length",value.length)
            .put("expectedSha256",NexusCorpusProtocol.digest(value))
        val first=chunk(0,"abc")
        val last=chunk(3,"def")
        val chunks=JSONArray().put(first).put(last)
        val pack=temporary.newFile("chunks")
        pack.writeBytes(chunk)
        NexusGenesisJobs.verifyPack(pack,6,chunks){}
        pack.writeText("abcdeg")
        assertThrows(IllegalArgumentException::class.java){NexusGenesisJobs.verifyPack(pack,6,chunks){}}
        pack.writeBytes(chunk)
        last.put("offset",2)
        assertThrows(IllegalArgumentException::class.java){NexusGenesisJobs.verifyPack(pack,6,chunks){}}
        last.put("offset",3)
        assertThrows(IllegalArgumentException::class.java){NexusGenesisJobs.verifyPack(pack,6,JSONArray().put(first)){}}
        assertThrows(CancellationException::class.java){NexusGenesisJobs.verifyPack(pack,6,chunks){throw CancellationException()}}
    }

    @Test fun pairedTemporaryStreamIsUnlinkedBeforeWritingAndRehashedAsNativeBytes(){
        val directory=temporary.newFolder("paired").canonicalFile
        val row=JSONObject().put("kind",6).put("offset",0).put("length",6)
            .put("expectedSha256",NexusCorpusProtocol.digest("abcdef"))
            .put("expectedDigest","84fac84229bc58c73a8ef96946f43ca12284e1adc943de50e069a196484a9b86")
        fun verify(bytes:ByteArray,span:JSONObject)=NexusGenesisSound.disposable(directory,7,{}){out,input->
            assertEquals(0,directory.list()!!.size)
            out.write(bytes)
            NexusGenesisJobs.verifyStream(input,6,JSONArray().put(span),true){}
        }
        verify(chunk,row)
        for(bytes in listOf(chunk.copyOf(5),chunk+0.toByte(),"abcdeg".toByteArray()))
            assertThrows(IllegalArgumentException::class.java){verify(bytes,row)}
        for(field in listOf("expectedDigest","expectedSha256","kind","offset"))
            assertThrows(IllegalArgumentException::class.java){verify(chunk,NexusCorpusProtocol.copy(row).put(field,"0"))}
        assertEquals(0,directory.list()!!.size)
    }

    @Test fun abortedPairNeverLeavesAnUnsignedPackOrTouchesExistingJobs(){
        val directory=temporary.newFolder("paired").canonicalFile
        val original=File(directory,"request.json").apply{writeText("preserve")}
        assertThrows(IllegalArgumentException::class.java){
            NexusGenesisSound.disposable(directory,5,{}){out,_->out.write(chunk)}
        }
        assertThrows(IOException::class.java){
            NexusGenesisSound.disposable(directory,6,{}){out,_->out.write(chunk);throw IOException("native refusal")}
        }
        var stopped=false
        assertThrows(CancellationException::class.java){
            NexusGenesisSound.disposable(directory,6,{if(stopped)throw CancellationException()}){out,_->
                out.write(chunk);stopped=true
            }
        }
        assertEquals(listOf("request.json"),directory.list()!!.toList())
        assertEquals("preserve",original.readText())
    }

    @Test fun stageCursorIsNotTheDistinctRoleCountOrTheComponentCadence(){
        val stages=JSONArray()
        val descriptors=JSONArray()
        for(name in listOf("role-A","role-B","role-A")){
            stages.put(JSONObject().put("corpus",name))
            descriptors.put(JSONObject().put("component",name))
        }
        val origin=JSONObject().put("author","asterion-developed").put("purpose","initial-owned-acquisition")
            .put("approvalBinding",assignment).put("ownedArchitecture",JSONObject()).put("parameterNames",JSONObject())
            .put("acquisitionComponents",descriptors)
        val selection=JSONObject().put("schema","asterion.initial-native-acquisition/2").put("job","neutral").put("profile","E07")
            .put("proposal",JSONObject().put("architecture",JSONObject().put("source",origin))
                .put("acquisition",JSONObject().put("steps",73).put("stages",stages)))
        // This is a locator test, not authority to run an absent native graph.
        assertEquals(73,NexusGenesisInput.terminal(selection,"neutral","E07"))
        descriptors.getJSONObject(2).put("component","role-B")
        assertThrows(IllegalArgumentException::class.java){NexusGenesisInput.terminal(selection,"neutral","E07")}
    }

    @Test fun componentProgressCannotMasqueradeAsAFullCurriculum(){
        val origin=JSONObject().put("author","asterion-developed").put("purpose","component-acquisition")
        val request=JSONObject().put("schema","asterion.initial-native-acquisition/2").put("job","neutral").put("profile","E07")
            .put("proposal",JSONObject().put("architecture",JSONObject().put("source",origin)))
        assertNull(NexusGenesisInput.terminal(request,"neutral","E07"))
        origin.put("purpose","initial-owned-acquisition")
        assertTrue(runCatching{NexusGenesisInput.terminal(request,"neutral","E07")}.isFailure)
        assertNull(NexusGenesisInput.terminal(request,"neutral","E09"))
        assertNull(NexusGenesisInput.terminal(request,"other","E07"))
        request.put("schema","asterion.initial-native-acquisition/1")
        assertNull(NexusGenesisInput.terminal(request,"neutral","E07"))
    }
}
