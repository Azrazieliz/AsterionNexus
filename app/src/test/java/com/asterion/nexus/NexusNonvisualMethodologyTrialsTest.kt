package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNonvisualMethodologyTrialsTest {
    @Test fun missingFieldDoesNotBlockCompleteLaterField(){
        val fields=listOf("missing-controls","ready","later")
        val tried=mutableListOf<String>()
        val packet=JSONObject().put("field","ready")
        val result=NexusNonvisualMethodologyTrials.firstReady(fields){field->
            tried.add(field)
            when(field){
                "missing-controls"->NexusNonvisualMethodologyTrials.Outcome(null,false)
                "ready"->NexusNonvisualMethodologyTrials.Outcome(packet,true)
                else->error("More than one update from a single receipt")
            }
        }
        assertEquals(listOf("missing-controls","ready"),tried)
        assertSame(packet,result.evidence)
        assertTrue(result.complete)
    }

    @Test fun allMissingWaitWhileAlreadyMeasuredFieldsDoNot(){
        val fields=listOf("measured","missing")
        val result=NexusNonvisualMethodologyTrials.firstReady(fields){field->
            if(field=="missing")NexusNonvisualMethodologyTrials.Outcome(null,false)else null
        }
        assertNull(result.evidence)
        assertFalse(result.complete)
        val measured=NexusNonvisualMethodologyTrials.firstReady(fields){null}
        assertNull(measured.evidence)
        assertTrue(measured.complete)
    }
}
