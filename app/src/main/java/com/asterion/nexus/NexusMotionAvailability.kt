package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject

/** Reopen the exact signed K06, never construct a new file to fill in listing
 * metadata. An exported operation, driver count or timing-only narrative does
 * not establish an executable trajectory in E04's receiver coordinate system. */
internal object NexusMotionAvailability {
    private val fields=listOf("motionCapabilitiesInspected","signedRigMotion","motionCapabilityVersion","motionDriverCount","responsiveMotion","temporalMotion",
        "visual","motionPhaseIntent","motionPhaseSourceRoot","observedPeriodicRigCycle","observedFiniteRigMotion")

    fun current(row:JSONObject):Boolean=row.optBoolean("motionCapabilitiesInspected")&&row.optInt("motionCapabilityVersion")==2&&
        row.optString("motionCapabilitiesManifest").let{it.isNotBlank()&&it==row.optString("manifestChunk")}

    internal fun classify(exports:JSONObject,drivers:JSONObject,attached:JSONObject?,study:JSONObject?,phase:JSONObject?):JSONObject{
        val responsive=exports.has("motion.respond")&&NexusResponsiveMotion.hasResponsive(drivers)
        val temporal=exports.has("motion.sample-timeline")&&NexusResponsiveMotion.hasTemporal(drivers)||
            exports.has("motion.sample-authored-timeline")&&attached?.let(NexusResponsiveMotion::hasTemporal)==true
        val visual=exports.has("motion.condition")&&exports.has("motion.apply")&&study?.optString("schema") in
            setOf("asterion.visual-transfer/1","asterion.motion-phase/1",NexusOriginalMotionRasters.TRANSPORT)
        val root=phase?.optString("sourceRoot").orEmpty()
        val timing=NexusMotionPhaseCooperation.validated(phase,root)
        return JSONObject().put("motionCapabilitiesInspected",true).put("motionCapabilityVersion",2).put("motionDriverCount",drivers.length()+(attached?.length()?:0))
            .put("responsiveMotion",responsive).put("temporalMotion",temporal).put("visual",visual)
            .put("motionPhaseIntent",timing).apply{if(timing)put("motionPhaseSourceRoot",root)}
    }

    internal fun fromNative(native:NativePackage,namespace:String,revision:String,manifest:String):JSONObject{
        fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
            .put("namespace",namespace).put("revision",revision)
        val metadata=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",manifest).toString()))
        require(metadata.getBoolean("complete")&&metadata.getString("profile")=="K06"&&
            metadata.getString("namespace")==namespace&&metadata.getString("revision")==revision&&metadata.getString("manifestChunk")==manifest)
        val exports=metadata.getJSONObject("exports")
        val id=exports.getJSONObject("asterion.profile").getString("object")
        fun member(pointer:String):JSONObject?{
            val response=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                .put("pointer",pointer).put("limit",1).toString()))
            val rows=response.getJSONArray("records")
            require(response.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==id)
            val row=rows.getJSONObject(0)
            return if(row.getBoolean("present")&&!row.isNull("value"))row.getJSONObject("value") else null
        }
        val drivers=member("/payload/data/motion/drivers")?:JSONObject()
        val attached=if(exports.has("motion.sample-authored-timeline"))member("/payload/data/motion/authoredFiniteConstruction/drivers")else null
        // The entire study can be large. Only inspect the exact small schema
        // member; the actual signed visual law is reopened during production.
        val study=if(exports.has("motion.condition")&&exports.has("motion.apply")){
            val response=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                .put("pointer","/payload/data/visualStudy/schema").put("limit",1).toString()))
            val rows=response.getJSONArray("records")
            require(response.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==id)
            if(rows.getJSONObject(0).getBoolean("present"))JSONObject().put("schema",rows.getJSONObject(0).getString("value"))else null
        }else null
        val periodic=NexusSignedRigMotion.periodicLaw(native,namespace,revision,exports)!=null
        val finite=NexusSignedRigMotion.finiteLaw(native,namespace,revision,exports)!=null
        return classify(exports,drivers,attached,study,member("/payload/data/motionPhaseIntent"))
            .put("observedPeriodicRigCycle",periodic).put("observedFiniteRigMotion",finite)
            .put("signedRigMotion",periodic||finite||NexusSignedRigMotion.laws(native,namespace,revision,exports)!=null||
                exports.has("motion.sample-timeline")&&NexusSignedRigMotion.hasAuthored(drivers)||
                exports.has("motion.sample-authored-timeline")&&attached?.let(NexusSignedRigMotion::hasAuthored)==true)
    }

    internal fun inspect(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject{
        val pin=NexusKnowledgeFiles.binding(row);require(pin.profile=="K06")
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
            val report=closure.getJSONObject("report");val manifest=row.getString("manifestChunk")
            require(closure.getBoolean("complete")&&report.getString("namespace")==pin.namespace&&
                report.getString("revision")==pin.revision&&report.getString("profile")=="K06"&&
                report.getString("signedManifestChunk")==manifest&&report.getLong("physicalBytes")==pin.bytes&&
                report.getLong("committedBytes")==pin.bytes&&report.getLong("ignoredTailBytes")==0L)
            val structure=JSONObject(native.request("""{"method":"derivativeValidate"}"""))
            require(structure.getString("state")=="structurally-admissible")
            fromNative(native,pin.namespace,pin.revision,manifest)
        }
    }

    internal fun apply(row:JSONObject,observed:JSONObject):JSONObject{
        require(observed.getBoolean("motionCapabilitiesInspected"))
        for(field in fields){if(observed.has(field))row.put(field,observed.get(field))else row.remove(field)}
        return row.put("motionCapabilitiesManifest",row.getString("manifestChunk"))
    }
}
