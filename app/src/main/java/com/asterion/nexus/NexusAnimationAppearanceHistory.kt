package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.io.File

/** Sparse actual appearance exemplars, never a hidden-surface or identity
 * classifier. Opacity-weighted material observations select earlier
 * *consumed source planes* useful when their appearance is missing now.
 * Stored bytes retain their exact resolution; bins only index retrieval. */
internal class NexusAnimationAppearanceHistory(private val stride:Int,private val allowance:Long,private val width:Int,
    private val backing:Backing?=null){
    /** Private attempt staging, not another retained original. The retained
     * directory already carries cross-cut proofs; dropping a stage may never
     * remove an earlier revision or a content-addressed retained exemplar. */
    internal class Backing(val stage:File,val retained:File,val canStore:(File,Long)->Boolean,
                           val write:(File,ByteArray)->Unit=NexusAnimationTakes::write){
        fun place(sha:String,bytes:ByteArray):File?{
            val permanent=File(retained,sha)
            if(permanent.exists()){NexusAnimationTakes.requireSame(permanent,bytes);return permanent}
            val path=File(stage,sha)
            if(!path.exists()&&!canStore(stage,bytes.size.toLong()))return null
            write(path,bytes);return path
        }
        fun discard(path:File?){if(path!=null&&path.parentFile==stage){require(path.canonicalFile==path);path.delete()}}
        fun reclaim(){stage.listFiles()?.filter{NexusCorpusProtocol.sha.matches(it.name)}?.forEach{discard(it)}}
    }
    companion object{
        const val SCHEMA="e04.observed-source-plane-appearance-history/1"
        private const val MATERIAL_BINS=2048
        private const val CELLS=4
        private const val SPATIAL_BINS=CELLS*CELLS*64*4
        private const val BINS=MATERIAL_BINS+SPATIAL_BINS
        internal fun signature(bytes:ByteArray,start:Int,length:Int,width:Int,check:()->Unit={}):LongArray{
            require(start>=0&&length>0&&length%4==0&&width>0&&length/4%width==0&&start<=bytes.size-length)
            val counts=LongArray(BINS)
            for(i in start until start+length step 4){
                if((i-start)%65536==0)check()
                val a=bytes[i+3].toInt() and 255
                if(a==0)continue
                val r=(bytes[i].toInt() and 255) ushr 5
                val g=(bytes[i+1].toInt() and 255) ushr 5
                val b=(bytes[i+2].toInt() and 255) ushr 5
                val local=(i-start)/4
                fun difference(at:Int):Int{
                    if((bytes[at+3].toInt() and 255)==0)return 0
                    var d=0
                    for(k in 0..2)d=maxOf(d,kotlin.math.abs((bytes[i+k].toInt() and 255)-(bytes[at+k].toInt() and 255)))
                    return d
                }
                val dx=if(local%width+1<width)difference(i+4)else 0
                val dy=if(local+width<length/4)difference(i+width*4)else 0
                val contrast=maxOf(dx,dy)
                val detail=when{contrast<12->0;contrast<48->1;contrast<96->2;else->3}
                counts[((r*8+g)*8+b)*4+detail]+=a
                // The same colours and aggregate contrast can describe different
                // anatomy, orientation, occlusion boundaries or newly revealed
                // surfaces. Index coarse position plus actual edge orientation
                // separately; preserve the full exact frame for learned recall.
                val x=(local%width).toLong()*CELLS/width
                val height=length/4/width
                val y=(local/width).toLong()*CELLS/height
                val cell=(y*CELLS+x).toInt()
                val orientation=when{contrast<12->0;dx>dy*2->1;dy>dx*2->2;else->3}
                val material=((r/2)*4+(g/2))*4+b/2
                counts[MATERIAL_BINS+(cell*64+material)*4+orientation]+=a
            }
            return counts
        }
        private fun hex(bytes:ByteArray):String{
            val alphabet="0123456789abcdef";val out=CharArray(Math.multiplyExact(bytes.size,2))
            for(i in bytes.indices){val value=bytes[i].toInt() and 255;out[i*2]=alphabet[value ushr 4];out[i*2+1]=alphabet[value and 15]};return String(out)
        }
        private fun digest(bytes:ByteArray,start:Int=0,length:Int=bytes.size)=hex(MessageDigest.getInstance("SHA-256").apply{update(bytes,start,length)}.digest())
    }
    data class Frame(val index:Int,val rgba:ByteArray?,val sha:String,val support:LongArray,val path:File?=null)
    private val pool=ArrayList<Frame>()
    private val metadataCost=BINS*8L+256L
    private val pageCost=Math.addExact(stride.toLong(),metadataCost)
    private val residentCost=if(backing==null)pageCost else metadataCost
    fun finish(){clear();backing?.reclaim()}
    private var last=-1
    private var lastSupport:LongArray?=null;private var penultimateSupport:LongArray?=null
    private var lastPin:String?=null;private var penultimatePin:String?=null
    private var openingBytes:ByteArray?=null;private var openingSupport:LongArray?=null
    fun clear(){pool.forEach{backing?.discard(it.path)};pool.clear();last=-1;lastSupport=null;penultimateSupport=null;lastPin=null;penultimatePin=null;openingBytes=null;openingSupport=null}
    /** Bind only exact emitted pixels. Already seen appearances don't cause
     * repeated copies or extra learned-context evaluation. */
    fun observe(bytes:ByteArray,first:Int,check:()->Unit={}){
        require(bytes.isNotEmpty()&&bytes.size%stride==0&&first>last)
        for(i in 0 until bytes.size/stride){
            val index=Math.addExact(first,i);check();val start=i*stride
            val support=signature(bytes,start,stride,width,check);val pinned=digest(bytes,start,stride)
            penultimateSupport=if(index==last+1)lastSupport else null
            penultimatePin=if(index==last+1)lastPin else null
            lastSupport=support;lastPin=pinned;last=index
            if(allowance<residentCost)continue
            val best=LongArray(BINS);for(row in pool)for(bin in best.indices)best[bin]=maxOf(best[bin],row.support[bin])
            if(best.indices.none{support[it]>best[it]})continue
            val data=bytes.copyOfRange(start,start+stride)
            if(pool.any{it.sha==pinned})continue
            val path=if(backing==null)null else backing.place(pinned,data)?:continue
            val row=Frame(index,if(path==null)data else null,pinned,support,path)
            pool.add(row);trim()
        }
    }
    private fun trim(){
        while(pool.size>1||pool.size.toLong()>allowance/residentCost){
            // Remove the least unique material contributor under the actual
            // byte grant, not a fixed frame-count or duration ceiling.
            val first=LongArray(BINS);val second=LongArray(BINS);val owners=IntArray(BINS){-1}
            for((i,row)in pool.withIndex())for(bin in first.indices){
                val value=row.support[bin]
                if(value>first[bin]){second[bin]=first[bin];first[bin]=value;owners[bin]=i}
                else if(value>second[bin])second[bin]=value
            }
            val contribution=LongArray(pool.size)
            for(bin in first.indices)if(owners[bin]>=0)contribution[owners[bin]]+=first[bin]-second[bin]
            val drop=pool.indices.minWith(compareBy<Int>{contribution[it]}.thenBy{pool[it].index})
            if(contribution[drop]>0&&pool.size.toLong()<=allowance/residentCost)break
            val removed=pool.removeAt(drop);backing?.discard(removed.path)
        }
    }
    /** Prefer actual earlier support missing from the opening and recent
     * two frames. Each selected page adds distinct remaining evidence. */
    fun request(before:Int,opening:ByteArray?,previous:ByteArray?,budget:Long,check:()->Unit={}):JSONObject?{
        if(pool.isEmpty()||budget<pageCost||before<=0)return null
        val covered=LongArray(BINS)
        fun incorporate(sig:LongArray){for(bin in covered.indices)covered[bin]=maxOf(covered[bin],sig[bin])}
        opening?.let{if(openingBytes!==it){openingBytes=it;openingSupport=signature(it,0,stride,width,check)};incorporate(checkNotNull(openingSupport))}
        previous?.let{
            require(it.size==stride*2)
            val a=if(before==last+1&&digest(it,0,stride)==penultimatePin)penultimateSupport else null
            val z=if(before==last+1&&digest(it,stride,stride)==lastPin)lastSupport else null
            incorporate(a?:signature(it,0,stride,width,check));incorporate(z?:signature(it,stride,stride,width,check))
        }
        val rows=JSONArray();val remaining=pool.filter{it.index<before}.toMutableList()
        // Hex plus JSON and decoded native data are actual simultaneous
        // allocations. Treat them as a resource-dependent page grant.
        val cost=Math.multiplyExact(pageCost,4L)
        var available=budget
        while(remaining.isNotEmpty()&&available>=cost){
            check()
            fun benefit(row:Frame):Long=covered.indices.sumOf{bin->(row.support[bin]-covered[bin]).coerceAtLeast(0)}
            val row=remaining.maxWith(compareBy<Frame>{benefit(it)}.thenBy{it.index})
            if(benefit(row)<=0)break
            remaining.remove(row)
            for(bin in covered.indices)covered[bin]=maxOf(covered[bin],row.support[bin])
            rows.put(JSONObject().put("sourceFrame",row.index).put("sha256",row.sha)
                .put("rgba",hex(bytes(row))))
            available-=cost
        }
        return if(rows.length()==0)null else JSONObject().put("schema",SCHEMA).put("consumedBefore",before).put("frames",rows)
    }
    private fun bytes(row:Frame):ByteArray=row.rgba?:checkNotNull(row.path).let{path->
        require(path.canonicalFile==path&&path.isFile&&path.length()==stride.toLong())
        path.readBytes().also{require(digest(it)==row.sha)}
    }
    fun snapshot(write:(String,ByteArray)->Unit):JSONArray=JSONArray(pool.sortedBy{it.index}.map{row->
        write(row.sha,bytes(row))
        JSONObject().put("sourceFrame",row.index).put("sha256",row.sha).put("bytes",stride)
    })
    fun restore(rows:JSONArray,before:Int,read:(String)->ByteArray,check:()->Unit={}){
        clear()
        for(i in 0 until rows.length()){
            check();val row=rows.getJSONObject(i);val index=row.getInt("sourceFrame");val sha=row.getString("sha256")
            require(index in 0 until before&&index>last&&row.getInt("bytes")==stride)
            val bytes=read(sha);require(bytes.size==stride&&digest(bytes)==sha)
            observe(bytes,index,check)
        }
    }
}
