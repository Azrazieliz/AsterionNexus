package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Parent-admissibility is applied before ranking alternatives for an
 * autonomous original. Existing five-phase ordering remains the ranking
 * rule; no aesthetic score is invented. Distinguish an exact observed
 * individual loss from an unsupported comparison or an actual mixed result. */
internal object NexusArtworkOriginalSelection {
    const val PROTOCOL="parent-admissible-measured-alternatives/1"
    enum class Relation(val wire:String,val legacy:Int?){
        UNAVAILABLE("unavailable",null),INCOMPARABLE("incomparable",null),
        SAME("same",0),IMPROVED("improved",-1),REGRESSED("regressed",1),MIXED("mixed",null)
    }
    private class Measured {
        var gain=false;var loss=false
        fun residual(candidate:Double,parent:Double):Boolean{
            if(!candidate.isFinite()||!parent.isFinite())return false
            if(candidate+1e-8<parent)gain=true else if(parent+1e-8<candidate)loss=true
            return true
        }
        fun result()=when{gain&&loss->Relation.MIXED;gain->Relation.IMPROVED;loss->Relation.REGRESSED;else->Relation.SAME}
    }
    fun identity(a:JSONArray?,b:JSONArray?):Relation{
        if(a==null||b==null||a.length()==0||b.length()==0)return Relation.UNAVAILABLE
        if(a.length()!=b.length())return Relation.INCOMPARABLE
        val byPlan=(0 until b.length()).map(b::getJSONObject).associateBy{it.getString("planDigest")}
        val measured=Measured();val seen=mutableSetOf<String>()
        for(i in 0 until a.length()){
            val row=a.getJSONObject(i);val digest=row.getString("planDigest")
            if(!seen.add(digest))return Relation.INCOMPARABLE
            val other=byPlan[digest]?:return Relation.INCOMPARABLE
            if(row.getString("identity")!=other.getString("identity")||row.getInt("stableChannels")!=other.getInt("stableChannels")||
                row.getString("supportSha256")!=other.getString("supportSha256"))return Relation.INCOMPARABLE
            if(row.isNull("normalizedObservedDistance")!=other.isNull("normalizedObservedDistance"))return Relation.INCOMPARABLE
            if(!row.isNull("normalizedObservedDistance")&&!measured.residual(row.getDouble("normalizedObservedDistance"),other.getDouble("normalizedObservedDistance")))return Relation.INCOMPARABLE
            val local=row.optJSONObject("localObservedAppearance");val prior=other.optJSONObject("localObservedAppearance")
            if((local==null)!=(prior==null))return Relation.INCOMPARABLE
            if(local!=null&&prior!=null){
                if(local.getInt("sourceCells")!=prior.getInt("sourceCells"))return Relation.INCOMPARABLE
                val left=local.getJSONArray("cells");val right=prior.getJSONArray("cells")
                if(left.length()!=right.length())return Relation.INCOMPARABLE
                for(j in 0 until left.length()){
                    val u=left.getJSONObject(j);val v=right.getJSONObject(j)
                    if(u.getInt("index")!=v.getInt("index")||u.getInt("channel")!=v.getInt("channel")||
                        u.optString("observation","absolute")!=v.optString("observation","absolute")||
                        u.optString("observation","absolute") !in setOf("absolute","source-ring-contrast/1","source-ordinal-bracket/1")||
                        u.getDouble("support")!=v.getDouble("support")||u.getDouble("confidence")!=v.getDouble("confidence")||
                        !measured.residual(u.getDouble("distance"),v.getDouble("distance")))return Relation.INCOMPARABLE
                }
            }
        }
        return measured.result()
    }
    fun physical(a:JSONObject?,b:JSONObject?):Relation{
        if(a==null||b==null)return Relation.UNAVAILABLE
        if(a.getString("sourceFeatureKey")!=b.getString("sourceFeatureKey")||a.getString("supportSha256")!=b.getString("supportSha256"))return Relation.INCOMPARABLE
        val aa=a.getJSONArray("levels");val zz=b.getJSONArray("levels");if(aa.length()!=zz.length()||aa.length()==0)return Relation.INCOMPARABLE
        val measured=Measured()
        for(i in 0 until aa.length()){
            val x=aa.getJSONObject(i);val y=zz.getJSONObject(i)
            if(listOf("scale","channels","observedBlocks","observedLinks").any{x.getLong(it)!=y.getLong(it)})return Relation.INCOMPARABLE
            for(key in listOf("cellResidual","relationResidual")){
                if(x.isNull(key)||y.isNull(key)){if(x.isNull(key)!=y.isNull(key))return Relation.INCOMPARABLE;continue}
                if(!measured.residual(x.getDouble(key),y.getDouble(key)))return Relation.INCOMPARABLE
            }
        }
        return measured.result()
    }
    fun observedIdentity(rows:JSONArray?):Boolean=rows!=null&&(0 until rows.length()).any{
        val row=rows.getJSONObject(it)
        !row.isNull("normalizedObservedDistance")||(row.optJSONObject("localObservedAppearance")?.optJSONArray("cells")?.length()?:0)>0
    }
    fun observedPhysical(row:JSONObject?):Boolean=row?.optJSONArray("levels")?.let{levels->
        (0 until levels.length()).any{n->val item=levels.getJSONObject(n);!item.isNull("cellResidual")||!item.isNull("relationResidual")}
    }==true
    data class Admission(val reasons:List<String>,val identity:Relation,val physical:Relation){
        val allowed get()=reasons.isEmpty()
        fun wire()=JSONObject().put("schema",PROTOCOL).put("admissible",allowed).put("heldReasons",JSONArray(reasons))
            .put("identityComparison",identity.wire).put("physicalComparison",physical.wire).put("artisticAcceptance","unreviewed")
    }
    /** A measured predecessor cannot be lost to a gain on a different
     * subject or a missing measurement. If no predecessor measurement
     * exists, retain explicit unknown and use the established scene rules. */
    fun admission(sceneAllowed:Boolean,defects:List<String>,identity:Relation,physical:Relation,
                  parentIdentityObserved:Boolean,parentPhysicalObserved:Boolean,rasterAllowed:Boolean=true):Admission{
        val reasons=mutableListOf<String>()
        if(!sceneAllowed)reasons.add("scene-parent-protection")
        if(!rasterAllowed)reasons.add("full-raster-regression")
        if(defects.isNotEmpty())reasons.add("observed-construction-defect")
        fun assess(name:String,relation:Relation,observed:Boolean){
            if(relation in setOf(Relation.REGRESSED,Relation.MIXED))reasons.add("measured-$name-regression")
            else if(observed&&relation in setOf(Relation.INCOMPARABLE,Relation.UNAVAILABLE))reasons.add("unverified-$name-preservation")
        }
        assess("identity",identity,parentIdentityObserved);assess("physical",physical,parentPhysicalObserved)
        return Admission(reasons,identity,physical)
    }
}
