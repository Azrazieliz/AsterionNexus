package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.UUID

/** Actual ordered byte-token evidence. Prefix is earlier source text, target
 * is its following literal, never a manufactured plot or entailment label. */
internal object NexusWritingLibrarySamples {
    private val p=NexusCorpusProtocol
    const val ASSET="asterion/writing-library-graphs-v1.json"
    const val ASSET_SHA="5df3ab991b71232b100f201f50dd6e6594ee1101bf0fd82c15c2726526b84f0f"
    const val STAGE="writing.library-continuation"
    const val STEPS=16
    const val CHECKPOINT=4
    const val PREFIX=1024
    const val TARGET=256
    data class Window(val start:Long,val offset:Long,val prefix:ByteArray,val target:ByteArray,val end:Boolean){
        init{require(start>=0&&(offset>start||offset==0L&&start==0L)&&prefix.size.toLong()==offset-start&&prefix.size<=PREFIX-2&&target.isNotEmpty()&&target.size<=TARGET-2)}
        val next get()=Math.addExact(offset,target.size.toLong())
        fun evidence(sha:String,projection:String)=JSONObject().put("originalSha256",sha).put("projectionSha256",projection)
            .put("prefixStart",start).put("targetStart",offset).put("targetEnd",next).put("prefixSha256",p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(prefix)))
            .put("targetSha256",p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(target))).put("endOfWork",end)
            .apply{if(offset==0L)put("openingOfWork",true)}
        private fun tokens(bytes:ByteArray)=bytes.map{(it.toInt() and 255)+8}
        private fun tensor(n:Int,values:List<Int>,target:Boolean=false)=JSONObject().put("shape",JSONArray(listOf(1,n)))
            .put("dtype",if(target)"f32le" else "int32").put("values",JSONArray(List(n){i->values.getOrNull(i)?:if(target)-100 else 0}))
        fun fields():JSONObject{
            val source=tokens(prefix);val next=tokens(target)
            return JSONObject().put("brief_tokens",tensor(PREFIX,(if(start==0L)listOf(1)else emptyList())+source))
                .put("tokens",tensor(TARGET,listOf(1)+next)).put("targets",tensor(TARGET,next+(if(end)listOf(2)else emptyList()),true))
        }
    }
    private fun continuation(value:Int)=value and 0xc0==0x80
    private fun get(file:RandomAccessFile,offset:Long):Int{file.seek(offset);return file.readUnsignedByte()}
    fun windows(file:RandomAccessFile,from:Long,includeOpening:Boolean=true,check:()->Unit):List<Window>{
        val length=file.length();require(length>=1&&from in 0 until length)
        var cursor=if(from==0L&&!includeOpening)1L else from
        // The entire unchanging original is opened, but only actual adjacent
        // Unicode-boundary windows enter the bounded numerical slice.
        if(from==0L&&!includeOpening){while(cursor<length&&continuation(get(file,cursor)))cursor++}
        if(cursor==length)return emptyList()
        require(!continuation(get(file,cursor)))
        val result=ArrayList<Window>()
        repeat(STEPS){
            check();if(cursor>=length)return@repeat
            var start=maxOf(0L,cursor-(PREFIX-2));while(start<cursor&&continuation(get(file,start)))start++
            var end=minOf(length,cursor+(TARGET-2));while(end>cursor&&end<length&&continuation(get(file,end)))end--
            require(end>cursor&&(start<cursor||start==0L&&cursor==0L))
            fun read(at:Long,until:Long)=ByteArray((until-at).toInt()).also{file.seek(at);file.readFully(it)}
            result.add(Window(start,cursor,read(start,cursor),read(cursor,end),end==length));cursor=end
        }
        return result
    }
    fun job(binding:String):String{
        val raw=ByteArray(16){i->binding.substring(i*2,i*2+2).toInt(16).toByte()};raw[6]=((raw[6].toInt() and 15) or 64).toByte();raw[8]=((raw[8].toInt() and 63) or 128).toByte()
        return ByteBuffer.wrap(raw).run{UUID(long,long).toString()}
    }
    private fun template(asset:ByteArray,graph:NexusWritingGraphProfiles):JSONObject{
        require(asset.size==graph.libraryBytes&&p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(asset))==graph.librarySha)
        return JSONObject(String(asset,Charsets.UTF_8))
    }
    private fun plan(template:JSONObject,seed:Long)=JSONObject().put("steps",STEPS).put("checkpoint_every",CHECKPOINT).put("seed",seed)
        .put("learning_rate",.001).put("weight_decay",.01).put("gradient_clip",1).put("maximum_sample_bytes",1 shl 20)
        .put("device","cpu").put("stages",template.getJSONArray("stages"))
    /** Same exact canonical identity used by the retained native Writer
     * parent, excluding only the already normalized seed/device. */
    fun topology(asset:ByteArray,graph:NexusWritingGraphProfiles):String{
        val template=template(asset,graph);val arch=template.getJSONObject("architecture")
        return p.digest(JSONObject().put("parameters",arch.getJSONObject("parameters")).put("programs",arch.getJSONObject("programs"))
            .put("boundaries",arch.getJSONObject("boundaries")).put("acquisition",plan(template,0).apply{remove("seed")}))
    }
    fun request(asset:ByteArray,job:String,binding:String,sha:String,projection:String,windows:List<Window>,maximum:Long,parent:JSONObject?,
                graph:NexusWritingGraphProfiles=NexusWritingGraphProfiles.LEGACY):JSONObject{
        require(asset.size==graph.libraryBytes&&p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(asset))==graph.librarySha&&windows.isNotEmpty()&&windows.size<=STEPS)
        require(windows.zipWithNext().all{(a,b)->a.next==b.offset}&&p.sha.matches(sha)&&p.sha.matches(projection))
        val template=template(asset,graph);val arch=template.getJSONObject("architecture")
        val source=arch.getJSONObject("source").put("approvalBinding",binding).put("literalWindows",JSONArray(windows.map{it.evidence(sha,projection)}))
        parent?.let{source.put("componentWritingParent",it)}
        val samples=JSONArray(windows.map{w->JSONObject().put("stage","stage-0").put("evidence",JSONArray().put(sha)).put("fields",w.fields())})
        val plan=plan(template,binding.take(12).toLong(16))
        return JSONObject().put("schema","asterion.initial-native-acquisition/1").put("job",job).put("profile","E07")
            .put("authority",JSONObject().put("partition","construction").put("learningAllowed",true).put("sealedTruth",false).put("originals",JSONArray().put(sha)).put("maximumStorageBytes",maximum))
            .put("proposal",JSONObject().put("architecture",arch).put("acquisition",plan)).put("samples",samples)
    }
}
