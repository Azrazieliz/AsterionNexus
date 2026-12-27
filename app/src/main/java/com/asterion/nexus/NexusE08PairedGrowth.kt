package com.asterion.nexus

import org.asterion.runtime.InitialAcquisition
import org.json.JSONArray
import org.json.JSONObject

/** Resource-bound new visual specialty on the actually acquired final
 * pyramid projection. Same declared roster independently rebuilds raw and
 * full templates; no old parameter or learned moment is discarded. */
internal object NexusE08PairedGrowth {
    const val FIELD="pairedVisualGrowth"
    private const val PLAN="asterion.e08-paired-visual-growth-plan/1"
    private const val RECORD="asterion.e08-paired-visual-growth/1"
    private val p=NexusCorpusProtocol
    fun roster(architecture:JSONObject):JSONArray?=architecture.getJSONObject("source").optJSONObject(FIELD)?.let{
        require(it.getString("schema")==RECORD&&!it.getBoolean("empiricallyQualified"));JSONArray(it.getJSONArray("components").toString())
    }
    fun compatibleParent(previous:JSONObject?,next:JSONObject?):Boolean{
        if(next==null)return false
        if(next.optString("schema")!=RECORD||next.optBoolean("empiricallyQualified"))return false
        val a=previous?.optJSONArray("components")?:JSONArray();val z=next.optJSONArray("components")?:return false
        return z.length()>a.length()&&(0 until a.length()).all{p.same(a.getJSONObject(it),z.getJSONObject(it))}
    }
    /** Automatic first neutral addition only. Additional owner-approved
     * capacity choices can use any positive native width/depth; no fixed
     * architectural ceiling or repeated-growth-on-every-original. */
    fun choose(arch:JSONObject,memory:Long,store:Long,economical:Boolean=false):JSONArray?{
        if(arch.getString("profile")!="E08"||roster(arch)!=null||memory<=0||store<=0)return null
        val source=arch.getJSONObject("source");if(source.optString("recognitionCapacityTier","historic")!="historic")return null
        val levels=source.getJSONObject("ownedArchitecture").getJSONArray("codec_widths").length()
        val graphs=arch.getJSONObject("programs");val graph=graphs.optJSONObject("recognition.masked-visual")?:graphs.getJSONObject("perception")
        val rows=graph.getJSONArray("nodes");val projection="parameter/projections.${levels-1}.weight"
        val anchor=(0 until rows.length()).map(rows::getJSONObject).single{it.getString("op")=="conv"&&it.getJSONArray("inputs").optString(1)==projection}
        val shape=anchor.getJSONArray("shape");require(shape.length()==4&&shape.getInt(0)==1)
        val c=shape.getLong(1);val h=shape.getLong(2);val w=shape.getLong(3)
        if(minOf(h,w)<2)return null
        val f=maxOf(2L,minOf(h,w)/2);val channels=Math.multiplyExact(c,Math.multiplyExact(f,f));val positions=Math.multiplyExact((h+f-1)/f,(w+f-1)/f)
        val bank=arch.getJSONObject("parameters");val base=bank.keys().asSequence().sumOf{key->bank.getJSONObject(key).getJSONArray("shape").let{a->(0 until a.length()).fold(1L){n,i->Math.multiplyExact(n,a.getLong(i))}}}
        data class Candidate(val width:Int,val depth:Int,val count:Long)
        val eligible=mutableListOf<Candidate>();val work=NexusE08CapacityTiers.workCeiling(store)
        // Ordinary historical migration gets one inexpensive neutral
        // specialty at the acquired pyramid's actual feature width. The
        // explicit legacy sizing function is retained, as are all existing
        // signed learned rosters and arbitrary legal future native plans.
        val widths=if(economical)generateSequence(minOf(c,Int.MAX_VALUE.toLong()).toInt()){if(it>1)it/2 else null}.toList()
            else listOf(8192,4096,2048,1024,512,256)
        val depths=if(economical)listOf(2)else listOf(9,5,3)
        for(width in widths)for(depth in depths){
            val wide=width.toLong();val lift=Math.multiplyExact(channels,wide);val hidden=Math.multiplyExact(wide,wide)
            val count=Math.addExact(Math.addExact(channels,2*lift),(depth-1)*(hidden+wide))
            val storage=Math.multiplyExact(base+count,40L)
            val active=Math.addExact(Math.multiplyExact(maxOf(lift,hidden),32L),Math.multiplyExact(positions*wide*depth,32L))
            val numerical=Math.multiplyExact(Math.multiplyExact(count,positions),32L)
            if(storage<=store&&active<=memory&&numerical<=work)eligible.add(Candidate(width,depth,count))
        }
        val best=eligible.maxByOrNull{it.count}?:return null
        return JSONArray().put(JSONObject().put("id","visual-pyramid-0").put("factor",f).put("width",best.width).put("depth",best.depth))
    }
    /** Full ordered raw roster can be independently rebuilt on the matching
     * fresh semantic base. Existing full banks receive a neutral addition
     * through their own authenticated parent, never imported unrelated weights. */
    fun apply(request:JSONObject,components:JSONArray?){
        if(components==null||components.length()==0)return
        val proposal=request.getJSONObject("proposal");val current=roster(proposal.getJSONObject("architecture"))?:JSONArray()
        require(components.length()>=current.length()&&(0 until current.length()).all{p.same(current.getJSONObject(it),components.getJSONObject(it))})
        if(components.length()==current.length())return
        val added=JSONArray((current.length() until components.length()).map(components::getJSONObject))
        val plan=JSONObject().put("schema",PLAN).put("components",added)
        val expanded=JSONObject(InitialAcquisition.expandArchitecture(NexusSymbolicRequest.value(proposal),NexusSymbolicRequest.value(plan)).toString(Charsets.UTF_8))
        val actual=checkNotNull(roster(expanded.getJSONObject("architecture")))
        require(actual.toString()==components.toString()||actual.length()==components.length()&&(0 until actual.length()).all{p.same(actual.getJSONObject(it),components.getJSONObject(it))})
        request.put("proposal",expanded)
    }
}
