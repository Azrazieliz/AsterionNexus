@file:JvmName("NexusViewSupportStudy")
package com.asterion.nexus
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** This host study uses the actual Android production learner. Source data
 * and weights remain local scratch; the research-only physical capture
 * corpora are neither application assets nor learned-edition authority. */
fun main(args:Array<String>){
    val root=File(args[0]);val roster=JSONArray(File(root,"manifest.json").readText());val side=48;val mode=args.getOrNull(1)?:"local";val strict=args.getOrNull(2)=="strict"
    data class Source(val role:String,val family:String,val fields:Map<String,NexusLearnedViewSupport.Field>,val cases:List<List<String>>)
    fun read(row:JSONObject):ByteArray{
        val raw=File(root,row.getString("file")).readBytes()
        require(MessageDigest.getInstance("SHA-256").digest(raw).joinToString(""){b->"%02x".format(b)}==row.getString("sha256"))
        return raw
    }
    val expectedFamilies=linkedMapOf<String,Int>();val expectedCases=linkedMapOf<String,Long>()
    val sources=buildList<Source>{
        for(i in 0 until roster.length()){
            val row=roster.getJSONObject(i);val role=row.getString("role");val frames=row.getJSONArray("frames");val fields=linkedMapOf<String,NexusLearnedViewSupport.Field>()
            expectedFamilies[role]=(expectedFamilies[role]?:0)+1
            expectedCases[role]=(expectedCases[role]?:0L)+row.getJSONArray("cases").length().toLong()
            for(j in 0 until frames.length()){
                val f=frames.getJSONObject(j);val mask=NexusLearnedViewSupport.observedSupport(read(f),side,side)?:continue
                fields[f.getString("id")]=NexusLearnedViewSupport.field(mask,side,side)
            }
            val cases=row.getJSONArray("cases");val actual=(0 until cases.length()).map{j->val c=cases.getJSONArray(j);(0 until c.length()).map{c.getString(it)}}
                .filter{it.size==3&&fields.keys.containsAll(it)}
            if(actual.isNotEmpty())add(Source(row.getString("role"),row.getString("family"),fields,actual))
        }
    }
    fun <T> Source.each(f:(NexusLearnedViewSupport.Field,NexusLearnedViewSupport.Field,NexusLearnedViewSupport.Field)->T)=cases.map{ids->f(fields.getValue(ids[0]),fields.getValue(ids[1]),fields.getValue(ids[2]))}
    for((role,count) in expectedFamilies){
        val observed=sources.filter{it.role==role}
        println("support coverage "+role+" families="+observed.size+"/"+count+" triples="+observed.sumOf{it.cases.size.toLong()}+"/"+expectedCases.getValue(role))
    }
    val fitting=sources.filter{it.role=="construction"};val calibration=sources.filter{it.role=="calibration"}
    if(fitting.size<2||calibration.isEmpty()){println("No independent source fit/calibration available; held sources not evaluated");return}
    val choices=when(mode){"local"->listOf(false);"alignment"->listOf(true);"auto"->listOf(false,true);else->error("Unsupported study mode")}
    // One source family-only fitted choice is frozen before any calibration
    // or held target is considered. This is a learning comparison, not
    // competing ordinary creative generations.
    val fitted=choices.mapNotNull{aligned->
        val stats=fitting.map{s->NexusLearnedViewSupport.Stats.empty(aligned).also{total->s.each{a,b,t->NexusLearnedViewSupport.observe(a,b,t,aligned)}.forEach(total::add)}}
        NexusLearnedViewSupport.fit(side,side,stats)?.also{println("construction-only model parameters="+it.weights.size+" risk="+it.constructionRisk)}
    }.minByOrNull{checkNotNull(it.constructionRisk)}
    if(fitted==null){println("Construction-family risks did not establish a transferable fit; held sources not evaluated; fit="+fitting.size+" calibration="+calibration.size+" mode="+mode);return}
    val calibrationStats=calibration.map{s->NexusLearnedViewSupport.Calibration().also{total->s.each{a,b,t->NexusLearnedViewSupport.calibration(a,b,t,fitted)}.forEach(total::add)}}
    val model=NexusLearnedViewSupport.Model.open(NexusLearnedViewSupport.calibrated(fitted,calibrationStats,requireZeroWrong=strict).wire())
    println("source families fit="+fitting.size+" calibration="+calibration.size+" parameters="+model.weights.size+" source pixels="+model.pixels+" ridge="+model.ridge+" gate="+model.confidenceBin)
    for((role,people) in sources.filter{it.role !in setOf("construction","calibration")}.groupBy{it.role}){
        val observations=people.map{s->NexusLearnedViewSupport.Observation().also{total->s.each{a,b,t->NexusLearnedViewSupport.evaluate(a,b,t,model)}.forEach(total::add)}}
        val total=NexusLearnedViewSupport.Observation();observations.forEach(total::add)
        val subset=total.qualified()&&observations.all{it.nonRegression()}
        val complete=people.size==expectedFamilies.getValue(role)&&total.views==expectedCases.getValue(role)
        println(role+" families="+people.size+" sourceNonRegression="+observations.count{it.nonRegression()}+" sourceRegressions="+observations.count{!it.nonRegression()}+
            " total="+total.wire()+" qualifiedEligibleSourceSubset="+subset+" completeSourceCoverage="+complete+" acceptedAllIndependent="+(subset&&complete))
    }
}
