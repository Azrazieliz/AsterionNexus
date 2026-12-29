package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Original-recording dynamic distribution only. No performance copying,
 * style identity, score, note sequence or vocal imitation is inferred. */
internal object NexusArtistReferenceDynamics {
    private val p=NexusCorpusProtocol
    fun accepts(row:JSONObject)=row.optString("profile")=="K05"&&row.optBoolean("artistReferenceDynamics")
    fun compact(report:JSONObject?,roots:Set<String>):JSONObject?{
        if(report==null||report.optString("schema")!="asterion.creator-artist-dynamics-synthesis/1"||
            !report.optBoolean("fitExcludedHoldout")||report.optBoolean("artistIdentityEstablished",true)||
            report.optBoolean("canonicalTruth",true)||!report.optBoolean("sourceAudioPreserved"))return null
        val held=report.getString("withheldSource");val fit=report.getJSONArray("fitSources")
        val roster=(0 until fit.length()).map(fit::getString)
        if(held !in roots||!p.sha.matches(held)||roster.size<2||roster.toSet().size!=roster.size||
            roster.any{it==held||it !in roots||!p.sha.matches(it)})return null
        val values=report.getJSONArray("metrics");val accepted=JSONArray();val seen=mutableSetOf<String>()
        for(i in 0 until values.length()){
            val row=values.getJSONObject(i);val metric=row.getString("metric")
            if(metric !in setOf("quietRelativeRms","medianRelativeRms","strongRelativeRms")||!seen.add(metric))return null
            val range=row.getJSONArray("fitObservedRange");val median=row.getDouble("fitMedian")
            if(range.length()!=2)return null
            val low=range.getDouble(0);val high=range.getDouble(1)
            if(low !in 0.0..1.0||high !in 0.0..1.0||median !in low..high)return null
            val observed=JSONObject().put("metric",metric).put("fitMedian",median).put("fitRange",range)
            val withheld=row.optDouble("heldValue",Double.NaN)
            if(withheld in 0.0..1.0)observed.put("withheldValue",withheld).put("withheldOutsideRange",withheld !in low..high)
            accepted.put(observed)
        }
        if(accepted.length()==0)return null
        val result=JSONObject().put("fitOriginals",JSONArray(roster)).put("withheldOriginal",held).put("dynamics",accepted)
            .put("measurement","frame-weighted relative RMS normalized by strongest original interval")
        report.optJSONObject("ordinaryExpressionRelation")?.let{law->
            if(law.optString("schema")=="asterion.k05-ordinary-energy-relation/1"&&law.optBoolean("fitExcludedHoldout")&&
                !law.optBoolean("identityEstablished",true)&&!law.optBoolean("orderedSourceEventsRetained",true)&&law.optString("clock")=="complete-10ms-decoded-energy-blocks"){
                val fitRows=law.optJSONArray("fit")?:JSONArray();val withheld=law.optJSONObject("held")
                fun point(row:JSONObject):Boolean=row.optJSONArray("point")?.let{v->v.length()==2&&(0..1).all{v.optDouble(it,Double.NaN) in 0.0..1.0}}==true
                val fitRoots=(0 until fitRows.length()).map{fitRows.getJSONObject(it).optString("source")}
                if(fitRows.length()>=3&&fitRoots.distinct().size==fitRoots.size&&fitRoots.all{it in roster}&&
                    (0 until fitRows.length()).all{point(fitRows.getJSONObject(it))}&&withheld!=null&&withheld.optString("source")==held&&point(withheld))
                    result.put("ordinaryExpressionRelation",p.copy(law))
            }
        }
        return result
    }
    private const val ACCESSOR="artist.acoustic-dynamics"
    private const val STATE="asterion.k05-owned-recording-dynamics/1"
    /** Reopen and execute the signed accessor. The original fitted report
     * is immutable comparison evidence; the current signed file-owned
     * estimates, not stale fit medians, guide ordinary E05 production. */
    internal fun operative(native:org.asterion.runtime.NativePackage,namespace:String,revision:String,
                           report:JSONObject,exports:JSONObject):JSONObject?{
        if(!exports.has(ACCESSOR))return null
        require(exports.has("knowledge.reconcile")&&exports.has("knowledge.evolve.measured-domain"))
        val source=report.getJSONObject("recordingFitEvidence")
        require(source.getString("schema")=="asterion.creator-artist-ordinary-acoustic-enrollment/1"&&
            !source.getBoolean("independentlyAccepted")&&!source.getBoolean("artistIdentityEstablished")&&source.getBoolean("fitExcludedHoldout"))
        val reply=JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",ACCESSOR).put("inputs",JSONObject()).toString()))
        require(reply.getString("namespace")==namespace&&reply.getString("revision")==revision)
        val current=reply.getJSONObject("result").getJSONObject("dynamics")
        require(current.getString("schema")==STATE&&current.getString("artistIdentity")==source.getString("artistIdentity")&&
            current.getString("scope")=="relative-rms-original-level-aggregate"&&!current.getBoolean("independentlyAccepted"))
        val values=current.getJSONArray("metrics")
        val expected=listOf("quietRelativeRms","medianRelativeRms","strongRelativeRms")
        require(values.length()==expected.size)
        val numbers=List(values.length()){i->
            val row=values.getJSONObject(i)
            require(row.getString("metric")==expected[i]&&row.getLong("sourceMeasurements")>=2&&row.getLong("retainedControls")>=1)
            row.getDouble("estimate").also{require(it.isFinite()&&it in 0.0..1.0)}
        }
        require(numbers[0]<=numbers[1]&&numbers[1]<=numbers[2])
        return current
    }
    fun source(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject{
        require(accepts(row))
        val pin=NexusKnowledgeFiles.binding(row)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K05")
            val id=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            fun read(pointer:String):Any{
                val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("pointer",pointer).put("limit",1).toString()))
                val records=result.getJSONArray("records")
                require(result.getBoolean("complete")&&records.length()==1&&records.getJSONObject(0).getString("id")==id&&records.getJSONObject(0).getBoolean("present"))
                return records.getJSONObject(0).get("value")
            }
            val roster=read("/payload/data/referenceCustody") as JSONArray
            val roots=(0 until roster.length()).map{roster.getJSONObject(it).getString("source")}.toSet()
            val report=read("/payload/data/artistReferenceDynamics") as JSONObject
            val result=checkNotNull(compact(report,roots)).put("source",pin.sha).put("revision",pin.revision)
                .put("namespace",pin.namespace).put("manifestChunk",row.getString("manifestChunk"))
            operative(native,pin.namespace,pin.revision,report,manifest.getJSONObject("exports"))?.let{current->
                val observed=current.getJSONArray("metrics")
                val dynamics=result.getJSONArray("dynamics")
                for(i in 0 until dynamics.length()){
                    val field=dynamics.getJSONObject(i)
                    val value=(0 until observed.length()).map(observed::getJSONObject).single{it.getString("metric")==field.getString("metric")}
                    field.put("operativeEstimate",value.getDouble("estimate"))
                        .put("sourceMeasurements",value.getLong("sourceMeasurements")).put("retainedControls",value.getLong("retainedControls"))
                }
                result.put("operativeLaw",current)
            }
            result
        }
    }
    private val descriptions=mapOf(
        "/energy" to setOf("quiet","moderate","strong","variable"),"/dynamics/energy" to setOf("quiet","moderate","strong","variable"),
        "/texture" to setOf("sparse","dense","layered","smooth","rough"),"/sound/texture" to setOf("sparse","dense","layered","smooth","rough"),
        "/dynamics" to setOf("steady","variable","growing","falling"),"/sound/dynamics" to setOf("steady","variable","growing","falling"),
        "/brightness" to setOf("dark","balanced","bright"),"/sound/brightness" to setOf("dark","balanced","bright"),
        "/density" to setOf("sparse","moderate","dense","variable"),"/sound/density" to setOf("sparse","moderate","dense","variable"))
    fun compactDescriptions(report:JSONObject?,roots:Set<String>):JSONObject?{
        if(report==null||report.optString("schema")!="asterion.creator-artist-acquired-descriptions/1"||
            !report.optBoolean("fitExcludedHoldout")||!report.optBoolean("semanticInterpretationOnly")||
            report.optBoolean("canonicalTruth",true)||report.optBoolean("artistIdentityEstablished",true)||report.optBoolean("independentlyAccepted",true))return null
        val held=report.getString("withheldSource");val fit=report.getJSONArray("fitSources")
        val roster=(0 until fit.length()).map(fit::getString)
        if(held !in roots||roster.size<2||roster.distinct().size!=roster.size||roster.any{it==held||it !in roots})return null
        val output=JSONArray();val roles=report.getJSONArray("roles")
        for(i in 0 until roles.length()){
            val row=roles.getJSONObject(i);val role=row.getString("role");val value=row.getString("fitDescription")
            if(value !in descriptions[role].orEmpty()||row.optString("state")!="recurs")continue
            val support=row.getJSONArray("fitSupport")
            val sources=(0 until support.length()).map{support.getJSONObject(it).getString("sourceRoot")}
            if(sources.distinct().size<2||sources.any{it !in roster})continue
            fun disjoint(spans:JSONArray):Boolean{
                val ranges=(0 until spans.length()).map{spans.getJSONArray(it)}.sortedBy{it.getLong(0)}
                return ranges.size>=2&&ranges.all{it.length()==3&&it.getLong(0)>=0&&it.getLong(1)>it.getLong(0)}&&
                    ranges.zipWithNext().all{(a,z)->a.getLong(1)<=z.getLong(0)}
            }
            if((0 until support.length()).any{!disjoint(support.getJSONObject(it).getJSONArray("disjointWindows"))})continue
            val observations=row.getJSONArray("withheldObservations")
            if((0 until observations.length()).none{val item=observations.getJSONObject(it);item.getString("value")==value&&disjoint(item.getJSONArray("windows"))})continue
            output.put(JSONObject().put("role",role).put("description",value).put("fitSources",JSONArray(sources)))
        }
        return if(output.length()==0)null else JSONObject().put("withheldSource",held).put("descriptions",output)
            .put("scope","provisional recurring broad acoustic descriptions")
    }
    fun descriptionSource(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject{
        val pin=NexusKnowledgeFiles.binding(row)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K05")
            val id=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            fun read(pointer:String):Any{
                val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("pointer",pointer).put("limit",1).toString()))
                val records=result.getJSONArray("records")
                require(result.getBoolean("complete")&&records.length()==1&&records.getJSONObject(0).getString("id")==id&&records.getJSONObject(0).getBoolean("present"))
                return records.getJSONObject(0).get("value")
            }
            val roster=read("/payload/data/referenceCustody") as JSONArray
            val roots=(0 until roster.length()).map{roster.getJSONObject(it).getString("source")}.toSet()
            checkNotNull(compactDescriptions(read("/payload/data/artistAcquiredDescriptions") as JSONObject,roots))
                .put("source",pin.sha).put("revision",pin.revision).put("namespace",pin.namespace)
        }
    }
    fun conditionDescriptions(brief:String,source:JSONObject?,capacity:Int):String{
        if(source==null)return brief
        val rows=source.getJSONArray("descriptions")
        val descriptors=(0 until rows.length()).map{rows.getJSONObject(it)}.groupBy{it.getString("role").substringAfterLast('/')}
            .map{(role,values)->role+" "+values.map{it.getString("description")}.distinct().joinToString(" or ")}
        val guidance="\nOptional broad acoustic descriptions recurring across selected original studies: "+descriptors.joinToString("; ")+"."
        return if(p.utf8(brief).size.toLong()+p.utf8(guidance).size<=capacity.toLong()-2)brief+guidance else brief
    }
    /** Conditional broad dynamics only, never absolute note velocity,
     * waveform, fixed level or a target of mimicking an Artist. */
    fun condition(brief:String,source:JSONObject?,capacity:Int):String{
        if(source==null)return brief
        val values=source.getJSONArray("dynamics")
        val parts=List(values.length()){i->
            val row=values.getJSONObject(i);val range=row.getJSONArray("fitRange")
            val metric=when(row.getString("metric")){"quietRelativeRms"->"quiet";"medianRelativeRms"->"middle";else->"strong"}
            // Withheld originals are comparisons, never compositional
            // targets. Evolved fields are signed operative estimates;
            // the immutable initial range is evidence, not a clamp.
            val estimate=if(row.has("operativeEstimate"))row.getDouble("operativeEstimate")else row.getDouble("fitMedian")
            metric+" "+estimate+" (initial observed range "+range.getDouble(0)+"–"+range.getDouble(1)+")"
        }
        val guidance="\nSelected Artist original acoustic dynamics, relative energy only, optional variation: "+parts.joinToString("; ")+"."
        return if(p.utf8(brief).size.toLong()+p.utf8(guidance).size<=capacity.toLong()-2)brief+guidance else brief
    }
}
