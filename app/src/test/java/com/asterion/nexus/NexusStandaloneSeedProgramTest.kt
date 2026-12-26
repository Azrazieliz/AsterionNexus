package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusStandaloneSeedProgramTest{
    private val ns="example-owner"
    private val mechanism="$ns:mechanism"
    private val program="$ns:program"
    private val op="asterion.acquire.architecture"
    @Test fun independentlyOwnedProgramReferenceIsResolvedForEveryStandaloneProfile(){
        for(profile in listOf("E01","E02","E03","E04","E05")){
            val enrollment=JSONObject().put("mechanism",mechanism).put("program",program).put("source","owned-architecture-corpus").put("canonicalWrite",false)
            val data=JSONObject().put("nativeAcquisitionOperations",JSONObject().put(op,enrollment))
            val exports=JSONObject().put(op,JSONObject().put("object",mechanism))
            val closure=JSONObject().put("id",mechanism).put("type","owned:program-closure").put("payload",JSONObject().put("program",program).put("acquisitionGrantRequired",true))
            val actual=JSONObject().put("schema","asterion.native-acquisition/1").put("source","owned-architecture-corpus").put("canonicalWrite",false)
                .put("derivatives",JSONArray().put(profile))
            val body=JSONObject().put("id",program).put("type","owned:tensor-program").put("payload",actual)
            fun reopen(kind:String,id:String)=when(kind to id){"mechanisms" to mechanism->closure;"objects" to program->body;else->error("unexpected original identity")}
            assertSame(actual,NexusStandaloneSeedProgram.resolve(profile,ns,data,exports,::reopen))
            closure.getJSONObject("payload").put("program","$ns:unrelated")
            assertThrows(IllegalArgumentException::class.java){NexusStandaloneSeedProgram.resolve(profile,ns,data,exports,::reopen)}
            closure.getJSONObject("payload").put("program",program);actual.put("derivatives",JSONArray().put("E09"))
            assertThrows(IllegalArgumentException::class.java){NexusStandaloneSeedProgram.resolve(profile,ns,data,exports,::reopen)}
        }
    }
}
