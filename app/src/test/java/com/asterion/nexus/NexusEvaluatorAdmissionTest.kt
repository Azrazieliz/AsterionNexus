package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusEvaluatorAdmissionTest {
    private val construction=NexusCorpusPartition.Admission("construction","lesson","train-inventory","train-snapshot","train-rev","a".repeat(64),40)
    private val development=NexusCorpusPartition.Admission("development","check","dev-inventory","dev-snapshot","dev-rev","b".repeat(64),19)
    private val sealed=NexusCorpusPartition.Admission("sealed","holdout","sealed-inventory","sealed-snapshot","sealed-rev","c".repeat(64),21)
    private val audit=NexusCorpusPartition.Stamp("evidence","relations",JSONObject(),listOf(construction,development,sealed))
    private fun actual(pin:NexusCorpusPartition.Admission)=JSONObject().put("complete",true)
        .put("inventoryId",pin.inventory).put("snapshotId",pin.snapshot).put("revision",pin.revision)
        .put("digest",pin.digest).put("count",pin.count)

    @Test fun evaluationRechecksOnlyTheOriginalMetadataAdmissionsAndDoesNotLimitTheRoster(){
        val reads=mutableListOf<Pair<String,String>>()
        NexusCorpusPartition.checkEvaluationAdmissions(audit,{}){inventory,snapshot->
            reads+=inventory to snapshot
            assertNotEquals(construction.inventory,inventory)
            actual(if(inventory==development.inventory)development else sealed)
        }
        assertEquals(listOf(development.inventory to development.snapshot,sealed.inventory to sealed.snapshot),reads)
        assertEquals(19L,development.json().getLong("count"))
        assertEquals(sealed.revision,sealed.json().getString("revision"))
    }

    @Test fun sameDigestAndCountNeverSubstituteAnotherSnapshotRevision(){
        for(changed in listOf(actual(development).put("revision","new-revision"),
            actual(development).put("snapshotId",sealed.snapshot),actual(development).put("inventoryId",sealed.inventory),
            actual(development).put("complete",false))){
            assertEquals("STALE",assertThrows(NexusCorpusProtocol.Denied::class.java){
                development.requireCurrent(changed)
            }.code)
        }
        development.requireCurrent(actual(development))
    }

    @Test fun driftAfterFirstLiveSliceStopsBeforeSecondIntentOrDispatch(){
        var intents=0
        var dispatches=0
        var commits=0
        var needsInspection=0
        var drift=false
        fun current()=NexusCorpusPartition.checkEvaluationAdmissions(audit,{}){inventory,_->
            if(inventory==sealed.inventory&&drift)throw NexusCorpusProtocol.Denied("REVOKED","Holdout disconnected")
            actual(if(inventory==development.inventory)development else sealed)
        }
        fun slice()=NexusAcquisitionReceipts.invokeCurrent(::current,{(++intents).toString()},
            dispatch={++dispatches},validate={JSONObject().put("sequence",it)},finish={_,_->current();commits++},
            uncertain={_,_->needsInspection++})
        assertEquals(1,slice().getInt("sequence"))
        drift=true
        assertEquals("REVOKED",assertThrows(NexusCorpusProtocol.Denied::class.java){slice()}.code)
        assertEquals(1,intents)
        assertEquals(1,dispatches)
        assertEquals(1,commits)
        assertEquals(0,needsInspection)
    }

    @Test fun aChangedHeldOutRevisionDuringDispatchKeepsOnlyTheUncertainIntent(){
        var drift=false
        var commits=0
        var inspections=0
        fun current()=NexusCorpusPartition.checkEvaluationAdmissions(audit,{}){inventory,_->
            when(inventory){
                development.inventory->actual(development)
                sealed.inventory->actual(sealed).also{if(drift)it.put("revision","changed-after-native-dispatch")}
                else->throw AssertionError("Unexpected source read")
            }
        }
        assertEquals("STALE",assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusAcquisitionReceipts.invokeCurrent(::current,{"pending"},dispatch={drift=true;1},
                validate={JSONObject().put("sequence",it)},finish={_,_->commits++},
                uncertain={id,_->assertEquals("pending",id);inspections++})
        }.code)
        assertEquals(0,commits)
        assertEquals(1,inspections)
    }

    @Test fun cancelledEvaluationCheckDoesNotReadAnyPopulation(){
        assertThrows(java.io.InterruptedIOException::class.java){
            NexusCorpusPartition.checkEvaluationAdmissions(audit,{throw java.io.InterruptedIOException("stopped")}){_,_->
                throw AssertionError("Cancelled check read evaluator metadata")
            }
        }
    }
}
