package com.asterion.nexus

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import java.nio.ByteBuffer
import android.util.AtomicFile
import com.azrael.pixivdumpsync.NduCloudQueue
import com.openlocal.office.core.FgVideoSubtitles
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.nio.charset.CodingErrorAction
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale

/** Exact SRT and plain WebVTT companion production over the certified assembly clock.
 * No generated dialogue, guessed language, or lossy conversion of ASS,
 * bitmap subtitles, duplicate track variants or uncertain cue cuts. */
internal object NexusEpisodeSubtitleAssembly {
    const val KIND="nexus-episode-subtitle"
    const val MIME="application/x-subrip"
    const val VTT_MIME="text/vtt"
    fun compatibleName(mime:String,name:String)=when(mime){MIME->name.endsWith(".srt",true);VTT_MIME->name.endsWith(".vtt",true);else->false}
    private const val METHOD="exact-srt-timeline/1"
    private const val VTT_METHOD="exact-webvtt-timeline/1"
    private fun method(mime:String)=if(mime==VTT_MIME)VTT_METHOD else METHOD
    private data class Embedded(val source:NexusVideoExport.Source,val track:Int,val language:String,val mime:String)
    private data class Generated(val file:File,val sha:String,val bytes:Long,val cueCount:Long,val durationMs:Long,
                                 val model:String,val location:Long,val track:Int,val sourceOriginUs:Long,val durationUs:Long)
    private data class Input(val videoSha:String,val videoPath:String,val key:String,val row:FgTeraboxSearchIndex.HomeMedia?,
                             val embedded:Embedded?=null,val scope:String?=null,val mime:String=MIME,
                             val generated:Generated?=null,val silentLocation:Long?=null,val rejected:List<JSONObject> = emptyList())
    private data class Plan(val browser:String,val parent:String,val inputs:List<Input>)
    private data class Cue(val from:Long,val until:Long,val text:List<String>)
    private val clock=Regex("""(\d+):([0-5]\d):([0-5]\d),(\d{3}) --> (\d+):([0-5]\d):([0-5]\d),(\d{3})""")
    private fun root(c:Context)=File(c.noBackupFilesDir,"episode-subtitle-assembly").also{check(it.isDirectory||it.mkdirs()||it.isDirectory)}
    private fun file(c:Context,item:NexusRegistry.Item,companion:Boolean)=AtomicFile(File(root(c),(if(companion)"companion-" else "output-")+item.sha256+"-"+item.locationId+".json"))
    private fun read(f:AtomicFile):JSONObject?=if(f.baseFile.isFile||File(f.baseFile.path+".bak").isFile)
        JSONObject(f.readFully().toString(Charsets.UTF_8)) else null
    private fun write(f:AtomicFile,value:JSONObject){val out=f.startWrite();try{out.write(value.toString().toByteArray(Charsets.UTF_8));f.finishWrite(out)}catch(t:Throwable){f.failWrite(out);throw t}}
    private fun pin(input:Input)=JSONObject().put("videoSha",input.videoSha).put("videoPath",input.videoPath).put("key",input.key).also{p->
        val row=input.row
        if(row!=null)p.put("scope",row.scope).put("path",row.path).put("id",row.objectId).put("size",row.size)
            .put("modified",row.modified).put("md5",row.checksum).also{if(input.mime==VTT_MIME)it.put("mime",input.mime)}
        else if(input.generated!=null){val g=input.generated;p.put("scope",input.scope).put("generatedSha",g.sha)
            .put("generatedBytes",g.bytes).put("cueCount",g.cueCount).put("durationMs",g.durationMs)
            .put("model",g.model).put("sourceLocation",g.location).put("sourceTrack",g.track)
            .put("sourceOriginUs",g.sourceOriginUs).put("durationUs",g.durationUs)}
        else if(input.silentLocation!=null)p.put("scope",input.scope).put("silentSourceLocation",input.silentLocation)
        else{val embedded=checkNotNull(input.embedded);p.put("scope",input.scope).put("embeddedTrack",embedded.track)
            .put("language",embedded.language).put("mime",embedded.mime).put("sourceLocation",embedded.source.item.locationId)}
        if(input.rejected.isNotEmpty())p.put("rejectedCompatibleInputs",JSONArray(input.rejected))
    }
    @JvmStatic fun plainTimedText(mime:String?)=mime in setOf("text/3gpp","application/x-quicktime-tx3g")
    private fun embedded(source:NexusVideoExport.Source):List<Embedded>{
        if(source.otherTracks==0)return emptyList()
        val r=MediaExtractor()
        try{
            r.setDataSource(source.file.absolutePath)
            val found=ArrayList<Embedded>()
            for(i in 0 until r.trackCount){
                val f=r.getTrackFormat(i);val mime=f.getString(MediaFormat.KEY_MIME).orEmpty()
                if(!plainTimedText(mime))continue
                val language=NexusEpisodeLanguage.declared(f.getString(MediaFormat.KEY_LANGUAGE))
                if(language=="eng"||language=="en")found.add(Embedded(source,i,"eng",mime))
            }
            return found
        }finally{r.release()}
    }
    private fun plan(c:Context,ids:List<String>,locations:Map<String,Long>,generate:Boolean=false,
                     stop:()->Boolean={Thread.currentThread().isInterrupted},sourceDurations:Map<String,Long> = emptyMap()):Plan?{
        val registry=NexusRegistry(c);val all=ArrayList<Input>()
        val admitted=linkedMapOf<String,Pair<NexusVideoExport.Source,NexusRegistry.RemoteLocation>>()

        val folders=linkedSetOf<Pair<String,String>>()
        for(sha in ids){
            val item=registry.findLocation(locations[sha]?:0L,sha)?:continue
            val source=NexusVideoExport.sourceAt(c,sha,item.locationId)
            val internal=embedded(source)
            val remote=registry.exactVerifiedCloudLocation(item)
            if(remote==null){require(internal.isEmpty()){"Embedded subtitle assembly requires an exact publication folder"};continue}
            admitted[sha]=source to remote
            folders.add(remote.account to remote.path.substringBeforeLast('/').ifEmpty{"/"})
            val companions=FgVideoSubtitles.assemblyCompanions(c,remote.account,remote.path)
            for(row in companions){
                val mime=if(row.name.endsWith(".vtt",true))VTT_MIME else MIME
                val key=FgVideoSubtitles.assemblyTextKey(remote.path,row.name,mime)?:continue
                if(key !in setOf("en","eng","ovest","en.embedded","eng.embedded"))continue
                check(row.scope==remote.account&&row.size>0&&row.modified>0&&row.checksum!=null&&
                    FgTeraboxDocumentsProvider.revisionForUri(row.uri())!=null){"English subtitle companion revision is not certified."}
                all.add(Input(sha,remote.path,key,row,mime=mime))
            }
            for(text in internal)all.add(Input(sha,remote.path,"eng.embedded",null,text,remote.account))
        }
        if(!generate&&all.isEmpty())return null
        if(admitted.isEmpty())return null
        val folder=folders.singleOrNull()?:throw IOException("Subtitle companions require one exact selected publication folder.")
        // A single complete English rendition is wanted, preferably OVEST.
        // An unrelated language/version cannot veto that rendition.
        fun priority(input:Input)=when(input.key){"ovest"->0;"en","eng"->1;else->2}
        val chosen=ids.mapNotNull{sha->
            val candidates=all.filter{it.videoSha==sha}.sortedWith(compareBy<Input>({priority(it)},{if(it.mime==MIME)0 else 1},
                {it.row?.path.orEmpty()},{it.embedded?.track?:-1}))
            val rejected=mutableListOf<JSONObject>()
            val existing=candidates.firstOrNull{input->
                if(stop())throw InterruptedIOException("Subtitle selection interrupted")
                existingUsable(c,input,stop).also{if(!it)rejected.add(pin(input))}
            }
            if(existing!=null)return@mapNotNull existing.copy(rejected=rejected)
            if(!generate)return@mapNotNull null
            val (source,remote)=admitted[sha]?:throw IOException("Missing exact episode subtitle source")
            if(source.audioTracks.isEmpty())
                return@mapNotNull Input(sha,remote.path,"silent",null,scope=remote.account,silentLocation=source.item.locationId,rejected=rejected)
            val generated=generateInput(c,source,sourceDurations.getValue(sha),stop)
            Input(sha,remote.path,"eng.generated",null,scope=remote.account,generated=generated,rejected=rejected)
        }
        if(chosen.isEmpty()||chosen.all{it.silentLocation!=null&&it.rejected.isEmpty()})return null
        return Plan(folder.first,folder.second,chosen)
    }
    /** Called before the renderer. Unknown inventories/unsupported companion
     * formats do not silently become a plain A/V-only assembly. */
    fun validateInput(c:Context,ids:List<String>,locations:Map<String,Long>):Map<String,Set<Int>>{
        val selected=plan(c,ids,locations)?:return emptyMap()
        val result=linkedMapOf<String,MutableSet<Int>>()
        for(input in selected.inputs){
            val text=input.embedded?:continue
            // plan() already parsed the same exact embedded source and
            // admitted its complete cue roster. Do not decode it twice.
            result.getOrPut(input.videoSha){linkedSetOf()}.add(text.track)
        }
        return result
    }
    private fun stamp(m:MatchResult,n:Int):Long {
        val h=m.groupValues[n].toLong();val min=m.groupValues[n+1].toLong()
        val sec=m.groupValues[n+2].toLong();val ms=m.groupValues[n+3].toLong()
        return Math.addExact(Math.multiplyExact(h,3_600_000L),min*60_000L+sec*1000L+ms)
    }
    private fun format(value:Long):String=String.format(Locale.ROOT,"%02d:%02d:%02d,%03d",value/3_600_000,
        value/60_000%60,value/1000%60,value%1000)
    private fun reader(input:InputStream)=InputStreamReader(input,Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)).buffered()
    private fun cues(input:InputStream,receive:(Cue)->Unit):Long {
        var count=0L;var previous=-1L
        reader(input).use{r->
            while(true){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Subtitle assembly interrupted")
                var index=r.readLine()?:break
                if(count==0L)index=index.removePrefix("\uFEFF")
                if(index.isBlank())continue
                require(index.trim().matches(Regex("[0-9]+"))){"Unrecognised SRT cue number"}
                val timing=clock.matchEntire(r.readLine()?.trim().orEmpty())?:error("Unrecognised SRT clock")
                val from=stamp(timing,1);val until=stamp(timing,5)
                require(from>=previous&&until>from){"SRT cue order or duration is invalid"}
                val lines=ArrayList<String>()
                while(true){val line=r.readLine()?:break;if(line.isBlank())break;lines.add(line)}
                require(lines.isNotEmpty()){"Empty SRT cue"}
                receive(Cue(from,until,lines));previous=from;count++
            }
        }
        require(count>0){"Empty subtitle source"}
        return count
    }
    private val vttClock=Regex("""(?:(\d{2,}):)?([0-5]\d):([0-5]\d)\.(\d{3}) --> (?:(\d{2,}):)?([0-5]\d):([0-5]\d)\.(\d{3})""")
    private fun vttStamp(m:MatchResult,n:Int):Long {
        val h=m.groupValues[n].ifEmpty{"0"}.toLong()
        return Math.addExact(Math.multiplyExact(h,3_600_000L),m.groupValues[n+1].toLong()*60_000L+
            m.groupValues[n+2].toLong()*1000L+m.groupValues[n+3].toLong())
    }
    /** Strict self-contained WebVTT: preserve text and the format itself.
     * Timestamp maps, headers/comments, cue IDs/settings, markup, regions
     * and styles are intentionally not silently discarded or guessed. */
    private fun vttCues(input:InputStream,receive:(Cue)->Unit):Long {
        var count=0L;var previous=-1L
        reader(input).use{r->
            require(r.readLine()?.removePrefix("\uFEFF")=="WEBVTT"){"Unsupported WebVTT header or metadata"}
            require(r.readLine()==""){"WebVTT header metadata needs format-preserving treatment"}
            while(true){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Subtitle assembly interrupted")
                val line=r.readLine()?:break
                if(line.isEmpty())continue
                val m=vttClock.matchEntire(line)?:error("WebVTT cue metadata, styling or external clock is unsupported")
                val from=vttStamp(m,1);val until=vttStamp(m,5)
                require(from>=previous&&until>from){"WebVTT cue order or duration is invalid"}
                val lines=ArrayList<String>()
                while(true){
                    val value=r.readLine()?:break
                    if(value.isEmpty())break
                    require(!value.isBlank()&&"<" !in value&&">" !in value&&value.none{it.isISOControl()&&it!='\t'}){
                        "WebVTT markup or ambiguous cue text needs format-preserving treatment"}
                    lines.add(value)
                }
                require(lines.isNotEmpty()){"Empty WebVTT cue"}
                receive(Cue(from,until,lines));previous=from;count++
            }
        }
        require(count>0){"Empty subtitle source"}
        return count
    }
    private fun readCues(mime:String,input:InputStream,receive:(Cue)->Unit):Long=when(mime){
        MIME->cues(input,receive);VTT_MIME->vttCues(input,receive);else->error("Unsupported subtitle format")
    }
    private fun digest(cue:Cue,hash:MessageDigest){
        fun field(s:String){val bytes=s.toByteArray(Charsets.UTF_8);hash.update(bytes.size.toString().toByteArray());hash.update(0.toByte());hash.update(bytes)}
        field(cue.from.toString());field(cue.until.toString());field(cue.text.size.toString());cue.text.forEach(::field)
    }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun withCueClock(cue:Cue,intervals:List<NexusEpisodeJoinReview.Interval>):Cue? {
        val from=Math.multiplyExact(cue.from,1000L);val until=Math.multiplyExact(cue.until,1000L)
        val range=intervals.singleOrNull{span->from>=span.from&&until<=(span.until?:Math.addExact(span.from,span.end-span.start))}
            ?:return null
        // The independently reopened video receipt defines output start.
        // Do not stretch, truncate or silently shift a cue outside it.
        val start=Math.addExact(range.start,from-range.from)
        val end=Math.addExact(range.start,until-range.from)
        require(start>=range.start&&end<=range.end&&end>start){"Subtitle cue does not fit verified output clock"}
        val mappedFrom=start/1000;val mappedUntil=end/1000
        require(mappedUntil>mappedFrom)
        return Cue(mappedFrom,mappedUntil,cue.text)
    }
    /** MP4 timed text states have an explicit next presentation sample.
     * Only plain text with complete interval endpoints is accepted. Styling
     * boxes, encrypted data, missing clear/next state or an ambiguous origin
     * must remain in the original rather than being reduced to SRT. */
    private fun readEmbedded(input:Embedded,receive:(Cue)->Unit):Long{
        val source=input.source;val r=MediaExtractor()
        val origin:Long
        try{
            r.setDataSource(source.file.absolutePath)
            r.selectTrack(source.videoTrack);source.audioTracks.firstOrNull()?.let{r.selectTrack(it.index)}
            require(r.sampleTrackIndex>=0){"Source presentation clock absent"}
            origin=r.sampleTime
        }finally{r.release()}
        val text=MediaExtractor()
        try{
            text.setDataSource(source.file.absolutePath)
            val f=text.getTrackFormat(input.track)
            require(f.getString(MediaFormat.KEY_MIME)==input.mime&&NexusEpisodeLanguage.declared(f.getString(MediaFormat.KEY_LANGUAGE))==input.language)
            // Default display metadata may be present, but explicitly styled
            // samples and custom positioning are not compatible plain text.
            val initialization=f.getByteBuffer("csd-0")?.duplicate()
            if(initialization!=null&&initialization.remaining()>=48){
                val data=ByteArray(initialization.remaining());initialization.get(data)
                // Default style flags and custom placement (ExoPlayer tx3g sample description).
                require((data[0].toInt() and 0x20)==0&&data[24].toInt()==0){"Styled timed-text defaults need format-preserving export"}
            }
            text.selectTrack(input.track)
            var previous=-1L;var pending:Pair<Long,List<String>>?=null;var count=0L
            while(text.sampleTrackIndex>=0){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Embedded subtitle transfer interrupted")
                val time=Math.subtractExact(text.sampleTime,origin)
                require(time>=0&&time>previous){"Invalid embedded subtitle presentation clock"}
                pending?.let{cue->
                    val from=cue.first/1000L;val until=time/1000L
                    require(until>from){"Sub-millisecond subtitle cue is not representable"}
                    receive(Cue(from,until,cue.second));count++
                }
                val length=text.sampleSize
                require(length in 0L..65537L&&(text.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME))==0){
                    "Unsupported or encrypted timed-text sample"}
                if(length==0L)pending=null
                else{
                    require(length>=2L);val packet=ByteBuffer.allocateDirect(length.toInt())
                    require(text.readSampleData(packet,0).toLong()==length)
                    packet.position(0);packet.limit(length.toInt())
                    val bytes=ByteArray(length.toInt());packet.get(bytes)
                    val chars=((bytes[0].toInt() and 255) shl 8) or (bytes[1].toInt() and 255)
                    require(chars==bytes.size-2){"Styled or malformed timed-text sample"}
                    if(chars==0)pending=null
                    else{
                        val encoding=if(chars>=2&&((bytes[2].toInt() and 255)==0xfe&&(bytes[3].toInt() and 255)==0xff||
                            (bytes[2].toInt() and 255)==0xff&&(bytes[3].toInt() and 255)==0xfe))Charsets.UTF_16 else Charsets.UTF_8
                        val value=encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes,2,chars)).toString()
                        val lines=value.replace("\r\n","\n").replace('\r','\n').split('\n')
                        require(lines.isNotEmpty()&&lines.none{line->line.isBlank()||line.any{it.isISOControl()&&it!='\t'}}){
                            "Embedded subtitle text cannot be exported without altering it"}
                        pending=time to lines
                    }
                }
                previous=time;if(!text.advance())break
            }
            require(pending==null&&count>0L){"Embedded subtitle track has no explicit final cue endpoint"}
            return count
        }finally{text.release()}
    }
    private fun generateInput(c:Context,source:NexusVideoExport.Source,durationUs:Long,stop:()->Boolean):Generated{
        val track=source.audioTracks.first().index
        val model=NexusOvestOffline.MODEL_ID
        val extractor=MediaExtractor()
        val originUs=try{
            extractor.setDataSource(source.file.absolutePath)
            extractor.selectTrack(source.videoTrack);extractor.selectTrack(track)
            require(extractor.sampleTrackIndex>=0){"Source presentation origin unavailable"}
            extractor.sampleTime
        }finally{extractor.release()}
        require(durationUs>0)
        NexusStandaloneVideoStage.recordInference(c,source,track,originUs,durationUs)
        val key=NexusOriginalStore.sourceKey("ovest-generated-subtitle/1:${source.item.sha256}:${source.item.locationId}:$track:$originUs:$durationUs:$model")
        val dir=File(root(c),"generated").also{check(it.isDirectory||it.mkdirs()||it.isDirectory)}
        val target=File(dir,"$key.srt")
        val receipt=AtomicFile(File(dir,"$key.json"))
        fun sha(file:File):String {
            val digest=MessageDigest.getInstance("SHA-256")
            file.inputStream().use{input->
                val buffer=ByteArray(128*1024)
                while(true){if(stop())throw InterruptedIOException("English subtitle generation interrupted")
                    val n=input.read(buffer);if(n<0)break;if(n>0)digest.update(buffer,0,n)}
            }
            return hex(digest.digest())
        }
        fun inspect(file:File,durationMs:Long):Long=if(file.length()==0L)0L else file.inputStream().use{stream->
            cues(stream){cue->require(cue.from>=0&&cue.until<=durationMs){"Generated subtitle falls outside the observed source clock"}}
        }
        val prior=runCatching{read(receipt)}.getOrNull()
        if(prior!=null){
            val expected=prior.getString("sha");val length=prior.getLong("bytes")
            if(prior.getString("sourceSha")==source.item.sha256&&prior.getLong("location")==source.item.locationId&&
                prior.getInt("track")==track&&prior.getString("model")==model&&prior.optLong("originUs",Long.MIN_VALUE)==originUs&&
                prior.optLong("durationUs",-1L)==durationUs&&target.isFile&&target.length()==length&&sha(target)==expected){
                val duration=prior.getLong("durationMs");val count=inspect(target,duration)
                if(count==prior.getLong("cueCount")){
                    runCatching{NexusOvestOffline.release(c,source.item.sha256,track,originUs,durationUs)}
                    return Generated(target,expected,length,count,duration,model,source.item.locationId,track,originUs,durationUs)
                }
            }
        }
        if(stop())throw InterruptedIOException("English subtitle generation interrupted")
        val staged=File.createTempFile("ovest-",".srt",dir)
        try{
            val observed=NexusOvestOffline.generate(c,source.file,source.item.sha256,track,originUs,durationUs,staged,stop)
            require(observed.modelIdentity==model&&observed.sourceSha==source.item.sha256&&observed.trackIndex==track&&
                observed.durationUs==durationUs){"Generated English subtitle belongs to another original or clock"}
            val duration=durationUs/1000L
            val count=inspect(staged,duration)
            require(count==observed.cueCount.toLong()){"Generated English subtitle cue roster changed"}
            val digest=sha(staged);val bytes=staged.length()
            require(bytes==observed.bytes&&digest==observed.sha256){"Generated English subtitle bytes differ from the actual inference receipt"}
            RandomAccessFile(staged,"rw").use{it.fd.sync()}
            // Atomic rename then atomic receipt. A crash between these two
            // leaves no accepted checkpoint and repeats generation safely.
            android.system.Os.rename(staged.absolutePath,target.absolutePath)
            write(receipt,JSONObject().put("sourceSha",source.item.sha256).put("location",source.item.locationId)
                .put("track",track).put("model",model).put("sha",digest).put("bytes",bytes)
                .put("durationMs",duration).put("durationUs",durationUs).put("originUs",originUs).put("cueCount",count))
            // The final source-bound SRT receipt is now durable; only now
            // discard the model's separate text-only restart checkpoint.
            runCatching{NexusOvestOffline.release(c,source.item.sha256,track,originUs,durationUs)}
            return Generated(target,digest,bytes,count,duration,model,source.item.locationId,track,originUs,durationUs)
        }finally{staged.delete()}
    }

    private val checkedExisting=android.util.LruCache<String,Boolean>(256)
    /** A higher-priority but malformed subtitle must not starve a valid
     * lower-priority source. Only positively verified format defects can
     * be skipped. Interrupted transport, changed checksum or missing bytes
     * remain retryable and never masquerade as an absent translation. */
    private fun existingUsable(c:Context,input:Input,stop:()->Boolean):Boolean{
        val key=NexusCorpusProtocol.digest(pin(input))
        checkedExisting.get(key)?.let{return it}
        fun malformed(e:Exception)=e is IllegalArgumentException||e is IllegalStateException||
            e is ArithmeticException||e is java.nio.charset.CharacterCodingException
        val row=input.row
        val usable=if(row==null){
            try{readEmbedded(checkNotNull(input.embedded)){};true}
            catch(e:Exception){if(stop()||Thread.currentThread().isInterrupted||!malformed(e))throw e;false}
        }else{
            val hash=MessageDigest.getInstance("MD5");var bytes=0L
            val source=c.contentResolver.openInputStream(row.uri())?:throw IOException("Subtitle original unavailable")
            val counted=object:FilterInputStream(source){
                override fun read():Int=super.read().also{if(it>=0)bytes++}
                override fun read(b:ByteArray,off:Int,len:Int):Int=super.read(b,off,len).also{if(it>0)bytes+=it}
            }
            DigestInputStream(counted,hash).use{verified->
                // The parser closes its reader; retain the exact stream to
                // finish verification even if parsing stopped at a bad cue.
                val reader=object:FilterInputStream(verified){override fun close()=Unit}
                val parsed=try{readCues(input.mime,reader){};true}
                    catch(e:Exception){if(stop()||Thread.currentThread().isInterrupted||!malformed(e))throw e;false}
                val buffer=ByteArray(64*1024)
                while(true){
                    if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Subtitle selection interrupted")
                    val n=verified.read(buffer);if(n<0)break;if(n==0)continue
                }
                if(bytes!=row.size||!hex(hash.digest()).equals(row.checksum,true))
                    throw IOException("Subtitle original changed during selection")
                parsed
            }
        }
        checkedExisting.put(key,usable)
        return usable
    }

    private fun verifiedRead(c:Context,input:Input,receive:(Cue)->Unit):Long{
        if(input.silentLocation!=null)return 0
        input.generated?.let{g->
            fun matches()=if(g.bytes==0L)g.file.isFile&&g.file.length()==0L&&g.sha==hex(MessageDigest.getInstance("SHA-256").digest())
                else NexusOriginalStore.matches(g.file,g.bytes,g.sha)
            require(matches()){"Generated English subtitle checkpoint changed"}
            val count=if(g.bytes==0L)0L else g.file.inputStream().use{cues(it,receive)}
            require(count==g.cueCount&&matches()){"Generated English subtitle checkpoint changed during read"}
            return count
        }
        input.embedded?.let{return readEmbedded(it,receive)}
        val row=checkNotNull(input.row)
        val md5=MessageDigest.getInstance("MD5");var bytes=0L
        val raw=c.contentResolver.openInputStream(row.uri())?:throw IOException("Subtitle original unavailable")
        val counted=object:FilterInputStream(raw){
            override fun read():Int=super.read().also{if(it>=0)bytes++}
            override fun read(b:ByteArray,off:Int,len:Int):Int=super.read(b,off,len).also{if(it>0)bytes+=it}
        }
        val count=DigestInputStream(counted,md5).use{readCues(input.mime,it,receive)}
        require(bytes==row.size&&hex(md5.digest()).equals(row.checksum,true)){"Subtitle original checksum changed"}
        return count
    }
    /** Actual generated file is reopened and every normalized cue independently
     * hashed before it may be staged for ordinary TeraBox publication. */
    @Synchronized fun prepare(c:Context,output:NexusRegistry.Item,ids:List<String>,locations:Map<String,Long>,journal:String,encoded:Boolean,
                              stop:()->Boolean={Thread.currentThread().isInterrupted}){
        val renderer=File(File(c.filesDir,if(encoded)"nexus-video-projects" else "nexus-assemblies"),"$journal.json")
        val proof=AtomicFile(renderer).openRead().use{JSONObject(NexusEpisodeResources.readReceipt(it,"Subtitle assembly clock").toString(Charsets.UTF_8))}
        check(proof.getString("state")=="INDEXED"&&NexusMediaOutputProof.read(proof).sha256()==output.sha256)
        NexusEpisodeJoinReview.requireLocations(proof,ids,ids.map{locations.getValue(it)},encoded)
        val durations=ids.associateWith{sha->
            if(!encoded){
                val rows=proof.getJSONArray("sources")
                val row=(0 until rows.length()).map(rows::getJSONObject).single{it.getString("sha256")==sha}
                row.getLong("source_duration_us").also{require(it>0L)}
            }else Math.multiplyExact(NexusVideoExport.sourceAt(c,sha,locations.getValue(sha)).duration,1000L)
        }
        val plan=plan(c,ids,locations,true,stop,durations)?:return
        val sourcePins=JSONArray(plan.inputs.map(::pin))
        val prior=read(file(c,output,false))
        if(prior!=null){
            check(prior.getString("method")==METHOD&&prior.getString("outputSha")==output.sha256&&
                prior.getLong("outputLocation")==output.locationId&&NexusCorpusProtocol.canonical(prior.getJSONArray("inputs"))==NexusCorpusProtocol.canonical(sourcePins))
            companions(c,output).forEach{check(admitted(c,it))}
            return
        }
        val internal=plan.inputs.filter{it.embedded!=null}.groupBy{it.videoSha}
        if(internal.isNotEmpty()&&!encoded){
            val rows=proof.getJSONArray("sources")
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val expected=internal[row.getString("sha256")]?.map{checkNotNull(it.embedded).track}?.toSet().orEmpty()
                val tracks=row.optJSONArray("exported_text_tracks")?:JSONArray()
                check((0 until tracks.length()).map(tracks::getInt).toSet()==expected&&tracks.length()==expected.size){
                    "Renderer subtitle admission roster changed"}
            }
        }
        val spans=NexusEpisodeJoinReview.intervals(proof,encoded).groupBy{it.sha}
        val rawRepeats=if(encoded)proof.optJSONArray("review_evidence")?:JSONArray()else proof.optJSONArray("exact_repeat_proofs")?:JSONArray()
        val exact=JSONArray()
        for(i in 0 until rawRepeats.length()){
            val row=rawRepeats.getJSONObject(i)
            if(row.optString("method") in setOf(NexusEpisodeProofReceipt.METHOD,"editor-retained-exact-av/1"))
                exact.put(JSONObject(row.toString()).put("method",NexusEpisodeProofReceipt.METHOD))
        }
        val repeats=NexusEpisodeRetirementProof.repeats(exact)
        val registry=NexusRegistry(c);val generated=JSONArray()
        val title=output.displayName.substringBeforeLast('.')
        run {
            val track=plan.inputs
            // Different episodes can have English subtitle representations
            // from different containers. Produce one English timeline, not
            // an incomplete separate output per extension or filename.
            val key=if(track.all{it.key=="ovest"})"ovest" else "eng"
            val mime=if(track.any{it.mime==VTT_MIME})VTT_MIME else MIME
            val extension=if(mime==VTT_MIME)".vtt" else ".srt"
            val temp=File.createTempFile("episode-subtitles-",extension,c.cacheDir)
            try{
                val expected=MessageDigest.getInstance("SHA-256");var count=0L;var removed=0L
                val requiredWitness=hashMapOf<String,Int>();val observedWitness=hashMapOf<String,Int>()
                fun witnessKey(sha:String,cue:Cue):String{
                    val h=MessageDigest.getInstance("SHA-256");digest(cue,h);return sha+":"+hex(h.digest())
                }
                temp.bufferedWriter(Charsets.UTF_8).use{writer->
                    if(mime==VTT_MIME)writer.appendLine("WEBVTT").appendLine()
                    for(input in track){
                        val intervals=spans.getValue(input.videoSha)
                        verifiedRead(c,input){original->
                            // Mixed WebVTT and SRT can be represented exactly
                            // only when the SRT text needs no format-specific
                            // markup, entities, or formatting controls.
                            if(mime==VTT_MIME&&input.mime!=VTT_MIME)
                                require(original.text.none{line->line.any{it in "<>&"||it.isISOControl()&&it!='\t'}}){
                                    "An English subtitle's markup requires a format-preserving treatment"}
                            val from=Math.multiplyExact(original.from,1000L);val until=Math.multiplyExact(original.until,1000L)
                            val mapped=withCueClock(original,intervals)
                            if(mapped!=null){
                                if(repeats.any{it.witness==input.videoSha&&from>=it.witnessFrom&&until<=it.witnessUntil}){
                                    val k=witnessKey(input.videoSha,original)
                                    observedWitness[k]=(observedWitness[k]?:0)+1
                                }
                                digest(mapped,expected)
                                count++
                                if(mime==MIME)writer.appendLine(count.toString())
                                fun time(ms:Long)=format(ms).let{if(mime==VTT_MIME)it.replace(',','.') else it}
                                writer.appendLine(time(mapped.from)+" --> "+time(mapped.until))
                                mapped.text.forEach{writer.appendLine(it)};writer.appendLine()
                            }else{
                                // Removing an A/V repeat does not automatically
                                // remove its subtitle. Retain the same wording
                                // AND exact cue interval in the surviving copy.
                                val repeat=repeats.singleOrNull{it.sha==input.videoSha&&from>=it.from&&until<=it.until&&
                                    it.until-it.from==it.witnessUntil-it.witnessFrom}
                                    ?:throw IOException("A removed interval contains an unproven subtitle cue. Originals retained.")
                                val a=repeat.witnessFrom+from-repeat.from;val b=repeat.witnessFrom+until-repeat.from
                                require(a%1000L==0L&&b%1000L==0L)
                                val k=witnessKey(repeat.witness,Cue(a/1000,b/1000,original.text))
                                // One surviving exact cue can witness its copy
                                // in several episodes, but not a different cue.
                                val obligation=input.videoSha+":"+k
                                requiredWitness[obligation]=(requiredWitness[obligation]?:0)+1
                                removed++
                            }
                        }
                    }
                }
                check(requiredWitness.all{(key,quantity)->(observedWitness[key.substringAfter(':')]?:0)>=quantity}){
                    "A removed subtitle cue has no exact retained wording and clock witness; originals retained."
                }
                if(count==0L){
                    require(track.all{it.silentLocation!=null||it.generated?.cueCount==0L}){"No complete retained English subtitle cues"}
                }else{
                val reopened=MessageDigest.getInstance("SHA-256")
                val observed=temp.inputStream().use{readCues(mime,it){cue->digest(cue,reopened)}}
                val expectedDigest=hex(expected.digest())
                check(observed==count&&hex(reopened.digest())==expectedDigest){"Generated subtitle readback differed"}
                val name=title+(if(key=="unlabelled")"" else ".$key")+extension
                val origin=NexusOriginalStore.sourceKey("episode-subtitle/1:${output.sha256}:${output.locationId}:$key:$expectedDigest"+if(mime==VTT_MIME)":vtt" else "")
                val item=temp.inputStream().use{registry.ingestForPublication(it,name,mime,KIND,"device",origin,temp.length(),null)}
                registry.linkDerivative(item.sha256,output.sha256,"derived_from",method(mime))
                val entry=JSONObject().put("sha",item.sha256).put("location",item.locationId).put("name",name)
                    .put("bytes",item.length).put("cueCount",count).put("retainedDuplicateCues",removed).put("cueDigest",expectedDigest)
                    .also{if(mime==VTT_MIME)it.put("mime",mime).put("timeline",method(mime))}
                write(file(c,item,true),JSONObject().put("method",METHOD).put("outputSha",output.sha256)
                    .put("outputLocation",output.locationId).put("browser",plan.browser).put("parent",plan.parent).put("companion",entry))
                generated.put(entry)
                }
            }finally{temp.delete()}
        }
        write(file(c,output,false),JSONObject().put("method",METHOD).put("outputSha",output.sha256)
            .put("outputLocation",output.locationId).put("browser",plan.browser).put("parent",plan.parent)
            .put("inputs",sourcePins).put("companions",generated))
    }
    /** Standalone publication uses the same admitted sidecar custody
     * contract as assembly, but never republishes the source movie. */
    private fun standalonePin(row:JSONObject):com.openlocal.office.core.FgCloudRevision.Selection =
        com.openlocal.office.core.FgCloudRevision.Selection(row.getString("path"),row.getLong("id"),
            row.getLong("size"),row.getLong("modified"),row.getString("md5"))
    private fun standaloneCurrent(c:Context,video:NexusRegistry.Item,all:JSONObject,live:Boolean):Boolean=runCatching{
        val binding=all.getJSONObject("standalone")
        val pin=standalonePin(binding)
        val account=binding.getString("scope")
        check(all.getString("browser")==account&&all.getString("parent")==pin.path.substringBeforeLast('/').ifEmpty{"/"})
        val remote=NexusRegistry(c).exactVerifiedCloudLocation(video)
        check(remote!=null&&remote.account==account&&remote.path==pin.path&&remote.fsId==pin.objectId&&
            remote.length==pin.size&&remote.md5.equals(pin.md5,true))
        if(live){
            val client=com.openlocal.office.core.FgTeraboxClient.forScope(c,account);client.requireScope(account)
            pin.requireDetails(client.selectedFileMetadata(pin.path));client.requireScope(account)
            if(all.has("companions")){
                val names=all.getJSONArray("companions").let{a->(0 until a.length()).map{a.getJSONObject(it).getString("name")}.toSet()}
                check(FgVideoSubtitles.assemblyCompanions(c,account,pin.path).none{row->
                    row.name !in names&&row.checksum!=null&&row.size>0&&FgVideoSubtitles.englishCompanion(pin.path,row.name)
                }){"A matching English subtitle already exists"}
            }
        }
        true
    }.getOrDefault(false)
    /** The actual remote send holds this read lease until commit, not just
     * during inference or initial enqueue. Group rename/delete cannot split
     * a verified English companion from its exact original. */
    fun sourceLease(c:Context,item:NexusRegistry.Item):Closeable?{
        if(item.sourceKind!=KIND)return null
        val own=read(file(c,item,true))?:return null
        val video=NexusRegistry(c).findLocation(own.getLong("outputLocation"),own.getString("outputSha"))?:return null
        val all=receipt(c,video)?:return null
        val binding=all.optJSONObject("standalone")?:return null
        val pin=standalonePin(binding)
        val account=binding.getString("scope")
        check(!NexusSubtitleGroupOrganization.conflicts(c,account,pin.path,pin.objectId)){"Source subtitle group is being organized"}
        val lease=com.openlocal.office.core.FgActiveOriginalUse.read(c,account,pin.path,pin.objectId)
        if(NexusSubtitleGroupOrganization.conflicts(c,account,pin.path,pin.objectId)||!standaloneCurrent(c,video,all,true)){
            lease.close();error("Original revision or subtitle destination changed")
        }
        return lease
    }
    fun hasStandalone(c:Context,item:NexusRegistry.Item):Boolean=runCatching{
        val row=receipt(c,item)?:return@runCatching false
        row.has("standalone")&&standaloneCurrent(c,item,row,false)
    }.getOrDefault(false)
    private fun standaloneBinding(account:String,pin:com.openlocal.office.core.FgCloudRevision.Selection)=JSONObject()
        .put("scope",account).put("path",pin.path).put("id",pin.objectId).put("size",pin.size).put("modified",pin.modified).put("md5",pin.md5)
    private fun archiveStandalone(c:Context,video:NexusRegistry.Item,prior:JSONObject){
        val old=prior.getJSONObject("standalone")
        val key=NexusOriginalStore.sourceKey(NexusCorpusProtocol.canonical(old))
        write(AtomicFile(File(root(c),"prior-${video.sha256}-${video.locationId}-$key.json")),prior)
    }
    private fun commitStandalone(c:Context,video:NexusRegistry.Item,account:String,
                                 pin:com.openlocal.office.core.FgCloudRevision.Selection,g:Generated?){
        val parent=pin.path.substringBeforeLast('/').ifEmpty{"/"}
        val binding=standaloneBinding(account,pin)
        val input=if(g==null)Input(video.sha256,pin.path,"silent",null,scope=account,silentLocation=video.locationId)
            else Input(video.sha256,pin.path,"eng.generated",null,scope=account,generated=g)
        val out=JSONObject().put("method",METHOD).put("outputSha",video.sha256).put("outputLocation",video.locationId)
            .put("browser",account).put("parent",parent).put("standalone",binding).put("inputs",JSONArray().put(this.pin(input)))
        check(standaloneCurrent(c,video,out,true))
        val entries=JSONArray()
        if(g!=null&&g.cueCount>0){
            val name=pin.path.substringAfterLast('/').substringBeforeLast('.')+".eng.srt"
            val origin=NexusOriginalStore.sourceKey("standalone-ovest/1:${video.sha256}:${video.locationId}:${pin.path}:${g.sha}:${g.model}")
            val registry=NexusRegistry(c)
            val item=g.file.inputStream().use{registry.ingestForPublication(it,name,MIME,KIND,"device",origin,g.bytes,g.sha)}
            check(item.sha256==g.sha&&item.length==g.bytes)
            registry.linkDerivative(item.sha256,video.sha256,"derived_from","offline-ovest/1")
            val cueHash=MessageDigest.getInstance("SHA-256")
            val observed=g.file.inputStream().use{cues(it){cue->digest(cue,cueHash)}}
            check(observed==g.cueCount)
            val entry=JSONObject().put("sha",item.sha256).put("location",item.locationId).put("name",name)
                .put("bytes",item.length).put("cueCount",g.cueCount).put("retainedDuplicateCues",0L).put("cueDigest",hex(cueHash.digest()))
            write(file(c,item,true),JSONObject().put("method",METHOD).put("outputSha",video.sha256)
                .put("outputLocation",video.locationId).put("browser",account).put("parent",parent).put("companion",entry))
            entries.put(entry)
        }
        write(file(c,video,false),out.put("companions",entries))
    }
    /** A verified move of the same original can reuse its existing English
     * inference without another video read. A changed SHA/location or
     * missing checkpoint does not inherit this proof. */
    @Synchronized fun rebindStandalone(c:Context,video:NexusRegistry.Item,account:String,
                                      pin:com.openlocal.office.core.FgCloudRevision.Selection):Boolean{
        val prior=receipt(c,video)?:return false
        if(!prior.has("standalone"))return false
        if(standaloneCurrent(c,video,prior,false))return true
        val old=prior.getJSONObject("standalone");val oldPin=standalonePin(old)
        if(old.getString("scope")!=account||oldPin.objectId!=pin.objectId||oldPin.size!=pin.size||oldPin.md5!=pin.md5)return false
        val input=prior.getJSONArray("inputs").getJSONObject(0)
        if(input.optLong("silentSourceLocation")==video.locationId){
            archiveStandalone(c,video,prior);commitStandalone(c,video,account,pin,null);return true
        }
        if(input.optLong("sourceLocation")!=video.locationId||input.optString("videoSha")!=video.sha256||
            input.optString("model")!=NexusOvestOffline.MODEL_ID)return false
        val track=input.getInt("sourceTrack");val origin=input.getLong("sourceOriginUs");val duration=input.getLong("durationUs")
        val model=input.getString("model");val bytes=input.getLong("generatedBytes");val sha=input.getString("generatedSha")
        val count=input.getLong("cueCount");val key=NexusOriginalStore.sourceKey("ovest-generated-subtitle/1:${video.sha256}:${video.locationId}:$track:$origin:$duration:$model")
        val file=File(File(root(c),"generated"),"$key.srt")
        val valid=if(bytes==0L)file.isFile&&file.length()==0L&&sha==hex(MessageDigest.getInstance("SHA-256").digest())
            else NexusOriginalStore.matches(file,bytes,sha)
        if(!valid)return false
        val generated=Generated(file,sha,bytes,count,input.getLong("durationMs"),model,video.locationId,track,origin,duration)
        archiveStandalone(c,video,prior);commitStandalone(c,video,account,pin,generated)
        return true
    }
    @Synchronized fun prepareStandalone(c:Context,source:NexusVideoExport.Source,account:String,
                        pin:com.openlocal.office.core.FgCloudRevision.Selection,stop:()->Boolean){
        check(pin.md5!=null)
        val video=source.item
        if(rebindStandalone(c,video,account,pin))return
        val prior=receipt(c,video)
        if(prior!=null){
            check(prior.has("standalone")){"Stored subtitle belongs to another output"}
            val old=prior.getJSONObject("standalone");val oldPin=standalonePin(old)
            check(old.getString("scope")==account&&oldPin.objectId==pin.objectId&&oldPin.size==pin.size&&oldPin.md5==pin.md5)
            archiveStandalone(c,video,prior)
        }
        if(source.audioTracks.isEmpty()){
            // SourceAt actually inspected every native track and established
            // absence of audio for these exact immutable original bytes.
            commitStandalone(c,video,account,pin,null);return
        }
        val extractor=MediaExtractor()
        val duration=try{
            extractor.setDataSource(source.file.absolutePath)
            listOf(source.videoTrack,source.audioTracks.first().index).maxOf{index->
                val format=extractor.getTrackFormat(index)
                require(format.containsKey(MediaFormat.KEY_DURATION)){"Original main playback duration is not independently known"}
                format.getLong(MediaFormat.KEY_DURATION).also{require(it>0L)}
            }
        }finally{extractor.release()}
        val g=generateInput(c,source,duration,stop)
        commitStandalone(c,video,account,pin,g)
    }
    fun standaloneNames(c:Context,video:NexusRegistry.Item):Set<String> = runCatching{
        val row=checkNotNull(receipt(c,video));if(!row.has("standalone"))emptySet()
        else row.getJSONArray("companions").let{a->(0 until a.length()).map{a.getJSONObject(it).getString("name")}.toSet()}
    }.getOrDefault(emptySet())
    /** Returns COMPLETE only when no dialogue was independently observed or
     * all actual remote subtitle bytes have been certified. */
    fun publishStandalone(c:Context,video:NexusRegistry.Item,stop:()->Boolean):Boolean {
        val row=checkNotNull(receipt(c,video))
        check(row.has("standalone")&&standaloneCurrent(c,video,row,true))
        if(companions(c,video).isEmpty())return true
        val folder=NexusPhoneUpload.approvedFolder(c,row.getString("browser"),row.getString("parent"),null,stop)
        // A missing externally retired verified sidecar may be retried
        // under this same automatic objective; explicit owner pause or
        // cancellation is never resumed here.
        for(item in companions(c,video)){
            NduCloudQueue(c).use{queue->
                val old=queue.phonePublication(NexusLibraryProvider.uriFor(c,item.sha256).toString(),folder.upload,item.displayName,folder.id)
                if(old!=null&&old.destination==folder.path&&old.editionLocation==item.locationId&&
                    old.state=="VERIFIED"&&!old.receiptValid&&!stop())
                    queue.command(old,NduCloudQueue.PublicationAction.RETRY,folder.policy)
            }
        }
        publish(c,video,folder,false,stop)
        com.azrael.pixivdumpsync.NduCloudScheduler.requestImmediate(c)
        val dest=NexusEpisodePublication.Destination(folder.browser,folder.path,folder.id,folder.upload,folder.policy)
        if(!verified(c,video,dest))return false
        val registry=NexusRegistry(c);val path=standalonePin(row.getJSONObject("standalone")).path
        val liveRows=FgVideoSubtitles.assemblyCompanions(c,folder.browser,path)
        return companions(c,video).all{item->
            val old=NduCloudQueue(c).use{it.phonePublication(NexusLibraryProvider.uriFor(c,item.sha256).toString(),
                folder.upload,item.displayName,folder.id)}?:return@all false
            val remote=registry.remote(folder.browser,old.fsId?:return@all false)?:return@all false
            if(remote.sha256!=item.sha256||remote.length!=item.length||remote.path!=NexusCloudOperations.target(folder.path,item.displayName))return@all false
            if(liveRows.any{it.path==remote.path&&it.objectId==remote.fsId.toString()&&it.size==remote.length&&it.checksum.equals(remote.md5,true)})return@all true
            val current=runCatching{NexusDownloadV11Publication.verify(c,NexusDownloadV11Contract.Receipt(remote.account,remote.path,
                remote.fsId,remote.length,remote.sha256,remote.md5),stop)}.getOrDefault(false)
            if(!current)NduCloudQueue(c).use{it.reconcileReceiptEvidence()}
            current
        }
    }
    fun standaloneNoSpeech(c:Context,video:NexusRegistry.Item):Boolean=runCatching{
        val row=checkNotNull(receipt(c,video));row.has("standalone")&&row.getJSONArray("companions").length()==0
    }.getOrDefault(false)
    private fun receipt(c:Context,output:NexusRegistry.Item):JSONObject?=read(file(c,output,false))?.also{
        check(it.getString("method")==METHOD&&it.getString("outputSha")==output.sha256&&it.getLong("outputLocation")==output.locationId)
    }
    private fun companions(c:Context,output:NexusRegistry.Item):List<NexusRegistry.Item>{
        val row=receipt(c,output)?:return emptyList();val entries=row.getJSONArray("companions");val registry=NexusRegistry(c)
        return (0 until entries.length()).map{i->val entry=entries.getJSONObject(i)
            checkNotNull(registry.findLocation(entry.getLong("location"),entry.getString("sha"))).also{
                check(it.sourceKind==KIND&&compatibleName(it.mime,it.displayName)&&it.mime==entry.optString("mime",MIME)&&
                    entry.optString("timeline",METHOD)==method(it.mime)&&it.displayName==entry.getString("name")&&it.length==entry.getLong("bytes"))
            }
        }
    }
    fun admitted(c:Context,item:NexusRegistry.Item,browser:String?=null,parent:String?=null):Boolean=runCatching{
        val own=checkNotNull(read(file(c,item,true)));val registry=NexusRegistry(c)
        val video=checkNotNull(registry.findLocation(own.getLong("outputLocation"),own.getString("outputSha")))
        val all=checkNotNull(receipt(c,video))
        if(all.has("standalone"))check(standaloneCurrent(c,video,all,browser!=null&&parent!=null))
        val entry=own.getJSONObject("companion")
        check(own.getString("method")==METHOD&&own.getString("browser")==all.getString("browser")&&own.getString("parent")==all.getString("parent"))
        check((browser==null||browser==own.getString("browser"))&&(parent==null||parent==own.getString("parent")))
        check(entry.getString("sha")==item.sha256&&entry.getLong("location")==item.locationId&&entry.getString("name")==item.displayName&&
            entry.getLong("bytes")==item.length&&item.sourceKind==KIND&&compatibleName(item.mime,item.displayName)&&
            item.mime==entry.optString("mime",MIME)&&entry.optString("timeline",METHOD)==method(item.mime))
        val list=all.getJSONArray("companions")
        check((0 until list.length()).count{NexusCorpusProtocol.canonical(list.getJSONObject(it))==NexusCorpusProtocol.canonical(entry)}==1)
        true
    }.getOrDefault(false)
    fun publish(c:Context,output:NexusRegistry.Item,folder:NexusPhoneUpload.Folder,explicitRetry:Boolean,stop:()->Boolean){
        for(item in companions(c,output)){
            check(admitted(c,item,folder.browser,folder.path))
            val old=NduCloudQueue(c).use{it.phonePublication(NexusLibraryProvider.uriFor(c,item.sha256).toString(),folder.upload,item.displayName,folder.id)}
            if(old!=null){
                check(old.editionLocation==item.locationId&&old.destination==folder.path){"Saved subtitle publication changed"}
                if(old.receiptValid&&old.sha256==item.sha256&&old.size==item.length)continue
                if(explicitRetry&&!stop()&&old.error!=NduCloudQueue.PHONE_NAME_HOLD&&old.state!="CANCELLED"){
                    val action=when{
                        old.state=="PAUSED"->NduCloudQueue.PublicationAction.RESUME
                        old.state in setOf("PENDING","VERIFY_PENDING")||old.state=="VERIFIED"&&!old.receiptValid->NduCloudQueue.PublicationAction.RETRY
                        else->null
                    }
                    if(action!=null)NduCloudQueue(c).use{it.command(old,action,folder.policy)}
                }
            }
            val edition=NexusPhoneUpload.edition(c,NexusLibraryProvider.uriForItem(c,item))
            NexusPhoneUpload.prepare(c,folder,edition,stop){_,_->}
        }
    }
    fun verified(c:Context,output:NexusRegistry.Item,dest:NexusEpisodePublication.Destination):Boolean=runCatching{
        companions(c,output).all{item->
            val row=NduCloudQueue(c).use{it.phonePublication(NexusLibraryProvider.uriFor(c,item.sha256).toString(),
                checkNotNull(dest.upload),item.displayName,checkNotNull(dest.folderId))}
            admitted(c,item,dest.browser,dest.parent)&&row!=null&&row.state=="VERIFIED"&&row.receiptValid&&
                row.editionLocation==item.locationId&&row.destination==dest.parent&&row.path==NexusCloudOperations.target(dest.parent,item.displayName)&&
                row.sha256==item.sha256&&row.size==item.length
        }
    }.getOrDefault(false)
    fun verifyRemote(c:Context,output:NexusRegistry.Item,stop:()->Boolean):Boolean=runCatching{
        val dest=NexusEpisodePublication.read(c,output)?:return@runCatching companions(c,output).isEmpty()
        if(!verified(c,output,dest))return@runCatching false
        val registry=NexusRegistry(c)
        companions(c,output).all{item->
            val publication=NduCloudQueue(c).use{it.phonePublication(NexusLibraryProvider.uriFor(c,item.sha256).toString(),
                checkNotNull(dest.upload),item.displayName,checkNotNull(dest.folderId))}?:return@all false
            val remote=registry.remote(dest.browser,publication.fsId?:return@all false)?:return@all false
            remote.account==dest.browser&&remote.sha256==item.sha256&&remote.length==item.length&&
                remote.path==NexusCloudOperations.target(dest.parent,item.displayName)&&
                NexusDownloadV11Publication.verify(c,NexusDownloadV11Contract.Receipt(remote.account,remote.path,
                    remote.fsId,remote.length,remote.sha256,remote.md5),stop)
        }
    }.getOrDefault(false)
    fun covers(c:Context,output:NexusRegistry.Item,browser:String,path:String):Boolean=
        coversInputs(receipt(c,output),browser,path,FgVideoSubtitles.assemblyCompanions(c,browser,path))

    internal fun coversInputs(saved:JSONObject?,browser:String,path:String,rows:List<FgTeraboxSearchIndex.HomeMedia>):Boolean{
        if(saved==null)return rows.none{row->
            val mime=if(row.name.endsWith(".vtt",true))VTT_MIME else MIME
            FgVideoSubtitles.assemblyTextKey(path,row.name,mime) in setOf("en","eng","ovest","en.embedded","eng.embedded")
        }
        val pins=saved.getJSONArray("inputs")
        val selected=(0 until pins.length()).map{pins.getJSONObject(it)}.filter{it.optString("scope")==browser&&it.optString("videoPath")==path}.singleOrNull()
            ?:return false
        fun same(p:JSONObject,row:FgTeraboxSearchIndex.HomeMedia)=p.has("path")&&p.getString("path")==row.path&&p.getString("id")==row.objectId&&
            p.getLong("size")==row.size&&p.getLong("modified")==row.modified&&p.getString("md5")==row.checksum
        if(selected.has("path"))return rows.count{same(selected,it)}==1
        val rejected=selected.optJSONArray("rejectedCompatibleInputs")?:JSONArray()
        // Generated, embedded and silent sources do not regard a newly
        // appearing external English edition as already incorporated.
        return rows.filter{row->
            val mime=if(row.name.endsWith(".vtt",true))VTT_MIME else MIME
            FgVideoSubtitles.assemblyTextKey(path,row.name,mime) in setOf("en","eng","ovest","en.embedded","eng.embedded")
        }.all{row->(0 until rejected.length()).any{same(rejected.getJSONObject(it),row)}}
    }
}
