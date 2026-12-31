package com.asterion.nexus

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Complete native decoded main-audio corroboration for the NON-retiring
 * video rendition preference only. No audio re-encoding, timing alignment,
 * channel remix, packet substitution, or claimed exact equality. */
internal object NexusVideoDecodedAudioCorrespondence {
    data class Proof(val sampleRate:Int,val channels:Int,val firstUs:Long,val sampleFrames:Long,val durationUs:Long,
                     val digest:String,val maximumRelativeError:Double){
        fun json()=JSONObject().put("schema","nexus.decoded-cut-main-audio/1").put("sampleRate",sampleRate)
            .put("channels",channels).put("firstUs",firstUs).put("sampleFrames",sampleFrames).put("durationUs",durationUs)
            .put("digest",digest).put("maximumRelativeError",maximumRelativeError).put("retirementAuthorized",false)
    }
    private data class Chunk(val rate:Int,val channels:Int,val firstUs:Long,val frameOffset:Long,val samples:ShortArray)
    private data class End(val rate:Int,val channels:Int,val firstUs:Long,val frames:Long)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Complete main-audio proof paused")}
    private fun clock(frames:Long,rate:Int):Long=Math.multiplyExact(frames,1_000_000L)/rate
    private fun decode(file:File,index:Int,track:NexusDownloadV11MediaEvidence.Track,stop:()->Boolean,receive:(Chunk)->Unit):End{
        val reader=MediaExtractor();var codec:MediaCodec?=null;var started=false
        try{
            reader.setDataSource(file.absolutePath);require(index in 0 until reader.trackCount)
            val input=reader.getTrackFormat(index)
            require(input.getString(MediaFormat.KEY_MIME)==track.mime&&track.mime.startsWith("audio/")&&input.getLong(MediaFormat.KEY_DURATION)==track.clockUs)
            reader.selectTrack(index)
            val decoder=MediaCodec.createDecoderByType(track.mime);codec=decoder
            decoder.configure(input,null,null,0);decoder.start();started=true
            val info=MediaCodec.BufferInfo();var submitted=0L;var frames=0L;var first=-1L
            var rate=0;var channels=0;var endIn=false;var endOut=false;var progress=SystemClock.elapsedRealtime()
            fun format(f:MediaFormat){
                val nextRate=f.getInteger(MediaFormat.KEY_SAMPLE_RATE);val nextChannels=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val encoding=if(f.containsKey(MediaFormat.KEY_PCM_ENCODING))f.getInteger(MediaFormat.KEY_PCM_ENCODING)else AudioFormat.ENCODING_PCM_16BIT
                require(nextRate>0&&nextChannels>0&&encoding==AudioFormat.ENCODING_PCM_16BIT)
                require(rate==0||rate==nextRate&&channels==nextChannels){"Main audio changes its decoded PCM layout"}
                rate=nextRate;channels=nextChannels
            }
            while(!endOut){
                active(stop)
                if(SystemClock.elapsedRealtime()-progress>30_000L)throw IOException("Main-audio decoder stopped progressing")
                if(!endIn){
                    val i=decoder.dequeueInputBuffer(5_000L)
                    if(i>=0){
                        val buffer=decoder.getInputBuffer(i)?:throw IOException("Missing main-audio decoder input buffer")
                        buffer.clear();val size=reader.sampleSize
                        if(size<0){require(submitted==track.count);decoder.queueInputBuffer(i,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);endIn=true}
                        else{
                            val pts=reader.sampleTime;require(size>0&&size<=buffer.remaining()&&pts>=track.first&&pts<=track.last&&
                                reader.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                            require(reader.readSampleData(buffer,0).toLong()==size)
                            decoder.queueInputBuffer(i,0,size.toInt(),pts,0);submitted=Math.addExact(submitted,1)
                            require(submitted<=track.count);reader.advance()
                        };progress=SystemClock.elapsedRealtime()
                    }
                }
                val i=decoder.dequeueOutputBuffer(info,5_000L)
                if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){format(decoder.outputFormat);progress=SystemClock.elapsedRealtime();continue}
                if(i<0){require(i==MediaCodec.INFO_TRY_AGAIN_LATER||i==MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED);continue}
                try{
                    if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)endOut=true
                    if(info.size>0){
                        require(info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0)
                        format(decoder.getOutputFormat(i));val frameBytes=Math.multiplyExact(channels,2)
                        require(info.size%frameBytes==0&&info.presentationTimeUs>=0)
                        if(first<0)first=info.presentationTimeUs
                        // Timestamp equality down to the actual PCM sample
                        // clock. One microsecond permits integer representation
                        // of a fractional sample time, never an audio shift.
                        val expected=Math.addExact(first,clock(frames,rate))
                        require(abs(info.presentationTimeUs-expected)<=1L){"Non-contiguous main audio PCM clock"}
                        val buffer=checkNotNull(decoder.getOutputBuffer(i)).duplicate().order(ByteOrder.nativeOrder())
                        require(info.offset>=0&&info.offset.toLong()+info.size<=buffer.capacity())
                        buffer.limit(info.offset+info.size);buffer.position(info.offset)
                        val values=ShortArray(info.size/2);buffer.asShortBuffer().get(values)
                        receive(Chunk(rate,channels,first,frames,values))
                        frames=Math.addExact(frames,(info.size/frameBytes).toLong())
                        progress=SystemClock.elapsedRealtime()
                    }
                }finally{decoder.releaseOutputBuffer(i,false)}
            }
            require(endIn&&submitted==track.count&&frames>0&&rate>0&&channels>0&&first>=0)
            // Reject gaps/trailing samples rather than silently aligning two
            // different edit lists. AAC priming/padding that is not already
            // represented in the native playback clock remains unresolved.
            val endpoint=Math.addExact(first,clock(frames,rate))
            require(abs(endpoint-track.clockUs)<=1_000_000L/rate+1L){"Decoded main audio does not cover its complete declared clock"}
            return End(rate,channels,first,frames)
        }finally{if(started)runCatching{codec?.stop()};runCatching{codec?.release()};reader.release()}
    }
    /** Each actual complete window/channel must have close time-aligned
     * energy; quiet windows receive only a quantization-sized allowance.
     * This is a conservative corroboration policy, never retirement proof. */
    internal fun relativeError(a:ShortArray,b:ShortArray,channels:Int):Double?{
        require(channels>0&&a.size==b.size&&a.isNotEmpty()&&a.size%channels==0)
        var peak=0.0
        for(k in 0 until channels){
            var error=0.0;var signal=0.0
            for(i in k until a.size step channels){val x=a[i].toDouble();val y=b[i].toDouble();val d=x-y
                error+=d*d;signal+=(x*x+y*y)*0.5}
            val denominator=maxOf(signal,a.size.toDouble()/channels*16*16)
            val ratio=error/denominator
            if(!ratio.isFinite()||ratio>0.01)return null
            peak=maxOf(peak,ratio)
        }
        return peak
    }
    fun compare(prior:File,next:File,aIndex:Int,bIndex:Int,a:NexusDownloadV11MediaEvidence.Track,b:NexusDownloadV11MediaEvidence.Track,stop:()->Boolean):Proof?{
        if(a.handler!="soun"||b.handler!="soun"||a.clockUs!=b.clockUs||a.clockUs<=0)return null
        // Explicit conflicting track languages cannot be equated.
        if(a.language.isNotBlank()&&b.language.isNotBlank()&&a.language!="und"&&b.language!="und"&&!a.language.equals(b.language,true))return null
        val paused=AtomicBoolean(false);val dead={paused.get()||stop()}
        val qa=ArrayBlockingQueue<Chunk>(1);val qb=ArrayBlockingQueue<Chunk>(1)
        fun worker(file:File,index:Int,track:NexusDownloadV11MediaEvidence.Track,queue:ArrayBlockingQueue<Chunk>):Pair<FutureTask<End>,Thread>{
            val task=FutureTask(Callable{decode(file,index,track,dead){chunk->while(!queue.offer(chunk,100,TimeUnit.MILLISECONDS))active(dead)}})
            val thread=Thread(task,"nexus-cut-audio-decoder").also{it.isDaemon=true;it.start()};return task to thread
        }
        val (wa,ta)=worker(prior,aIndex,a,qa);val(wb,tb)=worker(next,bIndex,b,qb)
        fun receive(queue:ArrayBlockingQueue<Chunk>,task:FutureTask<End>):Chunk?{
            while(true){active(dead);queue.poll(100,TimeUnit.MILLISECONDS)?.let{return it};if(task.isDone){task.get();return queue.poll()}}
        }
        try{
            var aa=receive(qa,wa)?:return null;var bb=receive(qb,wb)?:return null
            if(aa.rate!=bb.rate||aa.channels!=bb.channels||aa.firstUs!=bb.firstUs)return null
            val rate=aa.rate;val channels=aa.channels;val first=aa.firstUs
            val width=Math.multiplyExact(channels,1024);val left=ShortArray(width);val right=ShortArray(width)
            var fill=0;var ax=0;var bx=0;var frames=0L;var peak=0.0
            val digest=MessageDigest.getInstance("SHA-256")
            fun put(value:Long){digest.update(ByteBuffer.allocate(8).putLong(value).array())}
            fun consume(size:Int):Boolean{
                val x=if(size==width)left else left.copyOf(size);val y=if(size==width)right else right.copyOf(size)
                val error=relativeError(x,y,channels)?:return false;peak=maxOf(peak,error)
                val bytes=ByteBuffer.allocate(Math.multiplyExact(size,4)).order(ByteOrder.BIG_ENDIAN)
                for(i in 0 until size){bytes.putShort(x[i]);bytes.putShort(y[i])}
                digest.update(bytes.array());return true
            }
            put(rate.toLong());put(channels.toLong());put(first)
            while(true){
                active(dead);val count=minOf(aa.samples.size-ax,bb.samples.size-bx,width-fill)
                require(count>0&&count%channels==0)
                aa.samples.copyInto(left,fill,ax,ax+count);bb.samples.copyInto(right,fill,bx,bx+count)
                fill+=count;ax+=count;bx+=count;frames=Math.addExact(frames,(count/channels).toLong())
                if(fill==width){if(!consume(fill))return null;fill=0}
                val an=if(ax==aa.samples.size)receive(qa,wa)else aa
                val bn=if(bx==bb.samples.size)receive(qb,wb)else bb
                if(an==null||bn==null){
                    if(an!=null||bn!=null)return null
                    break
                }
                if(ax==aa.samples.size){require(an.rate==rate&&an.channels==channels&&an.firstUs==first&&an.frameOffset==frames);aa=an;ax=0}
                if(bx==bb.samples.size){require(bn.rate==rate&&bn.channels==channels&&bn.firstUs==first&&bn.frameOffset==frames);bb=bn;bx=0}
            }
            if(fill>0&&!consume(fill))return null
            val endA=wa.get();val endB=wb.get();if(endA!=endB||endA.frames!=frames||qa.isNotEmpty()||qb.isNotEmpty())return null
            put(frames);put(a.clockUs)
            return Proof(rate,channels,first,frames,a.clockUs,digest.digest().joinToString(""){"%02x".format(it)},peak)
        }catch(e:InterruptedException){Thread.currentThread().interrupt();throw InterruptedIOException("Main-audio comparison paused").also{it.initCause(e)}}
        finally{
            paused.set(true);wa.cancel(true);wb.cancel(true);var interrupted=false
            for(thread in listOf(ta,tb))while(thread.isAlive)try{thread.join()}catch(_:InterruptedException){interrupted=true}
            if(interrupted)Thread.currentThread().interrupt()
        }
    }
}
