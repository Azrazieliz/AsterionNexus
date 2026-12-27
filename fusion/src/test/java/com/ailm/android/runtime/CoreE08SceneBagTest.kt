package com.ailm.android.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoreE08SceneBagTest {
    private fun fixture()=JSONObject("""{"learningAllowed":true,"groupCount":2,"subjects":[
        {"subjectIndex":0,"subject":"one","regions":[0,2],"embedding":[1,0]},
        {"subjectIndex":1,"subject":"two","regions":[1],"embedding":[0,1]}]}""")
    @Test fun completeExactGroupsRetainSeparateVisualObservations(){
        val bag=CoreE08SceneBag.from(fixture())!!
        assertEquals("[[1,0],[0,1]]",bag.toString())
        assertNull(CoreE08SceneBag.from(fixture().put("groupCount",3)))
        assertNull(CoreE08SceneBag.from(fixture().put("learningAllowed",false)))
        val duplicate=fixture()
        duplicate.getJSONArray("subjects").getJSONObject(1).put("regions",JSONArray(listOf(2)))
        assertNull(CoreE08SceneBag.from(duplicate))
        val missing=fixture()
        missing.getJSONArray("subjects").getJSONObject(1).put("embedding",JSONArray(listOf(0,0)))
        assertNull(CoreE08SceneBag.from(missing))
    }
}
