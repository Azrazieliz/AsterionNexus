package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtistInfluencesPersistenceTest {
    private val first="a".repeat(64)
    private val second="b".repeat(64)
    private val third="c".repeat(64)
    @Test fun oldOrdinaryDirectionKeepsExactWireAndRemovalKey(){
        val old=NexusSoundDirectionStore.Direction("Old","Original direction","Lead",false,"4","120","4","1","seed",first,false,false)
        val wire=old.wire()
        assertFalse(wire.has("additionalArtistShas"))
        assertEquals(NexusCorpusProtocol.digest(wire),NexusCorpusProtocol.digest(NexusSoundDirectionStore.from(JSONObject(wire.toString())).wire()))
    }
    @Test fun independentInfluenceRosterPersistsInSongAndDirection(){
        val direction=NexusSoundDirectionStore.Direction("New","New original","Texture",false,"4","120","4","1","seed",first,false,false,
            additionalArtistShas=listOf(second,third))
        assertEquals(listOf(second,third),NexusSoundDirectionStore.from(JSONObject(direction.wire().toString())).additionalArtistShas)
        val plan=NexusOriginalEnsemble.Plan("A new song",listOf("Acoustic support"),120,4,8,"seed",first,
            lyrics="An original short line",additionalArtistShas=listOf(second,third))
        val decoded=NexusOriginalEnsemble.Plan.read(JSONObject(plan.wire().toString()))
        assertEquals(plan.additionalArtistShas,decoded.additionalArtistShas)
        assertEquals(NexusCorpusProtocol.digest(plan.wire()),NexusCorpusProtocol.digest(decoded.wire()))
    }
    @Test fun duplicatePrimaryOrRepeatedInfluenceCannotSilentlyEnterProduction(){
        assertThrows(IllegalArgumentException::class.java){
            NexusSoundDirectionStore.Direction("Bad","New original","Texture",false,"4","120","4","1","seed",first,false,false,
                additionalArtistShas=listOf(first))
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusOriginalEnsemble.Plan("A new song",listOf("Acoustic support"),120,4,8,"seed",first,
                lyrics="An original short line",additionalArtistShas=listOf(second,second))
        }
    }
}
