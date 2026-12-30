package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.Rect
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/** An exact same-original, no-scale raster for native K06. Only one decode
 * tile is resident. The raw staging is app-private, disposable and never
 * part of the signed record; native checks its complete byte digest. */
internal class NexusOriginalMotionRasters private constructor(
    private val lease:NexusPortableStage.Lease,
    private val directory:File,private val ceiling:Long,private val signal:CancellationSignal
):Closeable{
    private var next=0
    private var total=0L
    private var extent:Pair<Int,Int>?=null
    private val rosterFile=File(directory,"motion-roster.ndjson")
    private val rosterHash=MessageDigest.getInstance("SHA-256")
    private var rosterBytes=0L
    private var rosterPin:JSONObject?=null
    override fun close(){lease.close()}
    fun roster():JSONObject{
        rosterPin?.let{return it}
        require(next>=4&&rosterFile.isFile&&rosterFile.length()==rosterBytes)
        RandomAccessFile(rosterFile,"rw").use{it.fd.sync()}
        return JSONObject().put("frames",next).put("bytes",rosterBytes).put("sha256",NexusCorpusProtocol.hex(rosterHash.digest())).put("packMaximum",minOf((ceiling-total).coerceAtLeast(0),NexusPhoneBudget.spendable(directory))).also{rosterPin=it}
    }
    /** Actual generated pack stays in the scoped lease until the ordinary
     * signed writer has consumed verified contiguous byte ranges. */
    fun bind(candidate:JSONObject,maximum:Long,signal:CancellationSignal):org.json.JSONArray{
        val p=NexusCorpusProtocol
        require(candidate.getString("derivative")=="K06"&&candidate.getJSONObject("motionPack").getString("rosterSha256")==roster().getString("sha256"))
        val file=File(directory,"motion-issued.pack");val bytes=candidate.getJSONObject("motionPack").getLong("bytes")
        require(bytes in 1..minOf(maximum,roster().getLong("packMaximum"))&&file.canonicalFile==file&&file.isFile&&file.length()==bytes)
        val chunks=candidate.getJSONArray("chunks");val assembled=org.json.JSONArray();var offset=0L
        val declared=candidate.getJSONArray("ownedRoots").let{a->(0 until a.length()).map(a::getString).toSet()}
        val seen=HashSet<String>()
        val domain=p.utf8("chunk/v1/")+byteArrayOf(6,0)
        RandomAccessFile(file,"r").use{input->
            val buffer=ByteArray(65536)
            for(i in 0 until chunks.length()){
                signal.throwIfCanceled();val row=chunks.getJSONObject(i)
                require(row.keys().asSequence().toSet()==setOf("kind","motionPackOffset","length","expectedDigest","expectedSha256")&&row.getInt("kind")==6&&row.getLong("motionPackOffset")==offset)
                val n=row.getLong("length");require(n in 1..(bytes-offset))
                val raw=MessageDigest.getInstance("SHA-256");val native=MessageDigest.getInstance("SHA-256")
                val prefix=java.nio.ByteBuffer.allocate(16+domain.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .putLong(domain.size.toLong()).put(domain).putLong(n).array()
                native.update(p.utf8("ASTERION\u0000SHA256\u0000"));native.update(prefix)
                var left=n
                while(left>0){signal.throwIfCanceled();val count=minOf(buffer.size.toLong(),left).toInt();input.readFully(buffer,0,count);raw.update(buffer,0,count);native.update(buffer,0,count);left-=count}
                require(p.hex(raw.digest())==row.getString("expectedSha256")&&p.hex(native.digest())==row.getString("expectedDigest")&&row.getString("expectedDigest") in declared)
                seen+=row.getString("expectedDigest")
                assembled.put(JSONObject().put("kind",6).put("path",file.path).put("offset",offset).put("length",n)
                    .put("expectedDigest",row.getString("expectedDigest")).put("expectedSha256",row.getString("expectedSha256")))
                offset+=n
            }
            require(offset==bytes&&input.read()==-1&&seen==declared)
        }
        verifyPreviewRoster(candidate,file,assembled,signal)
        return assembled
    }
    /** Verify the native compact source roster against the exact staged
     * observed preview, including the resource-wide hash and the original
     * per-frame byte order. No preview is substituted for raw tracking. */
    private fun verifyPreviewRoster(candidate:JSONObject,file:File,chunks:org.json.JSONArray,signal:CancellationSignal){
        val p=NexusCorpusProtocol
        val records=candidate.getJSONObject("records").getJSONObject("objects")
        val profileId=candidate.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
        val study=records.getJSONObject(profileId).getJSONObject("payload").getJSONObject("data").getJSONObject("visualStudy")
        val roster=study.getJSONArray("originals");val binding=study.getJSONObject("previewRoster")
        val bytes=Math.multiplyExact(roster.length().toLong(),4096L)
        require(binding.getString("schema")=="asterion.motion-preview-roster/1"&&roster.length()==next&&
            binding.getInt("frames")==next&&binding.getLong("bytes")==bytes&&binding.getInt("stride")==4096&&
            binding.get("sourceTrackingEvidence")==false)
        val resource=records.getJSONObject(binding.getString("resource"));val data=resource.getJSONObject("payload")
        require(resource.getString("type")=="native:resource"&&data.getString("mime")=="application/octet-stream"&&data.getLong("size")==bytes&&data.getString("sha256")==binding.getString("sha256"))
        val payload=data.getJSONArray("chunks");val ranges=HashMap<String,JSONObject>()
        for(i in 0 until chunks.length()){val r=chunks.getJSONObject(i);ranges.putIfAbsent(r.getString("expectedDigest"),r)}
        val hash=MessageDigest.getInstance("SHA-256");var ordinal=0;var total=0L
        RandomAccessFile(file,"r").use{pack->
            rosterFile.bufferedReader(Charsets.UTF_8).use{source->
                val raw=ByteArray(4096)
                for(i in 0 until payload.length()){
                    val page=payload.getJSONObject(i);val range=checkNotNull(ranges[page.getString("chunk")])
                    val n=page.getLong("bytes");require(n>0&&n%4096==0L&&page.getInt("kind")==6&&range.getLong("length")==n)
                    pack.seek(range.getLong("offset"))
                    repeat((n/4096).toInt()){
                        signal.throwIfCanceled();pack.readFully(raw);hash.update(raw)
                        val old=JSONObject(checkNotNull(source.readLine())).getJSONObject("preview")
                        val retained=roster.getJSONObject(ordinal++)
                        val hex=old.getString("rgba");require(hex.length==8192)
                        for(j in raw.indices)require((raw[j].toInt() and 255)==(hex[2*j].digitToInt(16)*16+hex[2*j+1].digitToInt(16)))
                        require(retained.getString("sha256")==old.getString("sha256")&&retained.getInt("width")==old.getInt("width")&&retained.getInt("height")==old.getInt("height")&&
                            retained.getString("previewSha256")==NexusCreatorIntake.hash(raw))
                        total=Math.addExact(total,4096L)
                    }
                }
                require(source.readLine()==null)
            }
        }
        require(ordinal==next&&total==bytes&&p.hex(hash.digest())==binding.getString("sha256"))
    }
    /** Reopen the complete generated report from the exact signed-resource
     * page map before ordinary evaluation or novelty decisions. The JNI
     * response contains only a compact summary and SHA-bound descriptor. */
    fun report(candidate:JSONObject,signal:CancellationSignal):JSONObject{
        val p=NexusCorpusProtocol;val summary=candidate.getJSONObject("comparison")
        val binding=summary.getJSONObject("motionReport")
        val records=candidate.getJSONObject("records").getJSONObject("objects")
        val resource=records.getJSONObject(binding.getString("resource"))
        val data=resource.getJSONObject("payload");val bytes=binding.getLong("bytes")
        require(binding.getString("schema")=="asterion.motion-temporal-report/1"&&resource.getString("type")=="native:resource"&&
            data.getString("mime")=="application/json"&&data.getLong("size")==bytes&&data.getString("sha256")==binding.getString("sha256")&&
            bytes in 1..NexusJournalWire.residentLimit(16).toLong())
        val ranges=HashMap<String,JSONObject>();val chunks=candidate.getJSONArray("chunks")
        for(i in 0 until chunks.length()){val row=chunks.getJSONObject(i);ranges.putIfAbsent(row.getString("expectedDigest"),row)}
        val file=File(directory,"motion-issued.pack");require(file.canonicalFile==file&&file.isFile&&file.length()==candidate.getJSONObject("motionPack").getLong("bytes"))
        val output=ByteArray(bytes.toInt());var at=0
        val pages=data.getJSONArray("chunks")
        RandomAccessFile(file,"r").use{pack->
            for(i in 0 until pages.length()){
                signal.throwIfCanceled();val page=pages.getJSONObject(i);val range=checkNotNull(ranges[page.getString("chunk")])
                val n=page.getLong("bytes")
                require(page.getInt("kind")==6&&range.getInt("kind")==6&&range.getLong("length")==n&&n in 1..minOf(1L shl 20,bytes-at))
                val offset=range.getLong("motionPackOffset");require(offset>=0&&offset<=file.length()-n)
                pack.seek(offset);pack.readFully(output,at,n.toInt())
                val raw=output.copyOfRange(at,at+n.toInt())
                require(NexusCreatorIntake.hash(raw)==range.getString("expectedSha256")&&NexusDirectWrittenCreator.chunkHash(raw)==page.getString("chunk"))
                at+=n.toInt()
            }
        }
        require(at.toLong()==bytes&&NexusCreatorIntake.hash(output)==binding.getString("sha256"))
        return JSONObject(output.toString(Charsets.UTF_8)).also{verifyReportSummary(summary,it)}
    }
    fun witness():JSONObject=JSONObject().put("capsule",lease.directory.name).put("source",directory.name)

    @Suppress("DEPRECATION")
    fun append(original:File,sourceSha:String,preview:JSONObject):JSONObject{
        signal.throwIfCanceled()
        require(original.canonicalFile==original&&original.isFile&&NexusCorpusProtocol.sha.matches(sourceSha))
        require(preview.getString("sha256")==sourceSha)
        val frame=File(directory,"frame-$next.rgba")
        val decoder=checkNotNull(BitmapRegionDecoder.newInstance(original.path,false)){
            "This original does not support a full-resolution Motion read."
        }
        try{
            val w=decoder.width
            val h=decoder.height
            require(w==preview.getInt("width")&&h==preview.getInt("height")&&w>=12&&h>=12){
                "The full image must match the selected Motion frame."
            }
            val shape=w to h
            require(extent==null||extent==shape){"All frames must have the same original dimensions for this Motion study."}
            val bytes=Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),4L)
            val limit=minOf(ceiling-total,NexusPhoneBudget.spendable(directory))
            require(bytes in 1..limit){"Not enough admitted storage or original reads for all Motion frames. No frames were skipped."}
            val heap=Runtime.getRuntime()
            val room=(heap.maxMemory()-(heap.totalMemory()-heap.freeMemory())).coerceAtLeast(0L)
            // Bound decoder/copy transit by current heap, not original
            // size. The tile is storage granularity, never a sampling grid.
            require(room>=128*1024){"Free memory to read the original Motion frame."}
            val tile=minOf(256,Math.sqrt((room/96L).toDouble()).toInt()).coerceAtLeast(16)
            val argb=IntArray(tile*tile)
            val raw=ByteArray(tile*4)
            val opts=BitmapFactory.Options().apply{
                inSampleSize=1;inScaled=false;inPremultiplied=false
                inPreferredConfig=Bitmap.Config.ARGB_8888
                inPreferredColorSpace=ColorSpace.get(ColorSpace.Named.SRGB)
            }
            require(frame.canonicalFile==frame&&frame.createNewFile())
            RandomAccessFile(frame,"rw").use{disk->
                var y=0
                while(y<h){
                    signal.throwIfCanceled()
                    var x=0
                    val bottom=minOf(y+tile,h)
                    while(x<w){
                        signal.throwIfCanceled()
                        val right=minOf(x+tile,w)
                        val tw=right-x
                        val th=bottom-y
                        val bitmap=checkNotNull(decoder.decodeRegion(Rect(x,y,right,bottom),opts)){"Couldn’t read this Motion frame."}
                        try{
                            require(bitmap.width==tw&&bitmap.height==th)
                            bitmap.getPixels(argb,0,tw,0,0,tw,th)
                            for(line in 0 until th){
                                signal.throwIfCanceled()
                                for(i in 0 until tw){
                                    val p=argb[line*tw+i]
                                    raw[4*i]=(p ushr 16).toByte();raw[4*i+1]=(p ushr 8).toByte()
                                    raw[4*i+2]=p.toByte();raw[4*i+3]=(p ushr 24).toByte()
                                }
                                disk.seek(4L*((y+line)*w.toLong()+x))
                                disk.write(raw,0,tw*4)
                            }
                        }finally{bitmap.recycle()}
                        x=right
                    }
                    y=bottom
                }
                require(disk.length()==bytes)
                signal.throwIfCanceled();disk.fd.sync()
            }
            val digest=MessageDigest.getInstance("SHA-256")
            frame.inputStream().use{input->
                var seen=0L
                val block=ByteArray(32768)
                while(true){
                    signal.throwIfCanceled()
                    val n=input.read(block)
                    if(n<0)break
                    seen+=n
                    require(seen<=bytes)
                    digest.update(block,0,n)
                }
                require(seen==bytes)
            }
            signal.throwIfCanceled()
            extent=shape
            total+=bytes
            val descriptor=JSONObject().put("ordinal",next).put("sha256",sourceSha)
                .put("rasterSha256",NexusCorpusProtocol.hex(digest.digest())).put("bytes",bytes)
                .put("width",w).put("height",h)
            check(rosterPin==null)
            val row=NexusCorpusProtocol.utf8(JSONObject().put("preview",preview).put("raster",descriptor).toString()+"\n")
            require(row.size.toLong()<=minOf(ceiling-total,NexusPhoneBudget.spendable(directory)))
            rosterFile.appendBytes(row);rosterHash.update(row);rosterBytes=Math.addExact(rosterBytes,row.size.toLong())
            total=Math.addExact(total,row.size.toLong());next=Math.incrementExact(next)
            return descriptor
        }finally{decoder.recycle()}
    }

    companion object{
        const val TRANSPORT="asterion.motion-original-raster/2"
        internal fun verifyReportSummary(summary:JSONObject,value:JSONObject){
            val a=summary.getJSONObject("motion");val b=value.getJSONObject("motion")
            require(a.getInt("clockHz")==b.getInt("clockHz")&&a.getInt("phaseFrames")==b.getJSONArray("phase").length()&&
                a.optInt("regionMask",65535)==b.optInt("regionMask",65535)&&
                a.getJSONObject("cycle").optBoolean("allDriversPeriodic")==b.getJSONObject("cycle").optBoolean("allDriversPeriodic"))
            val x=a.getJSONObject("correspondence");val y=b.getJSONObject("correspondence")
            require(x.getString("schema")==y.getString("schema")&&x.getBoolean("previewUsedAsEvidence")==y.getBoolean("previewUsedAsEvidence")&&
                NexusCorpusProtocol.canonical(x.getJSONArray("sourceExtent"))==NexusCorpusProtocol.canonical(y.getJSONArray("sourceExtent")))
            if(summary.has("independentEvolution"))require(NexusCorpusProtocol.same(summary.getJSONObject("independentEvolution"),value.getJSONObject("independentEvolution")))
        }
        internal fun reopenReport(native:org.asterion.runtime.NativePackage,summary:JSONObject,signal:CancellationSignal):JSONObject{
            val binding=summary.optJSONObject("motionReport")?:return summary
            val bytes=binding.getLong("bytes")
            require(binding.getString("schema")=="asterion.motion-temporal-report/1"&&bytes in 1..NexusJournalWire.residentLimit(16).toLong())
            val id=binding.getString("resource")
            val info=JSONObject(native.request(JSONObject().put("method","resourceInfo").put("id",id).toString()))
            require(info.getString("mime")=="application/json"&&info.getLong("size")==bytes&&info.getString("sha256")==binding.getString("sha256"))
            val output=ByteArray(bytes.toInt());var at=0
            while(at<output.size){
                signal.throwIfCanceled();val end=minOf(output.size,at+(1 shl 20))
                val block=native.range(id,at.toLong(),end.toLong());require(block.size==end-at);block.copyInto(output,at);at=end
            }
            require(NexusCreatorIntake.hash(output)==binding.getString("sha256"))
            return JSONObject(output.toString(Charsets.UTF_8)).also{verifyReportSummary(summary,it)}
        }

        fun open(c:Context,creator:NexusPrivateReviewSource.Binding,admission:NexusNativeTaskOptions.Admission,
                 signal:CancellationSignal):NexusOriginalMotionRasters{
            val ceiling=NexusNativeTaskOptions.positiveInteger(admission.resources,"read_bytes")
            val parent=checkNotNull((if(creator.kind=="knowledge"){
                require(creator.profile=="K06");NexusKnowledgeFiles.file(c,creator)
            }else NexusIntegratedExecutables.file(c,creator)).parentFile)
            val root=File(parent,"held-original-motion")
            require(root.canonicalFile==root&&(root.isDirectory||root.mkdir()||root.isDirectory))
            val lease=NexusPortableStage.open(root,signal::throwIfCanceled)
            try{
                val stage=File(lease.directory,"motion-source-"+UUID.randomUUID())
                require(stage.canonicalFile==stage&&stage.mkdir())
                return NexusOriginalMotionRasters(lease,stage,minOf(ceiling,admission.maximumScratchStorageBytes,admission.maximumScratchWriteBytes),signal)
            }catch(failure:Throwable){
                try{lease.close()}catch(cleanup:Throwable){failure.addSuppressed(cleanup)}
                throw failure
            }
        }
    }
}
