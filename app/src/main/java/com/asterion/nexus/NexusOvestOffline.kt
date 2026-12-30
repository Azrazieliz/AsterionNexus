package com.asterion.nexus

import android.content.Context
import android.app.ActivityManager
import android.os.CancellationSignal
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.util.AtomicFile
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStreamWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Arrays
import java.util.Locale
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import org.json.JSONObject

/**
 * Standalone offline OVEST speech source. This does not use a microphone,
 * network recognizer, owner preferences or E08: only authenticated selected
 * original-main audio, its observed presentation clock and the pinned
 * local multilingual ASR model. Generated dialogue is never an ownership
 * or personal-rating observation.
 */
internal object NexusOvestOffline {
    const val MODEL_ID = "whisper-small-int8/36050c46d777d46dc4b5f43f6d90574fc38f8732"
    const val NO_AUDIO_ID = "ovest/no-audio-track-verified/1"
    private const val ASSETS = "ovest-models/whisper-small-int8"
    private const val RATE = 16000
    private const val WINDOW = 480000
    // ASR is a single heavy local resident specialist. This does not serialize
    // unrelated Automation/Download/preview work.
    private val resident = Semaphore(1,true)
    private val stageGuard=Any()
    private var activeStage:File?=null
    private fun ready(c:Context,stop:()->Boolean,opening:Boolean=true){
        active(stop)
        NexusPhoneBudget.ready(c,CancellationSignal())
        if(!opening)return // resident allocation is already reflected in actual OS memory
        val info=ActivityManager.MemoryInfo()
        requireNotNull(c.getSystemService(ActivityManager::class.java)).getMemoryInfo(info)
        // Actual pinned graph bytes + complete decoder/cross attention cache
        // working set and conservative execution workspace, checked against
        // current OS reserve rather than a source-duration or file-size cap.
        val graphBytes=artifacts.getValue("encoder.onnx").first+artifacts.getValue("decoder.onnx").first
        val cacheBytes=12L*12L*64L*2L*4L*(1500L+448L)
        val working=Math.addExact(graphBytes,Math.addExact(cacheBytes*2,256L*1024*1024))
        if(info.lowMemory||info.availMem-info.threshold<working)throw IOException("Waiting for local OVEST memory capacity")
    }
    private fun acquire(stop:()->Boolean){
        while(true){
            active(stop)
            if(resident.tryAcquire(250,TimeUnit.MILLISECONDS))return
        }
    }
    private val artifacts = linkedMapOf(
        "encoder.onnx" to (92326160L to "a43a83f3c5361cd591cfa7c36f14b43cf7cb22f47a415cc14a8d557be800fa92"),
        "decoder.onnx" to (156750845L to "ec07c3cbb64172c39791e26ee870a65ac22b458c36722bfe2776b3dbf741e0c9"),
        "config.json" to (2227L to "457854d452f17661e197d74aee12b8e74fb75ba30ebfaa7426d0d61ea1e08a18"),
        "generation_config.json" to (3893L to "f538b28220c6a6d6f1af1458d4141cacb4ef4963df3de98a19490440c412ddf0"),
        "preprocessor_config.json" to (339L to "a6a76d28c93edb273669eb9e0b0636a2bddbb1272c3261e47b7ca6dfdbac1b8d"),
        "tokenizer.json" to (2480466L to "27fc476bfe7f17299480be2273fc0608e4d5a99aba2ab5dec5374b4482d1a566")
    )
    data class Result(val modelIdentity:String,val sourceSha:String,val trackIndex:Int,val durationUs:Long,
                      val cueCount:Int,val sha256:String,val bytes:Long,val modelWindows:Int=0)
    private fun active(stop:()->Boolean) {
        if (stop() || Thread.currentThread().isInterrupted) throw InterruptedIOException("Offline subtitle generation paused")
    }
    private fun digest(file:File,stop:()->Boolean):String {
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val block=ByteArray(131072)
            while(true){active(stop);val n=input.read(block);if(n<0)break;require(n>0);md.update(block,0,n)}
        }
        return md.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private fun exact(file:File,bytes:Long,sha:String,stop:()->Boolean)=
        file.isFile&&file.length()==bytes&&digest(file,stop)==sha

