package com.asterion.nexus

import org.json.JSONObject

/** Resolve the actual owned acquisition program, not the profile's pointer
 * string as if it were the program. No E09, E07, manual input or replacement
 * source is needed for an independently initialized training edition. */
internal object NexusStandaloneSeedProgram{
    fun resolve(profile:String,namespace:String,data:JSONObject,exports:JSONObject,
                record:(String,String)->JSONObject):JSONObject{
        val operation="asterion.acquire.architecture"
        val enrollment=data.getJSONObject("nativeAcquisitionOperations").getJSONObject(operation)
        val mechanismId=enrollment.getString("mechanism")
        val programId=enrollment.getString("program")
        require(mechanismId.startsWith("$namespace:")&&programId.startsWith("$namespace:")&&
            mechanismId==exports.getJSONObject(operation).getString("object"))
        require(enrollment.getString("source")=="owned-architecture-corpus"&&!enrollment.getBoolean("canonicalWrite"))
        fun read(kind:String,id:String,type:String):JSONObject{
            val row=record(kind,id)
            require(row.getString("id")==id&&row.getString("type")==type)
            return row.getJSONObject("payload")
        }
        val mechanism=read("mechanisms",mechanismId,"owned:program-closure")
        require(mechanism.getString("program")==programId&&mechanism.getBoolean("acquisitionGrantRequired"))
        val program=read("objects",programId,"owned:tensor-program")
        require(program.getString("schema")=="asterion.native-acquisition/1"&&program.getString("source")=="owned-architecture-corpus"&&
            !program.getBoolean("canonicalWrite"))
        val profiles=program.getJSONArray("derivatives")
        require(profiles.length()==1&&profiles.getString(0)==profile)
        return program
    }
}
