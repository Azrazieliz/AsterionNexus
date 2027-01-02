package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Owner-selected original custody and acquired reference observations.
 * Originals are never treated as K01 identity, preference feedback or
 * training. Each image is re-opened exactly; only one projected raster and
 * its acquired channel moments are resident at a time.
 */
internal object NexusArtworkOwnerReferences {
    private val p=NexusCorpusProtocol
    const val ENCODE="asterion.artwork-owner-reference-encoder/2"
    const val BANK="asterion.artwork-owner-reference-bank/2"
    const val LAYOUT="asterion.artwork-owner-layout/1"
    const val REGION_LEGACY="asterion.artwork-owner-feature-regions/1"
    const val REGION_SUPPORTED="asterion.artwork-owner-feature-regions/2"
    data class Prepared(val bank:JSONObject,val layout:JSONObject?,val sourceRoster:String,val receiptRoster:String)
    internal class Moments(channels:Int){
        init{require(channels>0)}
        private val means=DoubleArray(channels);private val squareMeans=DoubleArray(channels)
        var count=0L;private set
        fun add(mean:JSONArray,square:JSONArray){
            require(mean.length()==means.size&&square.length()==squareMeans.size)
            val next=Math.addExact(count,1L)
            for(k in means.indices){val m=mean.getDouble(k);val q=square.getDouble(k)
                require(m.isFinite()&&q.isFinite()&&q>=0.0&&q+1e-8>=m*m)}
            for(k in means.indices){
                val m=mean.getDouble(k);val q=square.getDouble(k)
                means[k]+=(m-means[k])/next.toDouble()
                squareMeans[k]+=(q-squareMeans[k])/next.toDouble()
            }
            count=next
        }
        fun mean()=JSONArray(means.toList())
        fun squareMean()=JSONArray(squareMeans.toList())
    }
    internal class RegionMoments(private val channels:Int){
        private data class Region(val moments:Moments,val minimum:DoubleArray,val maximum:DoubleArray)
        private val rows=sortedMapOf<Int,Region>()
        private var bits:Int?=null
        private var schema:String?=null
        private var sources=0L
        fun add(region:JSONObject) {
            val observedSchema=region.getString("schema")
            require(observedSchema in setOf(REGION_LEGACY,REGION_SUPPORTED)&&(schema==null||schema==observedSchema))
            schema=observedSchema
            val width=region.getInt("bits")
            require(width in 0..30&&(bits==null||bits==width))
            bits=width
            val entries=region.getJSONArray("rows");val seen=mutableSetOf<Int>()
            for(i in 0 until entries.length()){
                val row=entries.getJSONObject(i);val key=row.getInt("key")
                require(key>=0&&key.toLong()<(1L shl width)&&seen.add(key)&&row.getLong("cells")>0)
                val m=row.getJSONArray("mean");val q=row.getJSONArray("squareMean")
                val r=rows.getOrPut(key){Region(Moments(channels),DoubleArray(channels){Double.POSITIVE_INFINITY},DoubleArray(channels){Double.NEGATIVE_INFINITY})}
                r.moments.add(m,q)
                for(k in 0 until channels){val v=m.getDouble(k);r.minimum[k]=minOf(r.minimum[k],v);r.maximum[k]=maxOf(r.maximum[k],v)}
            }
            sources=Math.addExact(sources,1L)
        }
        fun bank():JSONObject{
            val entries=JSONArray()
            rows.forEach{(key,r)->entries.put(JSONObject().put("key",key).put("sources",r.moments.count)
                .put("mean",r.moments.mean()).put("squareMean",r.moments.squareMean())
                .put("minimumMean",JSONArray(r.minimum.toList())).put("maximumMean",JSONArray(r.maximum.toList())))}
            return JSONObject().put("schema",checkNotNull(schema)).put("bits",checkNotNull(bits))
                .put("sourceCount",sources).put("rows",entries)
        }
    }
    fun manifest(originals:List<E04Original>):String=p.digest(p.canonical(JSONArray(originals.map{it.json()})))
    fun prepare(c:Context,dir:File,originals:List<E04Original>,useLayout:Boolean,
                revision:String,head:String,w:Int,h:Int,signal:CancellationSignal,
                request:(JSONObject)->JSONObject,progress:(String)->Unit):Prepared?{
        if(originals.isEmpty()){require(!useLayout);return null}
        require(originals.distinctBy{it.sha}.size==originals.size)
        val roster=manifest(originals)
        val receiptHashes=JSONArray()
        var nativeShape:JSONArray?=null
        var moments:Moments?=null
        var local:RegionMoments?=null
        var layout:JSONObject?=null
        fun key(item:E04Original)=p.digest(JSONObject().put("schema",ENCODE).put("revision",revision).put("head",head)
            .put("grid",JSONArray(listOf(w,h))).put("original",item.json()))
        fun state(key:String)=AtomicFile(File(dir,"owner-reference-$key.signed"))
        // A course already observed under the earlier feature convention
        // must continue with exactly those signed observations. Never blend
        // incompatible local keys or invalidate a running creation.
        val retainedSchema=originals.mapNotNull{item->
            signal.throwIfCanceled();NexusPhoneReview.load(state(key(item)))?.getJSONObject("observation")
                ?.getJSONObject("featureRegions")?.getString("schema")
        }.distinct()
        require(retainedSchema.size<=1&&retainedSchema.all{it in setOf(REGION_LEGACY,REGION_SUPPORTED)})
        val featureSchema=retainedSchema.singleOrNull()?:REGION_SUPPORTED
        for((index,item) in originals.withIndex()){
            signal.throwIfCanceled()
            val key=key(item)
            val state=state(key)
            val retained=NexusPhoneReview.load(state)
            var raster:ByteArray?=null
            val observed=if(retained!=null){
                if(index!=0||!useLayout)require(E04Original.reopenExact(c,item.sha,item.bytes,signal)==item){"The selected original reference changed"}
                require(retained.getString("key")==key)
                retained.getJSONObject("observation")
            }else{
                progress("Observing original reference ${index+1} of ${originals.size}")
                val raw=item.sample(c,w,h,signal);raster=raw
                val projection=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
                val q=JSONObject().put("mode","artworkOwnerReferenceEncode").put("width",w).put("height",h)
                    .put("originalSha256",item.sha).put("projectionSha256",projection).put("rgba",p.hex(raw))
                if(featureSchema==REGION_SUPPORTED)q.put("featureRegionsSchema",featureSchema)
                request(q).also{
                    require(it.getString("projectionSha256")==projection)
                    require(it.getString("schema")==ENCODE&&it.getString("originalSha256")==item.sha&&
                        it.getString("revision")==revision&&it.getString("artworkHead")==head&&it.getBoolean("actualSourceEncoder")&&
                        !it.getBoolean("canonicalIdentityEstablished"))

                }
            }
            require(observed.getString("schema")==ENCODE&&observed.getString("originalSha256")==item.sha&&
                observed.getString("revision")==revision&&observed.getString("artworkHead")==head&&observed.getBoolean("actualSourceEncoder")&&
                !observed.getBoolean("canonicalIdentityEstablished")&&p.sha.matches(observed.getString("latentSha256"))&&
                p.sha.matches(observed.getString("projectionSha256")))
            val shape=observed.getJSONArray("nativeShape")
            require(shape.length()==4&&shape.getInt(0)==1&&shape.getInt(1)>0&&shape.getInt(2)>0&&shape.getInt(3)>0)
            if(nativeShape==null){nativeShape=shape;moments=Moments(shape.getInt(1));local=RegionMoments(shape.getInt(1))}
            else require(checkNotNull(nativeShape).toString()==shape.toString()){"The acquired reference encoder changed"}
            // Online equal-source means, bounded independently of the
            // number of selected originals and without retaining rasters.
            checkNotNull(moments).add(observed.getJSONArray("channelMean"),observed.getJSONArray("channelSquareMean"))
            require(observed.getJSONObject("featureRegions").getString("schema")==featureSchema)
            checkNotNull(local).add(observed.getJSONObject("featureRegions"))
            if(retained==null)NexusPhoneReview.save(state,JSONObject().put("key",key).put("observation",observed))
            if(index==0&&useLayout){
                val raw=raster?:item.sample(c,w,h,signal)
                require(p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))==observed.getString("projectionSha256"))
                layout=JSONObject().put("schema",LAYOUT).put("originalSha256",item.sha).put("projectionSha256",observed.getString("projectionSha256"))
                    .put("width",w).put("height",h).put("rgba",p.hex(raw))
            }
            receiptHashes.put(p.digest(observed))
        }
        val receipts=p.digest(p.canonical(receiptHashes))
        val bank=JSONObject().put("schema",BANK).put("revision",revision).put("artworkHead",head).put("sourceCount",originals.size)
            .put("sourceRoster",roster).put("receiptRoster",receipts).put("nativeShape",checkNotNull(nativeShape))
            .put("channelMean",checkNotNull(moments).mean()).put("channelSquareMean",checkNotNull(moments).squareMean())
            .put("featureRegions",checkNotNull(local).bank())
        require(checkNotNull(moments).count==originals.size.toLong())
        bank.put("bankId",p.digest(bank))
        return Prepared(bank,layout,roster,receipts)
    }
}
