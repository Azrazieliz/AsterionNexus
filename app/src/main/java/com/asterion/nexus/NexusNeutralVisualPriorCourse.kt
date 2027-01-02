package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A small independent learned pixel reconstruction component. Its exact
 * source statistics, parameters and independent evaluation remain separate
 * from the native visual executable's full synthesis and artistic approval.
 * One original is processed per retained checkpoint. */
internal object NexusNeutralVisualPriorCourse {
    private const val SCHEMA="nexus.neutral-visual-prior-course/1"
    private const val APERTURE=256
    private val p=NexusCorpusProtocol
    private val roles=listOf("construction","development","sealed")
    private data class Member(val source:NexusNeutralVisualDataset.Source,val role:String){
        fun wire()=JSONObject().put("sha256",source.sha).put("family",source.familyGroup()).put("role",role)
    }
    private fun memberRoster(c:Context,profile:String,bindings:Map<String,JSONObject>,signal:CancellationSignal):List<Member>{
        require(bindings.keys==roles.toSet())
        val sources=NexusNeutralVisualDataset.sources(c,profile).associateBy{it.sha}
        val roster=mutableListOf<Member>()
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            for(role in roles){
                val b=bindings.getValue(role);val inventory=b.getString("inventoryId");val snapshot=b.getString("snapshotId")
                val observed=store.requireObservedAdmission(client,inventory,snapshot)
                require(observed.getString("digest")==b.getString("selectionDigest")&&observed.getString("revision")==b.getString("snapshotRevision")&&observed.getLong("count")==b.getLong("selectionCount")&&
                    observed.getJSONObject("artworkPartition").getString("role")==role)
                var cursor=0L;val count=b.getLong("selectionCount");require(count>0)
                while(cursor<count){signal.throwIfCanceled();val row=store.selectedAssets(inventory,snapshot,cursor,1).getJSONObject(0);cursor++
                    val source=sources.getValue(row.getString("originalSha256"));require(row.getLong("originalBytes")==source.bytes)
                    roster.add(Member(source,role))
                }
            }
        }}
        require(roster.map{it.source.sha}.toSet()==sources.keys&&roster.size==sources.size)
        require(roster.groupBy{it.source.familyGroup()}.values.all{members->members.map{it.role}.distinct().size==1})
        return roster.sortedWith(compareBy<Member>{roles.indexOf(it.role)}.thenBy{it.source.sha})
    }
    private fun raster(bitmap:Bitmap,signal:CancellationSignal):ByteArray{
        val w=bitmap.width;val h=bitmap.height;val data=ByteArray(Math.multiplyExact(Math.multiplyExact(w,h),4));val row=IntArray(w)
        for(y in 0 until h){signal.throwIfCanceled();bitmap.getPixels(row,0,w,0,y,w,1);for(x in 0 until w){val v=row[x];val i=(y*w+x)*4
            data[i]=(v shr 16).toByte();data[i+1]=(v shr 8).toByte();data[i+2]=v.toByte();data[i+3]=(v ushr 24).toByte()}}
        return data
    }
    /** Coarse initial spatial study: actual native-resolution corner/edge/
     * centre strata and one aspect-preserving overview; no entire-source
     * reconstruction or exhaustive professional detail claim. Identical
     * windows of small originals are learned once. */
    @Suppress("DEPRECATION")
    private fun study(file:File,signal:CancellationSignal,consume:(String,ByteArray,Int,Int)->Unit){
        val decoder=checkNotNull(BitmapRegionDecoder.newInstance(file.path,false))
        val w=decoder.width;val h=decoder.height
        try{
            val dw=minOf(w,APERTURE);val dh=minOf(h,APERTURE)
            for(y in listOf(0,(h-dh)/2,h-dh).distinct())for(x in listOf(0,(w-dw)/2,w-dw).distinct()){
                signal.throwIfCanceled();val bm=checkNotNull(decoder.decodeRegion(Rect(x,y,x+dw,y+dh),BitmapFactory.Options().apply{inScaled=false;inPremultiplied=false;inPreferredConfig=Bitmap.Config.ARGB_8888}))
                try{require(bm.width==dw&&bm.height==dh);consume(if(w==dw&&h==dh)"whole-native" else "detail",raster(bm,signal),dw,dh)}finally{bm.recycle()}
            }
        }finally{decoder.recycle()}
        if(w<=APERTURE&&h<=APERTURE)return
        val (ow,oh)=NexusArtworkPackedHeldoutMetrics.fitOverview(w,h,APERTURE,APERTURE)
        val sample=Integer.highestOneBit(maxOf(1,w/ow,h/oh))
        val bm=checkNotNull(BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inScaled=false;inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888}))
        var scaled:Bitmap?=null
        try{val image=if(bm.width==ow&&bm.height==oh)bm else Bitmap.createScaledBitmap(bm,ow,oh,true).also{scaled=it};consume("overview",raster(image,signal),ow,oh)}
        finally{scaled?.takeIf{it!==bm}?.recycle();bm.recycle()}
    }
    private fun exact(c:Context,source:NexusNeutralVisualDataset.Source):File{
        val registry=NexusRegistry(c);val item=checkNotNull(registry.findSourceIdentity(NexusNeutralVisualDataset.KIND,"device",source.identity()))
        require(item.sha256==source.sha&&item.length==source.bytes&&item.mime==source.mime&&registry.verifyOriginal(item))
        return registry.original(item)
    }
    /** Returns true while a real additional source checkpoint remains. The
     * signed parent row commits each completed original and never exposes a
     * partially fitted model. The same source cannot enter two roles. */
    fun step(c:Context,profile:String,population:JSONObject,bindings:Map<String,JSONObject>,row:JSONObject,signal:CancellationSignal,current:()->Unit,record:(String,String)->Unit):Boolean{
        val roster=memberRoster(c,profile,bindings,signal);val rosterWire=JSONArray(roster.map{it.wire()})
        val identity=JSONObject().put("corpus",NexusNeutralVisualDataset.SHA).put("population",p.digest(population)).put("profile",profile).put("roster",rosterWire)
        val state=row.optJSONObject("learnedVisualPrior")?:JSONObject().put("schema",SCHEMA).put("identity",identity).put("statistics",JSONArray()).put("observations",JSONArray()).also{row.put("learnedVisualPrior",it)}
        require(state.getString("schema")==SCHEMA&&p.same(state.getJSONObject("identity"),identity))
        if(state.optBoolean("finished"))return false
        val stats=state.getJSONArray("statistics");val observations=state.getJSONArray("observations")
        val fitting=roster.filter{it.role=="construction"};val held=roster.filter{it.role!="construction"}
        fun finish(message:String,qualified:Boolean){current();state.put("finished",true).put("qualified",qualified).put("professionalArtisticCompetenceEstablished",false);record("preparing",message)}
        if(fitting.map{it.source.familyGroup()}.distinct().size<2){finish("Independent source grouping cannot fit a local visual prior; full native visual acquisition remains eligible.",false);return false}
        require(stats.length()<=fitting.size&&observations.length()<=held.size)
        for(i in 0 until stats.length())require(stats.getJSONObject(i).getString("sha256")==fitting[i].source.sha)
        for(i in 0 until observations.length())require(observations.getJSONObject(i).getString("sha256")==held[i].source.sha)
        var lastCheck=android.os.SystemClock.elapsedRealtime()
        fun check(){signal.throwIfCanceled();val now=android.os.SystemClock.elapsedRealtime()
            if(now-lastCheck>=500){current();lastCheck=now}}
        if(stats.length()<fitting.size){
            val member=fitting[stats.length()];val total=NexusLearnedVisualPrior.Stats()
            study(exact(c,member.source),signal){_,rgba,w,h->total.add(NexusLearnedVisualPrior.observe(rgba,w,h,2,::check))}
            current();stats.put(member.wire().put("sourceStatistics",total.wire()));record("preparing","Learned the local visual source statistics from "+member.source.work);return true
        }
        val model=state.optJSONObject("model")?.let{NexusLearnedVisualPrior.Model.open(it)}?:run{
            val byFamily=fitting.indices.groupBy{fitting[it].source.familyGroup()}
            val fitted=NexusLearnedVisualPrior.fit(byFamily.values.map{indices->NexusLearnedVisualPrior.Stats().also{total->indices.forEach{i->total.add(NexusLearnedVisualPrior.Stats.open(stats.getJSONObject(i).getJSONObject("sourceStatistics")))}}},::check)
            if(fitted==null){finish("Independent construction-family contrasts did not yield a local prior; no learned parameters were admitted.",false);return false}
            current();state.put("model",fitted.wire());record("preparing","Fitted source-family-separated local visual parameters; independent evaluation remains required.");return true
        }
        if(observations.length()<held.size){
            val member=held[observations.length()];val total=NexusLearnedVisualPrior.Observation()
            val scales=linkedMapOf<String,NexusLearnedVisualPrior.Observation>()
            study(exact(c,member.source),signal){scale,rgba,w,h->
                val observed=NexusLearnedVisualPrior.evaluate(rgba,w,h,model,::check)
                total.add(observed);scales.getOrPut(scale){NexusLearnedVisualPrior.Observation()}.add(observed)}
            val byScale=JSONObject();for((scale,observed) in scales)byScale.put(scale,observed.wire())
            current();observations.put(member.wire().put("observation",total.wire()).put("scales",byScale));record("preparing","Evaluated learned local reconstruction on independent "+member.role+" original.");return true
        }
        // Preserve historical aggregate-only observations, but do not
        // allow a new cross-scale qualification to be inferred from them.
        // A genuine independent gain on one scale cannot conceal a loss on
        // another (e.g. native small detail vs the whole composition).
        val qualified=observations.length()>0&&(0 until observations.length()).all{i->
            val original=observations.getJSONObject(i);val scales=original.optJSONObject("scales")
            scales!=null&&NexusLearnedVisualPrior.qualifiedScales(NexusLearnedVisualPrior.Observation.open(original.getJSONObject("observation")),
                scales.keys().asSequence().associateWith{NexusLearnedVisualPrior.Observation.open(scales.getJSONObject(it))})
        }
        finish(if(qualified)"Independent source originals improved local reconstruction. Full native creation and artistic qualification remain separate." else "Independent local visual prior did not pass all sources. No regression was admitted.",qualified)
        return false
    }
}
