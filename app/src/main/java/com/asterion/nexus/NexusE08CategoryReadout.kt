package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.ailm.android.runtime.CoreE08RasterWitness
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.StandaloneRuntime
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import kotlin.math.sqrt

/** Small selective learned image-role readout; reuses actual E08 acquired
 * image embeddings. No source-folder labels, pseudo-labels, rendering
 * heuristic, or independent image acquisition/encoder. Exact owner review
 * remains the only supervision. Failure to qualify is category abstention,
 * never an identity-filing prohibition. */
internal object NexusE08CategoryReadout {
    private const val schema="nexus.e08-reviewed-media-role/1"
    private val p=NexusCorpusProtocol
    private data class Sample(val sha:String,val locations:List<String>,val raster:String?,val vector:DoubleArray,val label:String)
    private data class Group(val key:String,val vectors:List<Sample>,val label:String)
    private data class Model(val weights:DoubleArray,val bias:Double,val margin:Double) {
        fun score(v:DoubleArray):Double?{
            if(v.size!=weights.size)return null
            return v.indices.sumOf{v[it]*weights[it]}+bias
        }
        fun predict(v:DoubleArray):String?=score(v)?.let{
            if(it>margin)"artwork" else if(it< -margin)"cosplay" else null
        }
    }
    private data class Cache(val producer:String,val account:String,val model:Model?)
    private var cache:Cache?=null
    @Synchronized fun invalidate(){cache=null}
    private fun producer(ref:CoreOwnerArtworkAnalysis.Ref)=ref.edition+":"+ref.authority
    private fun vector(a:JSONArray?):DoubleArray?{
        if(a==null||a.length()==0)return null
        val v=DoubleArray(a.length()){a.getDouble(it)}
        val n=sqrt(v.sumOf{it*it})
        if(!n.isFinite()||n<=0.0)return null
        return DoubleArray(v.size){v[it]/n}
    }
    private fun dir(c:Context,ref:CoreOwnerArtworkAnalysis.Ref,account:String,create:Boolean):File{
        val result=File(c.noBackupFilesDir.canonicalFile,"nexus-e08-category/"+p.digest(producer(ref)+":"+account))
        require(result.canonicalFile==result)
        if(create)require(result.isDirectory||result.mkdirs()||result.isDirectory)
        return result
    }
    /** Input is supplied by Core's verified native result/retained evidence,
     * not caller-authored embeddings. Only actively corrected sources incur
     * durable feature retention or rebuild the readout. */
    @Synchronized fun observe(c:Context,pin:StandaloneRuntime.NexusRatingSource,ref:CoreOwnerArtworkAnalysis.Ref,
                              raw:String):String?{
        val scope=NexusArtworkCategoryEvidence.scope(pin)?:return null
        val sha=scope.getString("sha256");val account=scope.getString("account")
        val evidence=JSONObject(raw)
        val original=evidence.optJSONObject("original")?:return null
        if(evidence.optString("schema")!="nexus.core-native-recognition/1"||
            original.optString("sha256")!=sha||original.optLong("size",-1)!=scope.getLong("bytes"))return null
        val witness=evidence.optJSONObject("checkpoint")?:return null
        if(witness.optString("task")!=evidence.optString("task")||witness.optString("checkpoint").isBlank()||
            !witness.optBoolean("recoveredActualBytes")||witness.opt("newExecution")!=false)return null
        val features=evidence.optJSONObject("learnedFeatures")?.takeIf{it.optBoolean("learningAllowed")}?:return null
        val v=vector(features.optJSONArray("image"))?:return null
        val category=NexusArtworkCategoryEvidence.reviewed(c,scope)
        if(category!=null){
            val location=pin.remoteId?.toString()?:return null
            val file=AtomicFile(File(dir(c,ref,account,true),p.digest(scope)+".signed"))
            val old=NexusPhoneReview.load(file)
            val locations=linkedSetOf(location)
            old?.optJSONArray("locations")?.let{a->for(i in 0 until a.length())locations.add(a.getString(i))}
            val row=JSONObject().put("schema",schema).put("producer",producer(ref)).put("scope",scope)
                .put("locations",JSONArray(locations.sorted())).put("raster",CoreE08RasterWitness.key(evidence.optJSONObject("decodedRasterWitness"),sha)?:JSONObject.NULL)
                .put("embedding",features.getJSONArray("image"))
                .put("sourceWitness",old?.optString("sourceWitness")?.takeIf{it.isNotBlank()}?:p.digest(witness))
            if(old==null||!p.same(old,row)){NexusPhoneReview.save(file,row);cache=null}
            return category
        }
        val model=cache?.takeIf{it.producer==producer(ref)&&it.account==account}
            ?:Cache(producer(ref),account,fit(c,ref,account)).also{cache=it}
        return model.model?.predict(v)
    }
    private fun fit(c:Context,ref:CoreOwnerArtworkAnalysis.Ref,account:String):Model?{
        val files=dir(c,ref,account,false).listFiles()?.filter{it.name.endsWith(".signed")||it.name.endsWith(".signed.bak")}
            ?.map{it.name.removeSuffix(".bak") }?.distinct()?.sorted().orEmpty()
        val samples=files.mapNotNull{name->
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            val row=NexusPhoneReview.load(AtomicFile(File(dir(c,ref,account,false),name)))?:return@mapNotNull null
            val scope=row.getJSONObject("scope")
            require(row.getString("schema")==schema&&row.getString("producer")==producer(ref)&&
                scope.getString("account")==account&&name==p.digest(scope)+".signed"&&p.sha.matches(row.getString("sourceWitness")))
            val label=NexusArtworkCategoryEvidence.reviewed(c,scope)?:return@mapNotNull null
            val v=vector(row.getJSONArray("embedding"))?:return@mapNotNull null
            val loc=row.getJSONArray("locations");Sample(scope.getString("sha256"),(0 until loc.length()).map(loc::getString),row.optString("raster").takeUnless{row.isNull("raster")},v,label)
        }
        if(samples.isEmpty()||samples.any{it.vector.size!=samples.first().vector.size})return null
        // Disjoint connected groups: same observed remote object (including
        // revisions), exact decoded raster, or identical numerical input.
        val parent=IntArray(samples.size){it}
        fun root(i:Int):Int{var x=i;while(parent[x]!=x)x=parent[x];return x}
        val seen=hashMapOf<String,Int>()
        for((i,s) in samples.withIndex()){
            val keys=s.locations.map{"location:"+it}+listOfNotNull(s.raster?.let{"raster:"+it},
                "features:"+p.digest(JSONArray(s.vector.toList()).toString()))
            for(k in keys){val earlier=seen.putIfAbsent(k,i)?:continue;parent[root(i)]=root(earlier)}
        }
        val groups=samples.indices.groupBy(::root).values.mapNotNull{indices->
            val rows=indices.map(samples::get)
            val label=rows.map{it.label}.distinct().singleOrNull()?:return@mapNotNull null
            Group(rows.minOf{it.sha},rows,label)
        }
        fun split(group:Group)=p.digest("e08-media-role/1:"+group.key).substring(0,8).toLong(16)%10
        val train=groups.filter{split(it)<6}
        val cal=groups.filter{split(it) in 6..7}
        val sealed=groups.filter{split(it)>=8}
        // Balanced group centroids give equal influence to each original
        // group and each class; no large numerical graph or optimizer.
        fun centroid(label:String):DoubleArray?{
            val rows=train.filter{it.label==label}
            if(rows.size<2)return null
            return DoubleArray(samples.first().vector.size){d->rows.map{g->g.vectors.map{it.vector[d]}.average()}.average()}
        }
        val a=centroid("artwork")?:return null;val b=centroid("cosplay")?:return null
        val w=DoubleArray(a.size){a[it]-b[it]};val bias=-0.5*a.indices.sumOf{w[it]*(a[it]+b[it])}
        val candidate=Model(w,bias,0.0)
        // Frozen margin excludes every erroneous calibration-group score.
        // Each group counts once, and must agree across all its observations.
        fun scores(g:Group)=g.vectors.map{checkNotNull(candidate.score(it.vector))}
        val mistakes=cal.flatMap{g->scores(g).filter{if(g.label=="artwork")it<=0 else it>=0}}
        val margin=mistakes.maxOfOrNull{kotlin.math.abs(it)}?:0.0
        val frozen=Model(w,bias,margin)
        fun validate(rows:List<Group>):Boolean{
            val decisions=rows.mapNotNull{g->
                val votes=g.vectors.map{frozen.predict(it.vector)}.distinct()
                val choice=votes.singleOrNull()?:return@mapNotNull null
                choice to g.label
            }
            // One-sided exact binomial lower bound (95% confidence,
            // 90% precision) with no observed errors: 0.05^(1/n).
            // Both classes must independently meet it on untouched groups.
            return listOf("artwork","cosplay").all{label->
                val emitted=decisions.filter{it.first==label}
                emitted.isNotEmpty()&&emitted.all{it.second==label}&&
                    Math.pow(0.05,1.0/emitted.size)>=0.90
            }
        }
        return frozen.takeIf{validate(cal)&&validate(sealed)}
    }
}
