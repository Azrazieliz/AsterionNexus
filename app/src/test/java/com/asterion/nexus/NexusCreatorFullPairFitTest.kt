package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorFullPairFitTest {
    private fun row(name:String)=JSONObject().put("sourceSha256",name).put("pair","exact $name")
    private fun bundle(vararg rows:JSONObject)=JSONObject().put("pairs",JSONArray(rows.toList()))

    @Test fun anExactNativePairThatCannotFitCombinedCourseIsNotDiscarded(){
        val large=row("large native pair");val small=row("small")
        val combined=bundle(small)
        assertSame(large,NexusCreatorFullPair.fitCourse(combined,false,large,emptySet()){true})
        // Keep the full multi-specialty course while it contains fresh
        // native work, then the deferred individual follows on another round.
        assertSame(combined,NexusCreatorFullPair.fitCourse(combined,true,large,emptySet()){true})
        assertSame(large,NexusCreatorFullPair.fitCourse(combined,true,large,emptySet()){!it.has("pairs")})
    }

    @Test fun authoredFallbackRespectsActualAdmissionAndPriorLearning(){
        val old=row("learned");val fresh=row("new");val tooLarge=row("oversize")
        val combined=bundle(old,tooLarge,fresh)
        assertSame(fresh,NexusCreatorFullPair.fitCourse(combined,false,null,setOf("learned")){
            !it.has("pairs")&&it.optString("sourceSha256")!="oversize"
        })
        try{
            NexusCreatorFullPair.fitCourse(combined,false,null,emptySet()){false}
            fail("A course with no admissible exact pair was returned")
        }catch(_:NexusResidentBudget.MemoryPressure){}
    }
}
