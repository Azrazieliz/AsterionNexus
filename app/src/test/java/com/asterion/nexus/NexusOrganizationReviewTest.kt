package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusOrganizationReviewTest {
    private val path="/Inbox/Épisode.mp4"
    private val md5="ab".repeat(16)
    private val suffix="824~9007199254740993~1766010000000~"+md5
    private fun observation()=JSONObject().put("path",path).put("isdir",0)
        .put("size","824").put("server_mtime","1766010000")
        .put("fs_id","9007199254740993").put("md5",md5.uppercase())

    @Test fun observationsDoNotRoundProviderNumbersOrAcceptMalformedDigests(){
        val point=checkNotNull(NexusOrganizationReview.observed(observation()))
        assertEquals(suffix,point.suffix())
        assertNull(NexusOrganizationReview.observed(observation().put("md5",JSONObject.NULL))!!.md5)
        for((key,value) in listOf("fs_id" to "9007199254740993.0","server_mtime" to Long.MAX_VALUE,
            "server_mtime" to 0,"size" to "9223372036854775808","isdir" to 1,
            "md5" to "bad","path" to "/a/../b","path" to "/a//b")){
            assertNull(key,NexusOrganizationReview.observed(observation().put(key,value)))
        }
        assertTrue(runCatching{point.requireDetails(observation().put("fs_id","9007199254740992"))}.isFailure)
        assertTrue(runCatching{point.requireDetails(observation().put("server_mtime","1766010001"))}.isFailure)
        assertTrue(runCatching{point.requireDetails(observation().put("md5","cd".repeat(16)))}.isFailure)
    }
    @Test fun legacyNoticesCannotManufactureASelectedVersion(){
        fun row(value:String?)=NexusRegistry.OrganizationReview("a".repeat(36),path,9007199254740993L,
            824L,"No established destination","",100,value)
        assertNull(row(null).selected())
        assertEquals(md5,row(suffix).selected()!!.md5)
        for(bad in listOf("", "824", "0"+suffix, suffix.replace("824~","825~"),suffix.replace("993~","992~")))
            assertTrue(runCatching{row(bad).selected()}.isFailure)
    }
    @Test fun delayedReceiptsBindOnlyTheirOwnObservation(){
        val id="b".repeat(36)
        val old=JSONObject().put("version",1).put("id",id).put("account","a".repeat(36))
            .put("fs_id","9007199254740993").put("source",path).put("target","/Videos/Épisode.mp4")
            .put("bytes",824).put("md5",md5).put("updated",11).put("state","REQUESTED")
        fun read(row:JSONObject)=NexusCloudOperations.decodeReceipt(row.toString().toByteArray(),id)
        assertNull(read(old).sourceRevision)
        val exact=old.put("source_revision",suffix).put("source_parent_id","9007199254740993")
            .put("target_parent_id","9007199254740992")
        assertEquals(suffix,read(exact).sourceRevision)
        assertEquals(9007199254740993L,read(exact).sourceParentId!!)
        assertTrue(runCatching{read(JSONObject(exact.toString()).apply{remove("target_parent_id")})}.isFailure)
        for((key,value) in listOf("bytes" to "824.0", "bytes" to 825,"fs_id" to "9007199254740992",
            "md5" to "cd".repeat(16),"source_revision" to "0824"+suffix.drop(3),
            "source_revision" to "824","updated" to "18446744073709551615",
            "target_parent_id" to "9007199254740993", "target_parent_id" to 0, "source_parent_id" to 12.5)){
            assertTrue(key,runCatching{read(JSONObject(exact.toString()).put(key,value))}.isFailure)
        }
    }
}
