package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Versioned, localized preservation in the same continuous Artwork raster.
 * Compare qualified observations, not missing measurements as zero error.
 * Repair only a previously observed lost support; unknown overlapping
 * identities remain protected, never assigned by colour alone. */
internal object NexusArtworkCoherence {
    const val FIELD="artworkCoherenceProtocol"
    const val SCHEMA="nexus.artwork-observed-coherence/1"
    const val LEGACY="legacy/1"
    private val observedStates=setOf("bounded-appearance-observed","partially-visible-appearance-observed")
    private val subjectLoss=Regex("^identity/(?:unobserved/)?subject-(\\d+)/.+$")
    private val subjectMissing=Regex("^identity/unlocalized/subject-(\\d+)$")
    private val linear=DoubleArray(256){i->val v=i/255.0;if(v<=.04045)v/12.92 else ((v+.055)/1.055).pow(2.4)}
    fun select(ordinary:Boolean,sealed:JSONObject?,pinned:String?,unfinished:Boolean):String{
        val retained=sealed?.optString(FIELD)?.takeIf{it.isNotBlank()}?:if(sealed!=null)LEGACY else null
        require(retained==null||retained in setOf(LEGACY,SCHEMA))
        require(pinned==null||pinned in setOf(LEGACY,SCHEMA))
        if(retained!=null&&pinned!=null)require(retained==pinned){"The signed coherence route changed"}
        if(retained==SCHEMA||pinned==SCHEMA)require(ordinary){"The retained coherence route is unavailable"}
        return retained?:pinned?:if(ordinary&&!unfinished)SCHEMA else LEGACY
    }
    private fun errors(row:JSONObject)=row.getJSONObject("errors")
    private fun subjects(row:JSONObject)=row.optJSONArray("subjectObservations")?:JSONArray()
    private fun identityKeys(row:JSONObject)=errors(row).keys().asSequence().filter{it.startsWith("identity/")}.toSet()
    fun missingIdentityMeasurements(before:JSONObject,after:JSONObject):List<String>{
        val available=identityKeys(after)
        return (identityKeys(before)-available).sorted()
    }
    /** Losing all attributed visible support is a hard regression rather
     * than numerical improvement. Deliberate partial pose visibility is
     * still possible when actual attributed appearance remains observed. */
    fun lostIdentitySupport(before:JSONObject,after:JSONObject):List<String>{
        val old=subjects(before);val next=subjects(after);val losses=mutableListOf<String>()
        val byIdentity=(0 until next.length()).mapNotNull{next.optJSONObject(it)}.groupBy{it.optString("identity")}
        for(i in 0 until old.length()){
            val row=old.optJSONObject(i)?:continue
            val identity=row.optString("identity")
            if(identity.isBlank()||row.optString("state") !in observedStates)continue
            val current=byIdentity[identity]?.singleOrNull()
            if(current?.optString("state") !in observedStates)losses.add("identity/unlocalized/subject-$i")
        }
        val oldGlobal=identityKeys(before).filter{!it.startsWith("identity/subject-")}
        val nextGlobal=identityKeys(after).filter{!it.startsWith("identity/subject-")}
        if(oldGlobal.isNotEmpty()&&nextGlobal.isEmpty())losses.add("identity/unlocalized/global")
        return losses
    }
    fun appendIdentityLosses(before:JSONObject,after:JSONObject,losses:JSONArray){
        val seen=(0 until losses.length()).map{losses.getString(it)}.toMutableSet()
        for(key in missingIdentityMeasurements(before,after).map{"identity/unobserved/"+it.substringAfter("identity/")}+lostIdentitySupport(before,after))
            if(seen.add(key))losses.put(key)
    }
    fun hardLosses(delta:JSONObject):List<String>{
        val rows=delta.getJSONArray("losses")
        return (0 until rows.length()).map{rows.getString(it)}.filter{
            it.startsWith("identity/unlocalized/")||it.startsWith("absent/")||it.startsWith("relation/")||it=="ambiguous supports"
        }
    }
    fun comparableIdentityError(before:JSONObject,after:JSONObject):Pair<Double,Double>{
        val keys=identityKeys(before).intersect(identityKeys(after));val a=errors(before);val z=errors(after)
        return keys.sumOf{a.getDouble(it)} to keys.sumOf{z.getDouble(it)}
    }
    fun restoredIdentity(before:JSONObject,damaged:JSONObject,repaired:JSONObject):List<String>{
        val old=errors(before);val now=errors(repaired)
        val recovered=missingIdentityMeasurements(before,damaged).filter{now.has(it)&&now.getDouble(it)<=old.getDouble(it)+0.025}
            .map{"identity/restored/"+it.substringAfter("identity/")}
        val disappeared=lostIdentitySupport(before,damaged).toSet();val remaining=lostIdentitySupport(before,repaired).toSet()
        val bounded=(disappeared-remaining).sorted().filter{loss->
            val scope=loss.substringAfter("identity/unlocalized/")
            if(scope=="global")recovered.any{!it.startsWith("identity/restored/subject-")}
            else recovered.any{it.startsWith("identity/restored/$scope/")}
        }
        return recovered+bounded.map{it.replace("/unlocalized/","/restored-support/")}
    }
    fun repairDecision(parent:JSONObject,damaged:JSONObject,repaired:JSONObject,numeric:JSONObject):JSONObject{
        val gains=numeric.getJSONArray("gains");val losses=numeric.getJSONArray("losses")
        val recovered=restoredIdentity(parent,damaged,repaired);val seen=(0 until gains.length()).map{gains.getString(it)}.toMutableSet()
        for(key in recovered)if(seen.add(key))gains.put(key)
        return numeric.put("recoveredPrecedingIdentityMeasurements",JSONArray(recovered))
            .put("prefer",gains.length()>0&&losses.length()==0&&repaired.getJSONArray("ambiguous").length()==0)
    }
    data class Bounds(val left:Int,val top:Int,val right:Int,val bottom:Int){
        init{require(left>=0&&top>=0&&right>left&&bottom>top)}
        fun contains(x:Int,y:Int)=x in left until right&&y in top until bottom
        fun contains(other:Bounds)=left<=other.left&&top<=other.top&&right>=other.right&&bottom>=other.bottom
        fun overlaps(other:Bounds)=left<other.right&&other.left<right&&top<other.bottom&&other.top<bottom
    }
    data class Region(val core:Bounds,val fx:Int,val fy:Int,val forbidden:List<Bounds>){
        init{require(fx>0&&fy>0)}
        fun active(y:Int)=y.toLong()>=core.top.toLong()-fy&&y.toLong()<core.bottom.toLong()+fy
        fun weight(x:Int,y:Int):Double{
            if(forbidden.any{it.contains(x,y)})return 0.0
            fun fade(v:Int,lo:Int,hi:Int,margin:Int):Double=when{
                v<lo->(1.0-(lo.toDouble()-v-.5)/margin).coerceIn(0.0,1.0)
                v>=hi->(1.0-(v.toDouble()-hi+.5)/margin).coerceIn(0.0,1.0)
                else->1.0
            }
            return fade(x,core.left,core.right,fx)*fade(y,core.top,core.bottom,fy)
        }
    }
    class Plan(val width:Int,val height:Int,val regions:List<Region>){
        fun active(y:Int)=regions.filter{it.active(y)}
        fun weight(x:Int,y:Int,active:List<Region> = regions)=active.maxOfOrNull{it.weight(x,y)}?:0.0
    }
    /** The observed pixel box is inclusive; project its full coverage
     * outward and feather one actual observation footprint. Never infer
     * ownership of shared or unlocalized subject regions. */
    fun plan(old:JSONObject,delta:JSONObject,width:Int,height:Int):Plan{
        require(width>0&&height>0)
        val resolution=old.getJSONArray("observedResolution");val ow=resolution.getInt(0);val oh=resolution.getInt(1)
        require(ow>0&&oh>0)
        fun ceilRatio(n:Long,d:Int)=n/d+if(n%d==0L)0 else 1
        val fx=ceilRatio(width.toLong(),ow).coerceAtLeast(1L).toInt();val fy=ceilRatio(height.toLong(),oh).coerceAtLeast(1L).toInt()
        fun partBounds(raw:JSONObject?):Bounds?{
            val box=raw?.optJSONArray("box")?:return null;val l=box.getJSONArray(0);val r=box.getJSONArray(1)
            val x=l.getInt(0);val y=l.getInt(1);val z=r.getInt(0);val b=r.getInt(1)
            require(x in 0 until ow&&z in x until ow&&y in 0 until oh&&b in y until oh)
            return Bounds((x.toLong()*width/ow).toInt(),(y.toLong()*height/oh).toInt(),
                ceilRatio((z+1L)*width,ow).toInt(),ceilRatio((b+1L)*height,oh).toInt())
        }
        fun subjectBounds(raw:JSONObject?):Bounds?{
            val q=raw?.optJSONArray("bounds")?:return null;require(q.length()==4);val v=(0..3).map{q.getDouble(it)}
            require(v.all{it.isFinite()&&it in 0.0..1.0}&&v[0]<v[2]&&v[1]<v[3])
            return Bounds(floor(v[0]*width).toInt(),floor(v[1]*height).toInt(),ceil(v[2]*width).toInt(),ceil(v[3]*height).toInt())
        }
        val parts=old.getJSONArray("parts");val partBoxes=(0 until parts.length()).map{partBounds(parts.optJSONObject(it))}
        val observations=subjects(old);val subjectBoxes=(0 until observations.length()).map{subjectBounds(observations.optJSONObject(it))}
        val affected=linkedSetOf<Int>();val affectedSubjects=linkedSetOf<Int>();val loss=delta.getJSONArray("losses")
        for(i in 0 until loss.length()){
            val field=loss.getString(i)
            val subject=(subjectLoss.matchEntire(field)?:subjectMissing.matchEntire(field))?.groupValues?.get(1)?.toIntOrNull()
            if(subject!=null){if(subject in subjectBoxes.indices)affectedSubjects.add(subject);continue}
            val index=field.substringAfter('/').toIntOrNull()?:continue
            when(field.substringBefore('/')){
                "absent","shape","fragmentation","swatch"->if(index in partBoxes.indices)affected.add(index)
                "relation"->{val edges=old.getJSONArray("appliedLinks");if(index !in 0 until edges.length())continue
                    val edge=edges.getJSONArray(index);for(j in 0 until edge.length())if(j!=1){val k=edge.getInt(j);if(k in partBoxes.indices)affected.add(k)}}
            }
        }
        val regions=mutableListOf<Region>()
        // If another selected subject has no bound, exclusive ownership is
        // not available; the whole preceding-state integrity gate remains.
        if(subjectBoxes.any{it==null})return Plan(width,height,emptyList())
        for(index in affected){val core=partBoxes[index]?:continue
            val protectedParts=partBoxes.mapIndexedNotNull{i,q->q?.takeIf{i !in affected}}
            val intersecting=subjectBoxes.indices.filter{subjectBoxes[it]?.overlaps(core)==true}
            val single=intersecting.singleOrNull()?.takeIf{i->subjectBoxes[i]?.contains(core)==true&&
                observations.getJSONObject(i).optString("state") in observedStates}
            val protectedSubjects=subjectBoxes.mapIndexedNotNull{i,q->q?.takeIf{i!=single}}
            regions.add(Region(core,fx,fy,(protectedParts+protectedSubjects).distinct()))
        }
        for(index in affectedSubjects){
            val q=observations.getJSONObject(index);if(q.optString("state") !in observedStates)continue
            val core=subjectBoxes[index]?:continue
            val protected=subjectBoxes.mapIndexedNotNull{i,box->box?.takeIf{i!=index}}
            regions.add(Region(core,fx,fy,protected.distinct()))
        }
        return Plan(width,height,regions.distinct())
    }
    /** A coverage-correct linear-light feather between the same two actual
     * raster states. Exact core restores actual preceding RGBA. Exterior
     * bytes never change, and hidden RGB cannot contaminate visible colour. */
    fun blend(row:ByteArray,parent:ByteArray,at:Int,weight:Double):Boolean{
        require(at>=0&&at<=row.size-4&&parent.size==row.size&&weight.isFinite()&&weight in 0.0..1.0)
        if(weight==0.0||(0..3).all{row[at+it]==parent[at+it]})return false
        if(weight==1.0){parent.copyInto(row,at,at,at+4);return true}
        val a=(row[at+3].toInt() and 255)/255.0;val b=(parent[at+3].toInt() and 255)/255.0
        val coverage=a*(1-weight)+b*weight
        var changed=false
        fun store(k:Int,v:Byte){if(row[at+k]!=v){row[at+k]=v;changed=true}}
        if(coverage>0.0){
            for(k in 0..2){
                val p=linear[row[at+k].toInt() and 255]*a;val q=linear[parent[at+k].toInt() and 255]*b
                val value=((p*(1-weight)+q*weight)/coverage).coerceIn(0.0,1.0)
                val code=(if(value<=.0031308)12.92*value else 1.055*value.pow(1.0/2.4)-.055)
                store(k,(code*255).roundToInt().coerceIn(0,255).toByte())
            }
        }
        store(3,(coverage*255).roundToInt().coerceIn(0,255).toByte())
        return changed
    }
}
