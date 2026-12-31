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
    const val ENCODE="asterion.artwork-owner-reference-encoder/1"
    const val BANK="asterion.artwork-owner-reference-bank/1"
    const val LAYOUT="asterion.artwork-owner-layout/1"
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
    fun manifest(originals:List<E04Original>):String=p.digest(JSONArray(originals.map{it.json()}))
    fun prepare(c:Context,dir:File,originals:List<E04Original>,useLayout:Boolean,
                revision:String,head:String,w:Int,h:Int,signal:CancellationSignal,
                request:(JSONObject)->JSONObject,progress:(String)->Unit):Prepared?{
        if(originals.isEmpty()){require(!useLayout);return null}
        require(originals.distinctBy{it.sha}.size==originals.size)
        val roster=manifest(originals)
        val receiptHashes=JSONArray()
        var nativeShape:JSONArray?=null
        var moments:Moments?=null
        var layout:JSONObject?=null
        for((index,item) in originals.withIndex()){
            signal.throwIfCanceled()
            val key=p.digest(JSONObject().put("schema",ENCODE).put("revision",revision).put("head",head)
                .put("grid",JSONArray(listOf(w,h))).put("original",item.json()))
            val state=AtomicFile(File(dir,"owner-reference-$key.signed"))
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
            if(nativeShape==null){nativeShape=shape;moments=Moments(shape.getInt(1))}
            else require(checkNotNull(nativeShape).toString()==shape.toString()){"The acquired reference encoder changed"}
            // Online equal-source means, bounded independently of the
            // number of selected originals and without retaining rasters.
            checkNotNull(moments).add(observed.getJSONArray("channelMean"),observed.getJSONArray("channelSquareMean"))
            if(retained==null)NexusPhoneReview.save(state,JSONObject().put("key",key).put("observation",observed))
            if(index==0&&useLayout){
                val raw=raster?:item.sample(c,w,h,signal)
                require(p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))==observed.getString("projectionSha256"))
                layout=JSONObject().put("schema",LAYOUT).put("originalSha256",item.sha).put("projectionSha256",observed.getString("projectionSha256"))
                    .put("width",w).put("height",h).put("rgba",p.hex(raw))
            }
            receiptHashes.put(p.digest(observed))
        }
        val receipts=p.digest(receiptHashes)
        val bank=JSONObject().put("schema",BANK).put("revision",revision).put("artworkHead",head).put("sourceCount",originals.size)
            .put("sourceRoster",roster).put("receiptRoster",receipts).put("nativeShape",checkNotNull(nativeShape))
            .put("channelMean",checkNotNull(moments).mean()).put("channelSquareMean",checkNotNull(moments).squareMean())
        require(checkNotNull(moments).count==originals.size.toLong())
        bank.put("bankId",p.digest(bank))
        return Prepared(bank,layout,roster,receipts)
    }
}
