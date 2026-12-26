package com.asterion.nexus

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorTeachingAttributionTest {
    private val source=Json.parseToJsonElement("""{"assertions":[],"content":{},"data":{"motion":{"driver":"circle","period":[2,1]}},"derivative":"K06","discovery":{},"exports":{},"mechanisms":[],"objects":[],"operations":{},"relations":[],"uncertainty":[]}""").jsonObject
    private fun tree(value:JsonObject):JsonObject{
        val rows=mutableListOf<JsonObject>()
        fun walk(v:JsonElement):Int{
            val i=rows.size;rows+=buildJsonObject{}
            val node=buildJsonObject{
                put("id",i)
                when(v){
                    is JsonObject->{put("kind","object");put("entries",buildJsonArray{
                        for((k,child) in v)add(buildJsonObject{put("key",k);put("value",walk(child))})
                    })}
                    is JsonArray->{put("kind","array");put("items",buildJsonArray{v.forEach{add(walk(it))}})}
                    JsonNull->put("kind","null")
                    is JsonPrimitive->{put("kind",if(v.isString)"string"else if(v.booleanOrNull!=null)"boolean"else if(v.longOrNull!=null)"integer"else "number");put("value",v)}
                }
            };rows[i]=node;return i
        }
        walk(value)
        return buildJsonObject{put("root",0);put("derivative",value.getValue("derivative"));put("nodes",JsonArray(rows))}
    }
    private fun pair(value:JsonObject)=buildJsonObject{put("tree",tree(value))}
    @Test fun exactDecoderTreeRetainsKnownLineage(){
        val proof=NexusCreatorTeachingAttribution.assess(source,pair(source),buildJsonObject{})
        assertTrue(proof.getBoolean("eligibleForIndependentOperationTest"))
        assertTrue(proof.getBoolean("singleDecoderAttributable"))
        val composed=buildJsonObject{put("composition",buildJsonObject{put("fragments",2)})}
        val structural=NexusCreatorTeachingAttribution.assess(source,pair(source),composed)
        assertTrue(structural.getBoolean("eligibleForIndependentOperationTest"))
        assertFalse(structural.getBoolean("singleDecoderAttributable"))
        val legacy=NexusCreatorTeachingAttribution.assess(source,pair(source),null)
        assertTrue(legacy.getBoolean("eligibleForIndependentOperationTest"));assertFalse(legacy.getBoolean("singleDecoderAttributable"))
    }
    @Test fun augmentedOrContradictedSelfOutputCannotTeachDifferentTarget(){
        val final=JsonObject(source+("data" to Json.parseToJsonElement("""{"motion":{"driver":"circle","period":[2,1],"verifiedNativeRepair":true}}""")))
        assertFalse(NexusCreatorTeachingAttribution.assess(final,pair(source),buildJsonObject{}).getBoolean("eligibleForIndependentOperationTest"))
        val contradicted=buildJsonObject{put("sourceGrounding",buildJsonObject{put("contradicted",1)})}
        assertFalse(NexusCreatorTeachingAttribution.assess(source,pair(source),contradicted).getBoolean("eligibleForIndependentOperationTest"))
    }
    @Test fun malformedSharedNodeRejectedEvenIfValueLooksEqual(){
        val exact=tree(source)
        val rows=exact.getValue("nodes").jsonArray.toMutableList()
        val root=rows[0].jsonObject
        val entries=root.getValue("entries").jsonArray.toMutableList()
        entries[1]=JsonObject(entries[1].jsonObject+("value" to entries[0].jsonObject.getValue("value")))
        rows[0]=JsonObject(root+("entries" to JsonArray(entries)))
        assertFalse(NexusCreatorTeachingAttribution.sameTree(JsonObject(exact+("nodes" to JsonArray(rows))),source))
    }
}