    @Synchronized private fun modelDirectory(c:Context,stop:()->Boolean):File {
        val dir=File(c.noBackupFilesDir,"ovest-models/36050c46d777d46dc4b5f43f6d90574fc38f8732").canonicalFile
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        for((name,pin) in artifacts){
            active(stop)
            val (length,sha)=pin
            val target=File(dir,name)
            if(exact(target,length,sha,stop))continue
            val temporary=File.createTempFile("verified-",null,dir)
            try{
                val source=try{c.assets.open("$ASSETS/$name")}catch(e:IOException){
                    throw IOException("Required local OVEST model is not packaged: $name",e)
                }
                source.use{input->temporary.outputStream().use{output->
                    val block=ByteArray(131072);var copied=0L
                    while(true){
                        active(stop);val n=input.read(block);if(n<0)break
                        require(n>0&&copied+n<=length){"OVEST artifact extent differs"}
                        if(NexusPhoneBudget.spendable(dir)<n)throw IOException("Waiting for private OVEST model storage")
                        output.write(block,0,n);copied+=n
                    }
                    require(copied==length);output.fd.sync()
                }}
                check(exact(temporary,length,sha,stop)){"OVEST artifact digest differs: $name"}
                active(stop)
                check(temporary.renameTo(target)){"Cannot retain verified OVEST model"}
            }finally{temporary.delete()}
        }
        return dir
    }

    /** Source time is established by the actual episode packet/clock witness. */
    private fun samplesFor(durationUs:Long):Long{
        require(durationUs>0)
        return Math.addExact(Math.multiplyExact(durationUs/1_000_000L,RATE.toLong()),
            ((durationUs%1_000_000L)*RATE+999_999L)/1_000_000L)
    }
    private fun millis(sample:Long):Long{
        require(sample>=0)
        return Math.addExact(Math.multiplyExact(sample/RATE,1000L),(sample%RATE)*1000L/RATE)
    }
    private fun srtTime(ms:Long):String=String.format(Locale.ROOT,"%02d:%02d:%02d,%03d",
        ms/3_600_000L,(ms/60_000L)%60,(ms/1000L)%60,ms%1000L)

