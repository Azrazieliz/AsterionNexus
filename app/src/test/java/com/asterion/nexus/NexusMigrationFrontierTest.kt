package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMigrationFrontierTest {
    private val head="a".repeat(64)
    private val prior="b".repeat(64)
    private val other="c".repeat(64)
    private fun row(r:String,vararg parents:String)=JSONObject().put("revision",r).put("parents",JSONArray(parents.toList()))
    @Test fun onlyLinearSignedAncestryPermitsReuse(){
        val history=JSONObject().put("revisions",JSONArray(listOf(row(head,prior),row(prior))))
        assertTrue(NexusMigrationFrontier.ancestor(history,head,prior))
        assertFalse(NexusMigrationFrontier.ancestor(history,head,other))
        val merge=JSONObject().put("revisions",JSONArray(listOf(row(head,prior,other),row(prior))))
        assertFalse(NexusMigrationFrontier.ancestor(merge,head,prior))
    }
    @Test fun sourceAndNativeCountMustMatch(){
        val receipt=JSONObject().put("namespace","ns").put("baseline",prior).put("sourceDigest",other)
            .put("revision",prior).put("after","b.json").put("complete",true)
        val order=listOf("a.json","b.json")
        assertNull(NexusMigrationFrontier.usable(receipt,"ns",prior,other,order,1,head){true})
        assertNull(NexusMigrationFrontier.usable(receipt,"ns",prior,head,order,2,head){true})
        assertNull(NexusMigrationFrontier.usable(receipt,"ns",prior,other,order,2,head){false})
        assertNotNull(NexusMigrationFrontier.usable(receipt,"ns",prior,other,order,2,head){true})
    }
}
