package com.asterion.nexus

import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.json.JSONObject

/** Full native decoded presentation proof, not perceptual comparison.
 * At most one decoder is resident. A higher-resolution frame's exact
 * integer-area Y/U/V downprojection must reproduce every earlier frame
 * at the same actual presentation timestamp, including chroma. */
internal object NexusVideoSpatialEdition {
    data class Proof(val priorWidth:Int,val priorHeight:Int,val nextWidth:Int,val nextHeight:Int,val frames:Long,
                     val digest:String,val detailFrames:Long,val durationUs:Long,val decoder:String){
        fun json()=JSONObject().put("priorWidth",priorWidth).put("priorHeight",priorHeight).put("nextWidth",nextWidth)
            .put("nextHeight",nextHeight).put("frames",frames).put("digest",digest).put("detailFrames",detailFrames)
            .put("durationUs",durationUs).put("decoder",decoder)
    }
    private data class Decoded(val digest:String,val frames:Long,val detailFrames:Long,val decoder:String)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Complete video proof paused")}
    private fun number(d:MessageDigest,n:Long){d.update(ByteBuffer.allocate(8).putLong(n).array())}
    private fun field(d:MessageDigest,s:String){val b=s.toByteArray(Charsets.UTF_8);number(d,b.size.toLong());d.update(b)}
    private fun hex(d:MessageDigest)=d.digest().joinToString(""){"%02x".format(it)}
    private fun key(format:MediaFormat,name:String):Int{
        require(format.containsKey(name)){"Missing native output colour authority"}
        return format.getInteger(name)
    }
    private fun color(format:MediaFormat):IntArray{
        val standard=key(format,MediaFormat.KEY_COLOR_STANDARD)
        val range=key(format,MediaFormat.KEY_COLOR_RANGE)
        val transfer=key(format,MediaFormat.KEY_COLOR_TRANSFER)
        // Explicit SDR, BT.709/BT.601 only. HDR, unspecified transfer,
        // decoder-dependent tone maps or bit-depth expansion remain held.
        require(standard in setOf(MediaFormat.COLOR_STANDARD_BT709,MediaFormat.COLOR_STANDARD_BT601_PAL,MediaFormat.COLOR_STANDARD_BT601_NTSC))
        require(range in setOf(MediaFormat.COLOR_RANGE_FULL,MediaFormat.COLOR_RANGE_LIMITED)&&transfer==MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        return intArrayOf(standard,range,transfer)
    }
    private fun frame(image:Image,expected:NexusAvcSpatialEvidence.Geometry,scale:Int,
                      d:MessageDigest,stop:()->Boolean,masks:List<NexusVideoEditionPolicy.Mask> = emptyList()):Boolean{
        val crop=image.cropRect
        require(image.format==ImageFormat.YUV_420_888&&image.planes.size==3&&crop.left==0&&crop.top==0&&
            crop.width()==expected.width&&crop.height()==expected.height&&crop.right<=image.width&&crop.bottom<=image.height)
        var details=false
        val area=Math.multiplyExact(scale.toLong(),scale.toLong());require(area<=Long.MAX_VALUE/256)
        for(p in 0..2){
            val subsample=if(p==0)1 else 2
            val wide=expected.width/subsample;val high=expected.height/subsample
            require(wide%scale==0&&high%scale==0)
            val width=wide/scale;val height=high/scale
            val plane=image.planes[p];val data=plane.buffer.duplicate();val base=data.position()
            require(plane.rowStride>0&&plane.pixelStride>0)
            val last=Math.addExact(base.toLong(),Math.addExact(Math.multiplyExact((high-1).toLong(),plane.rowStride.toLong()),
                Math.multiplyExact((wide-1).toLong(),plane.pixelStride.toLong())))
            require(last<data.limit()&&width>0&&height>0)
            val runtime=Runtime.getRuntime();require(width.toLong()*8<=(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory()))/4)
            val row=ByteArray(width)
            // Two preceding projected luma rows plus one row of coherent
            // residual candidates. A constant 3x3 lower-resolution region
            // cannot yield a coherent finer edge by ordinary bilinear or
            // nearest reconstruction. Isolated one-level noise is not proof.
            val spatialLuma=p==0&&scale>1
            var older=if(spatialLuma)ByteArray(width)else ByteArray(0)
            var previous=if(spatialLuma)ByteArray(width)else ByteArray(0)
            var previousNovel=if(spatialLuma)BooleanArray(width)else BooleanArray(0)
            var currentNovel=if(spatialLuma)BooleanArray(width)else BooleanArray(0)
            number(d,p.toLong());number(d,width.toLong());number(d,height.toLong())
            for(y in 0 until height){
                active(stop)
                for(x in 0 until width){
                    var sum=0L;var low=256;var highValue=-1
                    for(dy in 0 until scale){
                        val line=base+(y*scale+dy)*plane.rowStride+x*scale*plane.pixelStride
                        for(dx in 0 until scale){
                            val value=data.get(line+dx*plane.pixelStride).toInt() and 255
                            sum+=value;low=minOf(low,value);highValue=maxOf(highValue,value)
                        }
                    }
                    // Integer area average with deterministic nearest rounding.
                    val average=((sum+area/2)/area).toInt()
                    val masked=masks.any{it.covers(x,y,width,height)}
                    row[x]=if(masked)0.toByte() else average.toByte()
                    if(spatialLuma){
                        var coherent=false
                        if(low<=average-2&&highValue>=average+2){
                            // Require connected actual finer contrast in the
                            // block, not a single anomalous sample.
                            val origin=base+y*scale*plane.rowStride+x*scale*plane.pixelStride
                            for(dy in 0 until scale){
                                if(coherent)break
                                val line=origin+dy*plane.rowStride
                                for(dx in 0 until scale){
                                    val at=line+dx*plane.pixelStride
                                    val residual=(data.get(at).toInt() and 255)-average
                                    if(kotlin.math.abs(residual)<2)continue
                                    fun agrees(near:Int):Boolean{
                                        val delta=(data.get(near).toInt() and 255)-average
                                        return kotlin.math.abs(delta)>=2&&(delta>0)==(residual>0)
                                    }
                                    if(dx+1<scale&&agrees(at+plane.pixelStride)||dy+1<scale&&agrees(at+plane.rowStride)){
                                        coherent=true;break
                                    }
                                }
                            }
                        }
                        currentNovel[x]=coherent&&!masked
                    }
                }
                d.update(row)
                if(spatialLuma){
                    if(!details&&y>=2)for(x in 1 until width-1){
                        if(!previousNovel[x])continue
                        val value=previous[x]
                        if((x-1..x+1).all{older[it]==value&&previous[it]==value&&row[it]==value}){
                            details=true;break
                        }
                    }
                    val recycled=older;older=previous;previous=recycled;row.copyInto(previous)
                    val flags=previousNovel;previousNovel=currentNovel;currentNovel=flags
                }
            }
        }
        return details
    }
    private data class ProjectedFrame(val pts:Long,val color:IntArray,val planes:List<ByteArray>,val detail:Boolean)
    /** Area-integrate every actual native decoded plane into a common
     * normalized display grid, including fractional edge contributions.
     * This does not certify byte equivalence and never authorizes deletion. */
    private fun project(image:Image,expected:NexusAvcSpatialEvidence.Geometry,width:Int,height:Int,
                        pts:Long,color:IntArray,stop:()->Boolean,masks:List<NexusVideoEditionPolicy.Mask>):ProjectedFrame{
        val crop=image.cropRect
        require(image.format==ImageFormat.YUV_420_888&&image.planes.size==3&&crop.left==0&&crop.top==0&&
            crop.width()==expected.width&&crop.height()==expected.height&&crop.right<=image.width&&crop.bottom<=image.height)
        var detail=false
        val projected=(0..2).map{p->
            val sub=if(p==0)1 else 2;val sw=expected.width/sub;val sh=expected.height/sub;val dw=width/sub;val dh=height/sub
            require(sw>=dw&&sh>=dh&&dw>0&&dh>0&&expected.width%2==0&&expected.height%2==0)
            val extent=Math.multiplyExact(dw,dh)
            require(extent.toLong()*4<Runtime.getRuntime().maxMemory()-(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory()))
            val plane=image.planes[p];val data=plane.buffer.duplicate();val base=data.position()
            require(plane.rowStride>0&&plane.pixelStride>0&&base.toLong()+(sh-1L)*plane.rowStride+(sw-1L)*plane.pixelStride<data.limit())
            val bytes=ByteArray(extent);val residual=if(p==0&&(sw>dw||sh>dh))BooleanArray(extent)else null
            val divisor=sw.toLong()*sh
            fun sample(x:Int,y:Int)=data.get(base+y*plane.rowStride+x*plane.pixelStride).toInt() and 255
            for(y in 0 until dh){active(stop);val top=y.toLong()*sh;val bottom=(y+1L)*sh
                val sy0=(top/dh).toInt();val sy1=((bottom+dh-1)/dh).toInt().coerceAtMost(sh)
                for(x in 0 until dw){
                    if(masks.any{it.covers(x,y,dw,dh)})continue
                    val left=x.toLong()*sw;val right=(x+1L)*sw
                    val sx0=(left/dw).toInt();val sx1=((right+dw-1)/dw).toInt().coerceAtMost(sw)
                    var sum=0L;var low=255;var high=0
                    for(sy in sy0 until sy1){
                        val wy=minOf(bottom,(sy+1L)*dh)-maxOf(top,sy.toLong()*dh)
                        for(sx in sx0 until sx1){
                            val wx=minOf(right,(sx+1L)*dw)-maxOf(left,sx.toLong()*dw)
                            val v=sample(sx,sy);sum+=v*wx*wy;low=minOf(low,v);high=maxOf(high,v)
                        }
                    }
                    val v=((sum+divisor/2)/divisor).toInt()
                    bytes[y*dw+x]=v.toByte()
                    if(residual!=null&&low<=v-2&&high>=v+2){
                        var coherent=false
                        for(sy in sy0 until sy1){for(sx in sx0 until sx1){
                            val d=sample(sx,sy)-v
                            if(kotlin.math.abs(d)<2)continue
                            fun agrees(xx:Int,yy:Int):Boolean{val delta=sample(xx,yy)-v;return kotlin.math.abs(delta)>=2&&(delta>0)==(d>0)}
                            if(sx+1<sx1&&agrees(sx+1,sy)||sy+1<sy1&&agrees(sx,sy+1)){coherent=true;break}
                        }}
                        residual[y*dw+x]=coherent
                    }
                }
            }
            if(residual!=null)for(y in 1 until dh-1){active(stop);for(x in 1 until dw-1){
                if(!residual[y*dw+x])continue;val v=bytes[y*dw+x]
                if((-1..1).all{dy->(-1..1).all{dx->bytes[(y+dy)*dw+x+dx]==v&&masks.none{it.covers(x+dx,y+dy,dw,dh)}}})detail=true
            }}
            bytes
        }
        return ProjectedFrame(pts,color,projected,detail)
    }
    private fun decode(file:File,inspection:NexusDownloadV11MediaEvidence.SpatialInspection,scale:Int,stop:()->Boolean,masks:List<NexusVideoEditionPolicy.Mask> = emptyList(),
                       projection:Pair<Int,Int>?=null,receive:((ProjectedFrame)->Unit)?=null):Decoded{
        val geometry=checkNotNull(inspection.geometry)
        val ex=MediaExtractor();var codec:MediaCodec?=null;var started=false
        try{
            ex.setDataSource(file.absolutePath)
            val format=ex.getTrackFormat(inspection.videoTrack)
            require(format.getString(MediaFormat.KEY_MIME)=="video/avc"&&format.getInteger(MediaFormat.KEY_WIDTH)==geometry.width&&format.getInteger(MediaFormat.KEY_HEIGHT)==geometry.height)
            val duration=format.getLong(MediaFormat.KEY_DURATION);require(duration>0)
            ex.selectTrack(inspection.videoTrack)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val decoder=MediaCodec.createDecoderByType("video/avc");codec=decoder
            decoder.configure(format,null,null,0);decoder.start();started=true
            val info=MediaCodec.BufferInfo();val digest=MessageDigest.getInstance("SHA-256")
            field(digest,"ordered-native-sdr-yuv420-area/1");number(digest,inspection.frames)
            number(digest,geometry.width.toLong()/scale);number(digest,geometry.height.toLong()/scale)
            var submitted=0L;var received=0L;var detail=0L;var previousPts=-1L
            var endIn=false;var endOut=false;var lastProgress=SystemClock.elapsedRealtime();var observedColor:IntArray?=null
            while(!endOut){
                active(stop)
                if(SystemClock.elapsedRealtime()-lastProgress>30_000L)throw IOException("Native video proof decoder stopped progressing")
                if(!endIn){
                    val i=decoder.dequeueInputBuffer(5_000L)
                    if(i>=0){
                        val buffer=decoder.getInputBuffer(i)?:throw IOException("Native decoder input buffer unavailable")
                        buffer.clear()
                        val size=ex.sampleSize
                        if(size<0){
                            require(submitted==inspection.frames)
                            decoder.queueInputBuffer(i,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);endIn=true
                        }else{
                            val pts=ex.sampleTime
                            require(size>0&&size<=buffer.remaining()&&pts>=0&&pts<=duration&&
                                ex.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                            require(ex.readSampleData(buffer,0).toLong()==size)
                            decoder.queueInputBuffer(i,0,size.toInt(),pts,0);submitted=Math.addExact(submitted,1)
                            require(submitted<=inspection.frames)
                            ex.advance()
                        }
                        lastProgress=SystemClock.elapsedRealtime()
                    }
                }
                val i=decoder.dequeueOutputBuffer(info,5_000L)
                if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                    val next=color(decoder.outputFormat)
                    require(observedColor==null||observedColor!!.contentEquals(next));observedColor=next
                    lastProgress=SystemClock.elapsedRealtime()
                    continue
                }
                if(i<0){require(i==MediaCodec.INFO_TRY_AGAIN_LATER||i==MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED);continue}
                try{
                    val pts=info.presentationTimeUs
                    if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)endOut=true
                    if(info.size>0){
                        require(info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0&&pts>previousPts&&pts<=duration)
                        val actual=color(decoder.getOutputFormat(i))
                        require(observedColor==null||observedColor!!.contentEquals(actual));observedColor=actual
                        number(digest,pts);actual.forEach{number(digest,it.toLong())}
                        val image=decoder.getOutputImage(i)?:throw IOException("Native decoder did not expose actual decoded YUV planes")
                        if(image.use{actualImage->
                            if(projection==null)frame(actualImage,geometry,scale,digest,stop,masks)
                            else project(actualImage,geometry,projection.first,projection.second,pts,actual,stop,masks).also{checkNotNull(receive).invoke(it)}.detail
                        })detail++
                        previousPts=pts;received=Math.addExact(received,1)
                        require(received<=inspection.frames)
                    }
                    lastProgress=SystemClock.elapsedRealtime()
                }finally{decoder.releaseOutputBuffer(i,false)}
            }
            require(endIn&&submitted==inspection.frames&&received==inspection.frames&&received>0&&observedColor!=null)
            val track=inspection.proof.tracks[inspection.videoTrack]
            require(previousPts==track.last) // no silently dropped tail frame
            return Decoded(hex(digest),received,detail,decoder.name)
        }finally{
            if(started)runCatching{codec?.stop()}
            runCatching{codec?.release()};ex.release()
        }
    }
    /** Same native decoded Y/U/V proof at scale 1, partitioned by a
     * completely covered exact source/output clock. No scaled snapshots,
     * timestamp tolerance, dropped frame or color conversion accepted. */
    data class AssemblyFrames(val decoder:String,val frames:List<String>)
    fun assemblyFrames(file:File,track:Int,geometry:NexusAvcSpatialEvidence.Geometry,
                       ranges:List<Pair<Long,Long>>,counts:List<Long>,stop:()->Boolean):AssemblyFrames{
        require(ranges.isNotEmpty()&&ranges.size==counts.size&&ranges.first().first==0L)
        var previous=0L;for((a,b) in ranges){require(a==previous&&b>a);previous=b}
        val total=counts.fold(0L){sum,n->require(n>0);Math.addExact(sum,n)}
        val ex=MediaExtractor();var codec:MediaCodec?=null;var started=false
        try{
            ex.setDataSource(file.absolutePath);val format=ex.getTrackFormat(track)
            require(format.getString(MediaFormat.KEY_MIME)=="video/avc"&&format.getInteger(MediaFormat.KEY_WIDTH)==geometry.width&&format.getInteger(MediaFormat.KEY_HEIGHT)==geometry.height&&format.getLong(MediaFormat.KEY_DURATION)==previous)
            ex.selectTrack(track);format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val decoder=MediaCodec.createDecoderByType("video/avc");codec=decoder
            decoder.configure(format,null,null,0);decoder.start();started=true
            val hashes=counts.map{count->MessageDigest.getInstance("SHA-256").also{field(it,"episode-native-exact-yuv420/1");number(it,count);number(it,geometry.width.toLong());number(it,geometry.height.toLong())}}
            val observed=LongArray(counts.size);val info=MediaCodec.BufferInfo();var submitted=0L;var received=0L
            var segment=0;var lastPts=-1L;var endIn=false;var endOut=false;var lastProgress=SystemClock.elapsedRealtime();var stableColor:IntArray?=null
            while(!endOut){
                active(stop);if(SystemClock.elapsedRealtime()-lastProgress>30_000L)throw IOException("Complete episode video decoder stopped progressing")
                if(!endIn){val i=decoder.dequeueInputBuffer(5_000L)
                    if(i>=0){val buffer=checkNotNull(decoder.getInputBuffer(i));buffer.clear();val size=ex.sampleSize
                        if(size<0){require(submitted==total);decoder.queueInputBuffer(i,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);endIn=true}
                        else{val pts=ex.sampleTime;require(size>0&&size<=buffer.remaining()&&pts>=0&&pts<previous&&
                            ex.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                            require(ex.readSampleData(buffer,0).toLong()==size);decoder.queueInputBuffer(i,0,size.toInt(),pts,0)
                            submitted=Math.addExact(submitted,1);require(submitted<=total);ex.advance()}
                        lastProgress=SystemClock.elapsedRealtime()
                    }
                }
                val i=decoder.dequeueOutputBuffer(info,5_000L)
                if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){val actual=color(decoder.outputFormat);require(stableColor==null||stableColor!!.contentEquals(actual));stableColor=actual;lastProgress=SystemClock.elapsedRealtime();continue}
                if(i<0){require(i==MediaCodec.INFO_TRY_AGAIN_LATER||i==MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED);continue}
                try{
                    if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)endOut=true
                    if(info.size>0){val pts=info.presentationTimeUs;require(pts>lastPts&&pts<previous&&info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0)
                        while(segment+1<ranges.size&&pts>=ranges[segment].second)segment++
                        require(pts>=ranges[segment].first&&pts<ranges[segment].second)
                        val actual=color(decoder.getOutputFormat(i));require(stableColor==null||stableColor!!.contentEquals(actual));stableColor=actual
                        val hash=hashes[segment];number(hash,pts-ranges[segment].first);actual.forEach{number(hash,it.toLong())}
                        checkNotNull(decoder.getOutputImage(i)).use{frame(it,geometry,1,hash,stop)}
                        observed[segment]=Math.addExact(observed[segment],1);require(observed[segment]<=counts[segment]);received=Math.addExact(received,1);lastPts=pts
                    };lastProgress=SystemClock.elapsedRealtime()
                }finally{decoder.releaseOutputBuffer(i,false)}
            }
            require(endIn&&submitted==total&&received==total&&observed.toList()==counts&&stableColor!=null)
            return AssemblyFrames(decoder.name,hashes.map(::hex))
        }finally{if(started)runCatching{codec?.stop()};runCatching{codec?.release()};ex.release()}
    }
    /** Cheap actual extractor geometry preflight only. Never a replacement
     * decision; it avoids a complete decode of an obviously equal/smaller
     * rendition or an unsupported video track. */
    fun mayImprove(prior:File,next:File):Boolean{
        fun dimensions(file:File):Pair<Int,Int>?{
            val reader=MediaExtractor()
            try{
                reader.setDataSource(file.absolutePath)
                val video=(0 until reader.trackCount).map{reader.getTrackFormat(it)}.filter{it.getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true}.singleOrNull()?:return null
                if(video.getString(MediaFormat.KEY_MIME)!="video/avc")return null
                val width=video.getInteger(MediaFormat.KEY_WIDTH);val height=video.getInteger(MediaFormat.KEY_HEIGHT)
                return if(width>0&&height>0)width to height else null
            }finally{reader.release()}
        }
        val a=dimensions(prior)?:return false;val b=dimensions(next)?:return false
        return b.first>a.first&&b.second>a.second&&b.first%a.first==0&&b.second%a.second==0&&b.first/a.first==b.second/a.second
    }
    private fun stamp(file:File):android.system.StructStat=android.system.Os.lstat(file.path).also{
        require(android.system.OsConstants.S_ISREG(it.st_mode)&&it.st_size>0)
    }
    private fun same(a:android.system.StructStat,b:android.system.StructStat)=a.st_dev==b.st_dev&&a.st_ino==b.st_ino&&
        a.st_mode==b.st_mode&&a.st_size==b.st_size&&a.st_mtime==b.st_mtime&&a.st_ctime==b.st_ctime&&
        a.st_mtim.tv_nsec==b.st_mtim.tv_nsec&&a.st_ctim.tv_nsec==b.st_ctim.tv_nsec
    private fun confirmBytes(file:File,expected:String,length:Long,stop:()->Boolean){
        require(expected.matches(Regex("[0-9a-f]{64}"))&&length>0)
        val digest=MessageDigest.getInstance("SHA-256");var received=0L
        file.inputStream().use{input->
            val block=ByteArray(256*1024)
            while(true){
                active(stop);val n=input.read(block);if(n<0)break
                require(n>0&&n<=length-received);digest.update(block,0,n);received+=n
            }
        }
        require(received==length&&hex(digest)==expected){"Spatial proof original digest changed"}
    }
    /** Exact same-resolution re-encoding: actual complete decoded native
     * Y/U/V frames, all timestamps, non-VCL caption data and every other
     * track/meaningful metadata must match. A smaller file is then a
     * genuine lossless-in-presentation storage improvement. */
    fun sameExtentReencoded(prior:File,next:File,priorSha:String,nextSha:String,stop:()->Boolean):Proof?{
        if(next.length()>=prior.length())return null
        val before=stamp(prior);val after=stamp(next)
        val a=NexusDownloadV11MediaEvidence.inspectSpatial(prior,stop)
        val b=NexusDownloadV11MediaEvidence.inspectSpatial(next,stop)
        val geometry=a.geometry?:return null
        if(geometry!=b.geometry||a.proof!=b.proof||a.videoTrack!=b.videoTrack||a.frames!=b.frames)return null
        val decodedA=decode(prior,a,1,stop);val decodedB=decode(next,b,1,stop)
        if(decodedA.decoder!=decodedB.decoder||decodedA.digest!=decodedB.digest||decodedA.frames!=decodedB.frames)return null
        confirmBytes(prior,priorSha,before.st_size,stop);confirmBytes(next,nextSha,after.st_size,stop)
        active(stop);require(same(before,stamp(prior))&&same(after,stamp(next)))
        return Proof(geometry.width,geometry.height,geometry.width,geometry.height,decodedA.frames,decodedA.digest,
            decodedA.detailFrames,a.proof.tracks.filter{it.handler in setOf("vide","soun")}.maxOf{it.clockUs},decodedA.decoder)
    }
    /** Independent publisher cut witness does not itself justify deletion.
     * Each encoded track/timing/caption/metadata fact is compared exactly,
     * and every decoded frame must have the same normalized unaffected
     * Y/U/V projection, including its real timestamp and colour domain.
     * Explicit differing regions are only used across differing editions. */
    data class CutProof(val prior:NexusVideoEditionPolicy.Rendition,val next:NexusVideoEditionPolicy.Rendition,
                        val grid:NexusVideoEditionPolicy.CutGrid,val frames:Long,val digest:String,val durationUs:Long,
                        val priorDetailFrames:Long,val nextDetailFrames:Long,val mask:List<NexusVideoEditionPolicy.Mask>){
        fun json()=JSONObject().put("priorWidth",prior.width).put("priorHeight",prior.height).put("priorEdition",prior.edition.name)
            .put("nextWidth",next.width).put("nextHeight",next.height).put("nextEdition",next.edition.name)
            .put("gridWidth",grid.width).put("gridHeight",grid.height).put("priorScale",grid.priorScale).put("nextScale",grid.nextScale)
            .put("frames",frames).put("digest",digest).put("durationUs",durationUs)
            .put("priorDetailFrames",priorDetailFrames).put("nextDetailFrames",nextDetailFrames)
            .put("mask",org.json.JSONArray(mask.map{org.json.JSONArray(listOf(it.left,it.top,it.right,it.bottom))}))
    }
    fun cutImprovement(prior:File,next:File,priorSha:String,nextSha:String,
                       oldEdition:NexusVideoEditionPolicy.Edition,newEdition:NexusVideoEditionPolicy.Edition,
                       declaredMask:List<NexusVideoEditionPolicy.Mask>,stop:()->Boolean):CutProof?{
        val before=stamp(prior);val after=stamp(next)
        val a=NexusDownloadV11MediaEvidence.inspectSpatial(prior,stop)
        val b=NexusDownloadV11MediaEvidence.inspectSpatial(next,stop)
        val x=a.geometry?:return null;val y=b.geometry?:return null
        // Spatial inspection's structural proof deliberately ignores AVC
        // VCL packet contents, but retains all meaningful non-VCL, exact
        // presentation clocks and the other tracks' original bytes.
        if(a.proof!=b.proof||a.videoTrack!=b.videoTrack||a.frames!=b.frames||a.frames<=0)return null
        val old=NexusVideoEditionPolicy.Rendition(x.width,x.height,null,oldEdition)
        val fresh=NexusVideoEditionPolicy.Rendition(y.width,y.height,null,newEdition)
        if(!NexusVideoEditionPolicy.preferredReplacement(old,fresh))return null
        val grid=NexusVideoEditionPolicy.cutGrid(x.width,x.height,y.width,y.height)?:return null
        val mask=if(oldEdition!=newEdition)declaredMask else emptyList()
        // An almost entirely masked image cannot establish a cut. Count the
        // actual unmasked projection cells, including the chroma support.
        for(scale in listOf(1,2)){
            val width=grid.width/scale;val height=grid.height/scale
            val cells=width.toLong()*height
            var visible=0L
            for(row in 0 until height){active(stop);for(column in 0 until width)
                if(mask.none{it.covers(column,row,width,height)})visible++}
            if(visible<=cells/2)return null
        }
        val aa=decode(prior,a,grid.priorScale,stop,mask)
        val bb=decode(next,b,grid.nextScale,stop,mask)
        if(aa.decoder!=bb.decoder||aa.digest!=bb.digest||aa.frames!=bb.frames)return null
        if(fresh.pixels>old.pixels&&bb.detailFrames<minOf(2L,bb.frames))return null
        if(oldEdition==newEdition&&grid.priorScale>1&&bb.detailFrames<=aa.detailFrames)return null
        confirmBytes(prior,priorSha,before.st_size,stop);confirmBytes(next,nextSha,after.st_size,stop)
        active(stop);require(same(before,stamp(prior))&&same(after,stamp(next)))
        return CutProof(old,fresh,grid,aa.frames,aa.digest,
            a.proof.tracks.filter{it.handler in setOf("vide","soun")}.maxOf{it.clockUs},aa.detailFrames,bb.detailFrames,mask)
    }
    data class CutPreference(val prior:NexusVideoEditionPolicy.Rendition,val next:NexusVideoEditionPolicy.Rendition,
                        val width:Int,val height:Int,val preferred:Int,val frames:Long,val digest:String,val durationUs:Long,
                        val priorDetailFrames:Long,val nextDetailFrames:Long,val maxPlaneMean:Double,val mask:List<NexusVideoEditionPolicy.Mask>,
                        val mainAudio:NexusVideoDecodedAudioCorrespondence.Proof?=null){
        fun json()=JSONObject().put("schema","nexus.decoded-cut-preference/1").put("priorWidth",prior.width).put("priorHeight",prior.height)
            .put("priorEdition",prior.edition.name).put("nextWidth",next.width).put("nextHeight",next.height).put("nextEdition",next.edition.name)
            .put("gridWidth",width).put("gridHeight",height).put("preferred",preferred).put("frames",frames)
            .put("digest",digest).put("durationUs",durationUs).put("priorDetailFrames",priorDetailFrames).put("nextDetailFrames",nextDetailFrames)
            .put("maximumFramePlaneMeanError",maxPlaneMean).put("mask",org.json.JSONArray(mask.map{org.json.JSONArray(listOf(it.left,it.top,it.right,it.bottom))}))
            .put("exactEquivalence",false).put("retirementAuthorized",false)
            .put("audioAuthority",if(mainAudio==null)"exact-container-and-packets" else "complete-native-main-pcm")
            .also{row->mainAudio?.let{row.put("mainAudio",it.json())}}
    }
    /** Distinct verified current objects may have slightly different native
     * raster geometry and compression. Full decoded presentation comparison
     * can establish a selected rendition without retiring either object.
     * Each frame/plane is compared, not just signatures or a few thumbnails.
     * These conservative visual tolerances are not a deletion authority. */
    internal fun compareProjected(a:ByteArray,b:ByteArray,w:Int,h:Int,masks:List<NexusVideoEditionPolicy.Mask>,stop:()->Boolean={false}):Double?{
        require(w>0&&h>0&&a.size==Math.multiplyExact(w,h)&&b.size==a.size)
        var visible=0L;var error=0L;var strong=0L
        // Check all spatial windows as well as overall mean so a localized
        // cut, insert, or logo-sized differing region cannot vanish into a
        // large background. These are comparison windows, not size limits.
        val tile=32
        for(top in 0 until h step tile)for(left in 0 until w step tile){
            active(stop);var n=0L;var sum=0L
            for(y in top until minOf(h,top+tile))for(x in left until minOf(w,left+tile)){
                if(masks.any{it.covers(x,y,w,h)})continue
                val at=y*w+x;val delta=kotlin.math.abs((a[at].toInt() and 255)-(b[at].toInt() and 255))
                sum+=delta;n++;if(delta>16)strong++
            }
            if(n>0&&sum>8*n)return null
            visible+=n;error+=sum
        }
        if(visible<=a.size/2L||error>4*visible||strong*200L>visible)return null
        return error.toDouble()/visible
    }
    fun cutPreference(prior:File,next:File,priorSha:String,nextSha:String,
                       oldEdition:NexusVideoEditionPolicy.Edition,newEdition:NexusVideoEditionPolicy.Edition,
                       declaredMask:List<NexusVideoEditionPolicy.Mask>,stop:()->Boolean):CutPreference?{
        val before=stamp(prior);val after=stamp(next)
        val a=NexusDownloadV11MediaEvidence.inspectSpatial(prior,stop);val b=NexusDownloadV11MediaEvidence.inspectSpatial(next,stop)
        val x=a.geometry?:return null;val y=b.geometry?:return null
        if(a.frames!=b.frames||a.frames<=0)return null
        val av=a.proof.tracks[a.videoTrack];val bv=b.proof.tracks[b.videoTrack]
        if(av.clockUs!=bv.clockUs||av.first!=bv.first||av.last!=bv.last||av.count!=bv.count)return null
        val old=NexusVideoEditionPolicy.Rendition(x.width,x.height,null,oldEdition)
        val fresh=NexusVideoEditionPolicy.Rendition(y.width,y.height,null,newEdition)
        val preferred=NexusVideoEditionPolicy.preferredPair(old,fresh)?:return null
        val grid=NexusVideoEditionPolicy.correspondenceGrid(x.width,x.height,y.width,y.height)?:return null
        val masks=if(oldEdition!=newEdition)declaredMask else emptyList()
        // Independent packetization/metadata may differ only for this
        // non-retirement route. Require a uniquely established main audio
        // in each file and the actual complete decoded PCM/timeline proof.
        val mainAudio=if(a.proof==b.proof&&a.videoTrack==b.videoTrack)null else {
            val ai=a.proof.tracks.withIndex().filter{it.value.handler=="soun"}.singleOrNull()?:return null
            val bi=b.proof.tracks.withIndex().filter{it.value.handler=="soun"}.singleOrNull()?:return null
            NexusVideoDecodedAudioCorrespondence.compare(prior,next,ai.index,bi.index,ai.value,bi.value,stop)?:return null
        }
        val cancelled=java.util.concurrent.atomic.AtomicBoolean(false)
        val dead={cancelled.get()||stop()}
        val qa=java.util.concurrent.ArrayBlockingQueue<ProjectedFrame>(1);val qb=java.util.concurrent.ArrayBlockingQueue<ProjectedFrame>(1)
        fun worker(file:File,inspection:NexusDownloadV11MediaEvidence.SpatialInspection,queue:java.util.concurrent.ArrayBlockingQueue<ProjectedFrame>):Pair<java.util.concurrent.FutureTask<Decoded>,Thread>{
            val task=java.util.concurrent.FutureTask(java.util.concurrent.Callable{
                decode(file,inspection,1,dead,masks,grid){frame->
                    while(!queue.offer(frame,100,java.util.concurrent.TimeUnit.MILLISECONDS))active(dead)
                }
            })
            val thread=Thread(task,"nexus-cut-decoder").also{it.isDaemon=true;it.start()}
            return task to thread
        }
        val (wa,ta)=worker(prior,a,qa);val (wb,tb)=worker(next,b,qb)
        fun receive(queue:java.util.concurrent.ArrayBlockingQueue<ProjectedFrame>,task:java.util.concurrent.FutureTask<Decoded>):ProjectedFrame{
            while(true){active(dead);queue.poll(100,java.util.concurrent.TimeUnit.MILLISECONDS)?.let{return it}
                if(task.isDone){task.get();throw IOException("Native comparison decoder ended before complete frame coverage")}
            }
        }
        try{
            val digest=MessageDigest.getInstance("SHA-256");field(digest,"complete-decoded-cut-correspondence/1")
            number(digest,a.frames);number(digest,grid.first.toLong());number(digest,grid.second.toLong())
            mainAudio?.let{field(digest,it.digest);number(digest,it.sampleFrames);number(digest,it.durationUs)}
            var frames=0L;var peak=0.0
            while(frames<a.frames){
                val aa=receive(qa,wa);val bb=receive(qb,wb)
                if(aa.pts!=bb.pts||!aa.color.contentEquals(bb.color))return null
                number(digest,aa.pts);aa.color.forEach{number(digest,it.toLong())}
                for(p in 0..2){val scale=if(p==0)1 else 2
                    val error=compareProjected(aa.planes[p],bb.planes[p],grid.first/scale,grid.second/scale,masks,dead)?:return null
                    peak=maxOf(peak,error);digest.update(aa.planes[p]);digest.update(bb.planes[p])
                }
                frames++
            }
            val aa=wa.get();val bb=wb.get()
            require(aa.frames==frames&&bb.frames==frames&&qa.isEmpty()&&qb.isEmpty())
            // A mere larger native raster does not establish a genuine
            // spatial improvement. Retain the stricter detail witness for
            // either order whenever the preferred source is larger.
            val preferredDetails=if(preferred==0)aa.detailFrames else bb.detailFrames
            if((if(preferred==0)old.pixels>fresh.pixels else fresh.pixels>old.pixels)&&preferredDetails<minOf(2L,frames))return null
            confirmBytes(prior,priorSha,before.st_size,stop);confirmBytes(next,nextSha,after.st_size,stop)
            active(stop);require(same(before,stamp(prior))&&same(after,stamp(next)))
            return CutPreference(old,fresh,grid.first,grid.second,preferred,frames,hex(digest),
                a.proof.tracks.filter{it.handler in setOf("vide","soun")}.maxOf{it.clockUs},aa.detailFrames,bb.detailFrames,peak,masks,mainAudio)
        }catch(e:InterruptedException){
            Thread.currentThread().interrupt();throw InterruptedIOException("Complete cut correspondence paused").also{it.initCause(e)}
        }finally{
            cancelled.set(true)
            // Workers see cancellation at every decoder/projection and
            // queue boundary. Future cancellation interrupts queue wait.
            wa.cancel(true);wb.cancel(true)
            var interrupted=false
            for(thread in listOf(ta,tb))while(thread.isAlive)try{thread.join()}catch(_:InterruptedException){interrupted=true}
            if(interrupted)Thread.currentThread().interrupt()
        }
    }
    fun improvement(prior:File,next:File,priorSha:String,nextSha:String,stop:()->Boolean):Proof?{
        val priorStamp=stamp(prior);val nextStamp=stamp(next)
        val a=NexusDownloadV11MediaEvidence.inspectSpatial(prior,stop)
        val b=NexusDownloadV11MediaEvidence.inspectSpatial(next,stop)
        val old=checkNotNull(a.geometry);val high=checkNotNull(b.geometry)
        if(a.proof!=b.proof||a.videoTrack!=b.videoTrack||a.frames!=b.frames||
            high.width%old.width!=0||high.height%old.height!=0)return null
        val scale=high.width/old.width
        if(scale<=1||scale!=high.height/old.height||old.width%2!=0||old.height%2!=0)return null
        val oldFrames=decode(prior,a,1,stop)
        val newFrames=decode(next,b,scale,stop)
        if(oldFrames.decoder!=newFrames.decoder||oldFrames.digest!=newFrames.digest||oldFrames.frames!=newFrames.frames||
            newFrames.detailFrames<minOf(2L,newFrames.frames))return null
        // Independently bind the positive result to the exact expected
        // raw originals once, not merely a filename or earlier decoder stage.
        // This is a local sequential digest; no second remote transfer.
        confirmBytes(prior,priorSha,priorStamp.st_size,stop)
        confirmBytes(next,nextSha,nextStamp.st_size,stop)
        active(stop);require(same(priorStamp,stamp(prior))&&same(nextStamp,stamp(next))){"Original media changed during complete spatial proof"}
        return Proof(old.width,old.height,high.width,high.height,oldFrames.frames,oldFrames.digest,newFrames.detailFrames,
            a.proof.tracks.filter{it.handler in setOf("vide","soun")}.maxOf{it.clockUs},oldFrames.decoder)
    }
}