    private data class Progress(val samples:Long,val cues:Int,val lastEnd:Long,val windows:Int,
                                val bytes:Long,val sha:String)
    private fun stage(c:Context,sourceSha:String,track:Int,origin:Long,duration:Long):File{
        require(sourceSha.matches(Regex("[0-9a-f]{64}")))
        val key=MessageDigest.getInstance("SHA-256").digest(
            "$sourceSha:$track:$origin:$duration:$MODEL_ID".toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it.toInt() and 255)}
        val parent=File(c.noBackupFilesDir,"nexus-ovest-transcripts").canonicalFile
        return File(parent,key).canonicalFile.also{require(it.parentFile==parent)}
    }
    private fun prefixDigest(file:File,bytes:Long,stop:()->Boolean):String{
        require(bytes>=0&&bytes<=file.length())
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use{input->
            val block=ByteArray(131072);var left=bytes
            while(left>0){active(stop);val n=input.read(block,0,min(left,block.size.toLong()).toInt())
                require(n>0);md.update(block,0,n);left-=n}
        }
        return md.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private fun progress(directory:File,total:Long,stop:()->Boolean):Progress{
        check(directory.isDirectory||directory.mkdirs()||directory.isDirectory)
        val partial=File(directory,"subtitle.srt.part")
        val receipt=AtomicFile(File(directory,"progress.json"))
        val row=try{receipt.openRead().use{JSONObject(it.bufferedReader(Charsets.UTF_8).readText())}}
                catch(_:IOException){null}catch(_:org.json.JSONException){null}
        val p=row?.let{data->runCatching{
            require(data.getString("schema")=="ovest-exact-model-window/1"&&data.getLong("total")==total)
            Progress(data.getLong("samples"),data.getInt("cues"),data.getLong("lastEnd"),
                data.getInt("modelWindows"),data.getLong("bytes"),data.getString("sha"))
        }.getOrNull()}
        if(p!=null&&p.samples in 0..total&&p.cues>=0&&p.lastEnd in 0..millis(p.samples)&&p.windows>=0&&
            p.bytes>=0&&p.sha.matches(Regex("[0-9a-f]{64}"))&&partial.isFile&&partial.length()>=p.bytes&&
            prefixDigest(partial,p.bytes,stop)==p.sha){
            if(partial.length()!=p.bytes)RandomAccessFile(partial,"rw").use{it.setLength(p.bytes);it.fd.sync()}
            return p
        }
        active(stop)
        // The partial transcript is derived work, never the owner's source.
        // An interrupted uncommitted suffix cannot be mistaken for a cue.
        RandomAccessFile(partial,"rw").use{it.setLength(0);it.fd.sync()}
        receipt.delete()
        return Progress(0,0,0,0,0,prefixDigest(partial,0,stop))
    }
    private fun checkpoint(directory:File,total:Long,samples:Long,cues:Int,lastEnd:Long,windows:Int,
                           writer:BufferedWriter,output:FileOutputStream,stop:()->Boolean){
        active(stop);require(samples in 0..total&&lastEnd in 0..millis(samples))
        writer.flush();output.fd.sync()
        val partial=File(directory,"subtitle.srt.part");val bytes=partial.length()
        val row=JSONObject().put("schema","ovest-exact-model-window/1").put("total",total)
            .put("samples",samples).put("cues",cues).put("lastEnd",lastEnd).put("modelWindows",windows)
            .put("bytes",bytes).put("sha",prefixDigest(partial,bytes,stop))
        val receipt=AtomicFile(File(directory,"progress.json"));val stream=receipt.startWrite()
        try{stream.write(row.toString().toByteArray(Charsets.UTF_8));receipt.finishWrite(stream)}
        catch(e:Throwable){receipt.failWrite(stream);throw e}
    }
    fun release(c:Context,sourceSha:String,trackIndex:Int,sourceOriginUs:Long,sourceDurationUs:Long){
        val directory=stage(c,sourceSha,trackIndex,sourceOriginUs,sourceDurationUs)
        // Other source inference does not prevent deleting a settled
        // text-only checkpoint. Never release the currently open exact stage.
        synchronized(stageGuard){
            if(activeStage==directory)return
            File(directory,"subtitle.srt.part").delete()
            AtomicFile(File(directory,"progress.json")).delete()
            directory.delete()
        }
    }

    /** At most one model aperture; unconsumed tail retained, never silently skipped. */
    private class Transcript(private val engine:NexusWhisperOfflineEngine,private val writer:BufferedWriter,
                             private val stop:()->Boolean,initial:Progress,private val ready:()->Unit,
                             private val committed:(Long,Int,Long,Int)->Unit){
        private val buffer=FloatArray(WINDOW)
        private var size=0
        private var base=initial.samples
        private var lastEnd=initial.lastEnd
        var cueCount=initial.cues;private set
        var windows=initial.windows;private set
        private fun commit()=committed(base,cueCount,lastEnd,windows)
        fun sample(value:Float){
            require(value.isFinite())
            buffer[size++]=value.coerceIn(-1f,1f)
            if(size==WINDOW)advance()
        }
        fun silence(count:Long){
            var remaining=count
            require(remaining>=0)
            while(remaining>0){
                active(stop)
                val n=min(remaining,(WINDOW-size).toLong()).toInt()
                Arrays.fill(buffer,size,size+n,0f)
                size+=n;remaining-=n
                if(size==WINDOW)advance()
            }
        }
        private fun advance(){
            active(stop);check(size>0)
            if((0 until size).all{buffer[it]==0f}){
                base=Math.addExact(base,size.toLong());size=0;commit();return // independently observed exact silent samples
            }
            ready()
            val decoded=engine.recognize(buffer.copyOf(size),stop)
            windows=Math.addExact(windows,1)
            val consumed=decoded.consumedSamples
            require(consumed in 1..size&&decoded.confidence.isFinite()){"Incomplete OVEST source clock"}
            require(decoded.cues.isNotEmpty()||decoded.noSpeech){"No supported speech/no-speech result"}
            var previous=0
            for(cue in decoded.cues){
                active(stop)
                require(cue.fromSample>=previous&&cue.untilSample>cue.fromSample&&cue.untilSample<=consumed&&cue.confidence.isFinite())
                val from=millis(Math.addExact(base,cue.fromSample.toLong()))
                val end=millis(Math.addExact(base,cue.untilSample.toLong()))
                val text=cue.text.trim().replace("\r\n","\n")
                require(from>=lastEnd&&end>from&&text.isNotBlank()&&text.none{Character.isISOControl(it)&&it!='\n'&&it!='\t'}){"Invalid observed OVEST cue"}
                // A plain SRT sidecar must not interpret recognized literal
                // angle-bracket fragments as author-provided subtitle markup.
                require('<' !in text&&'>' !in text&&text.lines().none{it.isBlank()}){"Unqualified literal subtitle markup"}
                cueCount=Math.addExact(cueCount,1)
                writer.write(cueCount.toString());writer.newLine()
                writer.write(srtTime(from)+" --> "+srtTime(end));writer.newLine()
                writer.write(text);writer.newLine();writer.newLine()
                lastEnd=end;previous=cue.untilSample
            }
            base=Math.addExact(base,consumed.toLong())
            if(consumed<size)System.arraycopy(buffer,consumed,buffer,0,size-consumed)
            size-=consumed
            commit()
        }
        fun finish(total:Long){
            while(size>0)advance()
            // The complete decoded source ended. Any remaining verified
            // video clock has no selected audio, not an inferred utterance.
            require(base<=total)
            if(base<total){base=total;commit()}
        }
    }

    /** Interpolate within the actual adjacent decoded PCM samples. Real clock
     * gaps become zero samples; never infer dialogue from an absent stream. */
    private class ResumeClockUnresolved:IOException("Seek did not reopen the committed subtitle clock")
    private class PcmClock(private val total:Long,private val origin:Long,private val transcript:Transcript,
                           private val resume:Long){
        var next=resume;private set
        private var priorPosition=Double.NaN
        private var priorValue=0f
        private var lastStep=1.0
        private var decodedFrames=0L
        private fun fill(before:Long){
            val limit=min(total,max(next,before))
            transcript.silence(limit-next);next=limit
        }
        private fun emit(value:Float){
            if(next<total){transcript.sample(value);next++}
        }
        fun offer(pts:Long,rate:Int,channels:Int,encoding:Int,buffer:ByteBuffer){
            require(rate>0&&channels>0)
            val stride=when(encoding){
                AudioFormat.ENCODING_PCM_16BIT->2
                AudioFormat.ENCODING_PCM_FLOAT->4
                else->throw IOException("Unsupported decoded main-audio PCM representation")
            }
            val frameBytes=Math.multiplyExact(channels,stride)
            require(buffer.remaining()%frameBytes==0){"Incomplete decoded PCM frame"}
            val count=buffer.remaining()/frameBytes
            decodedFrames=Math.addExact(decodedFrames,count.toLong())
            val step=RATE.toDouble()/rate
            val start=(pts.toDouble()-origin.toDouble())*RATE/1_000_000.0
            require(start.isFinite())
            for(i in 0 until count){
                var sum=0.0
                repeat(channels){
                    val v=if(stride==2)buffer.short.toDouble()/32768.0 else buffer.float.toDouble()
                    require(v.isFinite());sum+=v.coerceIn(-1.0,1.0)
                }
                val value=(sum/channels).toFloat()
                val position=start+i*step
                require(position<=total+max(2.0,step*2)){"Decoded main audio extends beyond verified source clock"}
                if(priorPosition.isNaN()){
                    if(resume>0&&position>resume+max(2.0,step*2))throw ResumeClockUnresolved()
                    fill(ceil(position).toLong())
                }else if(position<priorPosition-0.1){
                    throw IOException("Non-monotonic decoded main-audio clock")
                }else if(position>priorPosition+max(1.5,2.5*max(step,lastStep))){
                    // Actual discontinuity in timestamp evidence.
                    fill(ceil(position).toLong())
                }else if(position>priorPosition){
                    while(next<total&&next.toDouble()<=position+1e-8){
                        val f=((next-priorPosition)/(position-priorPosition)).coerceIn(0.0,1.0)
                        emit((priorValue+(value-priorValue)*f).toFloat())
                    }
                }
                if(next<total&&abs(next-position)<1e-8)emit(value)
                if(priorPosition.isNaN()||position>priorPosition){priorPosition=position;priorValue=value;lastStep=step}
            }
        }
        fun finish(lastPacketPts:Long){
            require(decodedFrames>0&&!priorPosition.isNaN()){"Selected audio decoder returned no actual PCM"}
            val lastPacketPosition=(lastPacketPts.toDouble()-origin.toDouble())*RATE/1_000_000.0
            require(priorPosition+lastStep+RATE/20.0>=lastPacketPosition){"Decoded main-audio stream did not reach its last input timestamp"}
            if(!priorPosition.isNaN()){
                val end=min(total,ceil(priorPosition+lastStep).toLong())
                while(next<end)emit(priorValue)
            }
            transcript.finish(total)
        }
    }

    private fun decode(source:File,track:Int,clock:PcmClock,origin:Long,resume:Long,
                       seek:Boolean,stop:()->Boolean){
        val extractor=MediaExtractor()
        var codec:MediaCodec?=null
        try{
            extractor.setDataSource(source.absolutePath)
            require(track in 0 until extractor.trackCount){"Selected original main audio is missing"}
            val format=extractor.getTrackFormat(track)
            val mime=format.getString(MediaFormat.KEY_MIME).orEmpty()
            require(mime.startsWith("audio/")){"Selected source track is not audio"}
            extractor.selectTrack(track)
            if(seek&&resume>0){
                val time=Math.addExact(origin,Math.addExact(Math.multiplyExact(resume/RATE,1_000_000L),
                    (resume%RATE)*1_000_000L/RATE))
                // Recover a preceding actual packet to preserve decoder
                // priming. This is a working overlap, not a duration cap.
                extractor.seekTo(max(0L,time-1_000_000L),MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val first=extractor.sampleTime
                if(first==-1L||first>time)extractor.seekTo(0L,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val decoder=MediaCodec.createDecoderByType(mime);codec=decoder
            decoder.configure(format,null,null,0);decoder.start()
            var inputEnded=false;var outputEnded=false
            var outputFormat:MediaFormat?=null
            var lastPts=0L
            var lastActivity=SystemClock.elapsedRealtime()
            val info=MediaCodec.BufferInfo()
            while(!outputEnded){
                active(stop)
                var progressed=false
                if(!inputEnded){
                    val index=decoder.dequeueInputBuffer(10_000)
                    if(index>=0){
                        val input=checkNotNull(decoder.getInputBuffer(index));input.clear()
                        val size=extractor.readSampleData(input,0)
                        if(size<0){decoder.queueInputBuffer(index,0,0,lastPts,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEnded=true}
                        else{
                            val pts=extractor.sampleTime
                            require(pts!=-1L){"Main audio has unresolved packet timestamps"}
                            decoder.queueInputBuffer(index,0,size,pts,0);lastPts=pts;extractor.advance()
                        }
                        progressed=true
                    }
                }
                val index=decoder.dequeueOutputBuffer(info,10_000)
                when{
                    index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED->{outputFormat=decoder.outputFormat;progressed=true}
                    index>=0->{
                        try{
                            if(info.size>0&&(info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                                val pcm=checkNotNull(decoder.getOutputBuffer(index)).duplicate().order(ByteOrder.LITTLE_ENDIAN)
                                require(info.offset>=0&&info.size>=0&&info.offset.toLong()+info.size<=pcm.capacity())
                                pcm.position(info.offset);pcm.limit(info.offset+info.size)
                                val f=outputFormat?:decoder.outputFormat
                                val rate=f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                val channels=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                val encoding=if(f.containsKey(MediaFormat.KEY_PCM_ENCODING))f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                                // Copy only one codec buffer so recognition
                                // never retains a media decoder-owned buffer.
                                val copy=ByteBuffer.allocate(info.size).order(ByteOrder.LITTLE_ENDIAN);copy.put(pcm);copy.flip()
                                val pts=info.presentationTimeUs
                                decoder.releaseOutputBuffer(index,false)
                                clock.offer(pts,rate,channels,encoding,copy)
                            }else decoder.releaseOutputBuffer(index,false)
                            outputEnded=(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0
                            progressed=true
                        }catch(e:Throwable){throw e}
                    }
                }
                if(progressed)lastActivity=SystemClock.elapsedRealtime()
                else if(SystemClock.elapsedRealtime()-lastActivity>30_000L)throw IOException("Main-audio decoder temporarily stopped progressing")
            }
            require(inputEnded){"Main audio ended before complete original packet input"}
            clock.finish(lastPts)
        }finally{
            codec?.let{runCatching{it.stop()};runCatching{it.release()}}
            extractor.release()
        }
    }

    fun generate(c:Context,source:File,expectedSha:String,mainAudioTrack:Int,sourceOriginUs:Long,
                 sourceDurationUs:Long,destination:File,stop:()->Boolean):Result {
        require(expectedSha.matches(Regex("[0-9a-f]{64}"))&&source.isFile&&source.canonicalFile!=destination.canonicalFile)
        require(destination.parentFile?.isDirectory==true)
        val length=source.length();val modified=source.lastModified()
        require(digest(source,stop)==expectedSha){"OVEST selected original changed"}
        val total=samplesFor(sourceDurationUs)
        val atomic=AtomicFile(destination)
        val raw=atomic.startWrite()
        var cues=0;var modelWindows=0;var identity=MODEL_ID;var expectedOutputSha:String?=null
        try{
            val writer=OutputStreamWriter(raw,Charsets.UTF_8).buffered()
            if(mainAudioTrack<0){
                require(mainAudioTrack==-1)
                val ex=MediaExtractor()
                try{
                    ex.setDataSource(source.absolutePath)
                    require((0 until ex.trackCount).none{ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true}){"Original main audio was not resolved"}
                }finally{ex.release()}
                identity=NO_AUDIO_ID
            }else{
                acquire(stop)
                try{
                    val directory=stage(c,expectedSha,mainAudioTrack,sourceOriginUs,sourceDurationUs)
                    synchronized(stageGuard){activeStage=directory}
                    val initial=progress(directory,total,stop)
                    val partial=File(directory,"subtitle.srt.part")
                    if(initial.samples<total){
                        ready(c,stop)
                        NexusWhisperOfflineEngine.open(modelDirectory(c,stop),stop).use{engine->
                            FileOutputStream(partial,true).use{journalOutput->
                                val journalWriter=OutputStreamWriter(journalOutput,Charsets.UTF_8).buffered()
                                val transcript=Transcript(engine,journalWriter,stop,initial,{ready(c,stop,false)}){samples,count,end,windows->
                                    checkpoint(directory,total,samples,count,end,windows,journalWriter,journalOutput,stop)
                                }
                                try{
                                    decode(source,mainAudioTrack,PcmClock(total,sourceOriginUs,transcript,initial.samples),
                                        sourceOriginUs,initial.samples,true,stop)
                                }catch(e:ResumeClockUnresolved){
                                    active(stop);require(progress(directory,total,stop)==initial){"Committed resume clock changed"}
                                    decode(source,mainAudioTrack,PcmClock(total,sourceOriginUs,transcript,initial.samples),
                                        sourceOriginUs,initial.samples,false,stop)
                                }
                            }
                        }
                    }
                    val complete=progress(directory,total,stop)
                    require(complete.samples==total&&partial.length()==complete.bytes){"Subtitle source clock is not completely observed"}
                    cues=complete.cues;modelWindows=complete.windows;expectedOutputSha=complete.sha
                    // Writer has no buffered output yet. Copy exact verified
                    // UTF-8 bytes from the completed private checkpoint so
                    // destination publication is atomic and lossless.
                    partial.inputStream().use{input->
                        val block=ByteArray(131072)
                        while(true){active(stop);val n=input.read(block);if(n<0)break;if(n>0)raw.write(block,0,n)}
                    }
                }finally{
                    synchronized(stageGuard){activeStage=null}
                    resident.release()
                }
            }
            writer.flush()
            active(stop)
            require(source.length()==length&&source.lastModified()==modified){"OVEST original changed during decoding"}
            atomic.finishWrite(raw)
        }catch(e:Throwable){atomic.failWrite(raw);throw e}
        val outputSha=digest(destination,stop)
        require(expectedOutputSha==null||expectedOutputSha==outputSha){"Final generated subtitle differs from committed model-window receipt"}
        return Result(identity,expectedSha,mainAudioTrack,sourceDurationUs,cues,outputSha,destination.length(),modelWindows)
    }
}
