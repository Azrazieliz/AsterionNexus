package com.asterion.nexus

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.HandlerThread
import android.util.AtomicFile
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Explicit non-destructive EDL, MediaCodec/Media3 export and independently probed output. */
@androidx.annotation.OptIn(UnstableApi::class)
object NexusVideoExport {
    private val draining=mutableSetOf<String>()
    data class Clip(val sha:String,val startMs:Long,val endMs:Long,val audioTrack:Int=-2)
    data class Profile @JvmOverloads constructor(val width:Int,val height:Int,val bitrate:Int,val hevc:Boolean,
        val mute:Boolean,val omitOtherTracks:Boolean=false,val requiredAudioChannels:Int=0,val requiredAudioRate:Int=0)
    data class AudioTrack @JvmOverloads constructor(val index:Int,val language:String,val mime:String,val main:Boolean=false)
    data class Source(val item:NexusRegistry.Item,val file:File,val duration:Long,val videoTrack:Int,val audioTracks:List<AudioTrack>,val otherTracks:Int){val audio:Boolean get()=audioTracks.isNotEmpty()}
    @JvmOverloads fun source(context:Context,sha:String,progress:NexusVideoInputs.InputProgress?=null):Source =
        sourceAt(context,sha,0L,progress)
    internal fun sourceAt(context:Context,sha:String,location:Long,progress:NexusVideoInputs.InputProgress?=null):Source {
        val item=NexusVideoInputs.selected(context,sha,location)
        require(item.mime.startsWith("video/")){"Video required"}
        val file=NexusVideoInputs.file(context,item,progress)
        val extractor=MediaExtractor()
        val audio=mutableListOf<AudioTrack>();var video=-1;var duration=0L;var other=0
        try{
            extractor.setDataSource(file.absolutePath)
            for(i in 0 until extractor.trackCount){
                val format=extractor.getTrackFormat(i)
                val mime=format.getString("mime").orEmpty()
                when{
                    mime.startsWith("video/")->{require(video<0){"Multiple video tracks require dedicated mapping"};video=i;duration=if(format.containsKey("durationUs"))format.getLong("durationUs")/1000 else 0}
                    mime.startsWith("audio/")->{
                        val main=format.containsKey("is-default")&&format.getInteger("is-default")==1
                        val track=AudioTrack(i,format.getString("language").orEmpty().ifBlank{"und"},mime,main)
                        if(main)audio.add(0,track)else audio.add(track)
                    }
                    else->other++
                }
            }
        }finally{extractor.release()}
        if(duration<=0){
            val retriever=MediaMetadataRetriever()
            try{retriever.setDataSource(file.absolutePath);duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0}
            finally{retriever.release()}
        }
        require(video>=0&&duration>0){"One decodable video track required"}
        return Source(item,file,duration,video,audio,other)
    }
    /** Episode Assembly only: select a deterministic standard MP4 canvas
     * and main audio, without requiring the professional editing surface. */
    internal fun automaticAssemblyProfile(sources:List<Source>):Profile? {
        if(sources.isEmpty())return null
        val layouts=sources.map{source->
            if(Thread.currentThread().isInterrupted)throw IOException("Assembly cancelled")
            val extractor=MediaExtractor()
            try{
                extractor.setDataSource(source.file.absolutePath)
                val video=extractor.getTrackFormat(source.videoTrack)
                val width=video.getInteger("width")
                val height=video.getInteger("height")
                val rotation=if(video.containsKey("rotation-degrees"))video.getInteger("rotation-degrees") else 0
                if(rotation%90!=0||width<=0||height<=0)return null
                var sar=1.0
                for((horizontal,vertical) in listOf("sar-width" to "sar-height",
                    "pixel-aspect-ratio-width" to "pixel-aspect-ratio-height")){
                    if(video.containsKey(horizontal)!=video.containsKey(vertical))return null
                    if(video.containsKey(horizontal)){
                        val h=video.getInteger(horizontal);val v=video.getInteger(vertical)
                        if(h<=0||v<=0)return null
                        sar=h.toDouble()/v;break
                    }
                }
                val displayWidth=if(rotation%180==0)width*sar else height.toDouble()
                val displayHeight=if(rotation%180==0)height.toDouble() else width*sar
                if(!displayWidth.isFinite()||!displayHeight.isFinite()||displayWidth<=0||displayHeight<=0)return null
                var bitrate=if(video.containsKey("bitrate"))video.getInteger("bitrate").toLong() else 0L
                if(bitrate<=0){
                    val retriever=MediaMetadataRetriever()
                    try{
                        retriever.setDataSource(source.file.absolutePath)
                        bitrate=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?:0L
                    }finally{retriever.release()}
                }
                // A missing bitrate is not an unknowable source identity.
                // Use a finite AVC encode budget based on the displayed area.
                if(bitrate<=0)bitrate=(displayWidth*displayHeight*4).toLong().coerceIn(500_000L,50_000_000L)
                val main=source.audioTracks.firstOrNull()
                val audio=main?.let{extractor.getTrackFormat(it.index)}
                val channels=audio?.let{if(it.containsKey("channel-count"))it.getInteger("channel-count")else -1}?:0
                val rate=audio?.let{if(it.containsKey("sample-rate"))it.getInteger("sample-rate")else -1}?:0
                // The existing selected-track staging writes a standard MP4
                // from compressed packets. Do not promise support for an
                // arbitrary codec when that operation is required.
                val stageable=source.audioTracks.size<=1||(main?.mime=="audio/mp4a-latm"&&
                    video.getString("mime") in setOf("video/avc","video/hevc"))
                NexusEpisodeFallbackPolicy.Layout(displayWidth,displayHeight,bitrate,channels,rate,stageable)
            }finally{extractor.release()}
        }
        return NexusEpisodeFallbackPolicy.profile(layouts)
    }
    private fun save(file:File,data:JSONObject){
        val atomic=AtomicFile(file);val stream=atomic.startWrite()
        try{stream.write(data.toString(2).toByteArray(Charsets.UTF_8));atomic.finishWrite(stream)}
        catch(e:Exception){atomic.failWrite(stream);throw e}
    }
    private fun stopped(cancel:AtomicBoolean){if(cancel.get()||Thread.currentThread().isInterrupted)throw IOException("Export cancelled")}
    /** Actual physical ownership differs by phase. Selected-track copies
     * coexist with the encoder output. Publication moves that same output. */
    internal fun phaseBytes(newOutput:Long,selectedTracks:Long,metadata:Long=0L):Long{
        require(newOutput>=0&&selectedTracks>=0&&metadata>=0)
        return Math.addExact(Math.addExact(newOutput,selectedTracks),metadata)
    }
    private fun room(dir:File,bytes:Long){
        require(NexusPhoneBudget.spendable(dir)>=bytes){"Not enough private storage above the reserve for the current video phase"}
    }
    @JvmStatic fun locationPin(item:NexusRegistry.Item,remote:NexusRegistry.RemoteLocation?):JSONObject{
        require(item.locationId>0&&item.length>0&&NexusCorpusProtocol.sha.matches(item.sha256))
        val pin=JSONObject().put("sha256",item.sha256).put("location",item.locationId)
            .put("bytes",item.length).put("source",item.sourceKind)
            .put("accountDigest",NexusCorpusProtocol.digest(item.accountKey))
        if(remote!=null){
            require(remote.length==item.length&&remote.sha256==item.sha256)
            pin.put("remote",JSONObject().put("id",remote.fsId)
                .put("pathDigest",NexusCorpusProtocol.digest(remote.path)).put("md5",remote.md5)
                .put("accountDigest",NexusCorpusProtocol.digest(remote.account)))
        }
        return pin
    }
    @Synchronized fun export(context:Context,title:String,clips:List<Clip>,profile:Profile,cancel:AtomicBoolean,reviewEvidence:String="[]",ownerEdit:Boolean=false,
        locations:Map<String,Long> = emptyMap(),onJournal:(String)->Unit={},reviewedTracks:String?=null,
        onProgress:(Int)->Unit):NexusRegistry.Item {
        require(title.isNotBlank()&&title.length<=150&&title.none{it=='/'||it=='\\'||it.isISOControl()}){"Invalid output name"}
        // One automatically retained episode may contain up to three
        // intervals. The number of distinct admitted originals stays bounded.
        require(clips.size in 1..300&&clips.map{it.sha}.distinct().size<=100&&profile.width in 320..3840&&profile.height in 240..2160&&profile.width%2==0&&profile.height%2==0&&profile.bitrate in 500000..50000000)
        val registry=NexusRegistry(context)
        val originals=clips.map{it.sha}.distinct()
        require(locations.isEmpty() || (locations.keys==originals.toSet() && locations.values.all{it>0}))
        val inputs=originals.associateWith{stopped(cancel);sourceAt(context,it,locations[it]?:0L)}
        val sources=clips.map{inputs.getValue(it.sha)}
        if(ownerEdit)require(locations.isNotEmpty() &&
            reviewedTracks==NexusEpisodeLanguage.scope(sources,clips.map{it.audioTrack},profile.mute)){
            "The reviewed audio or original location changed. Reopen this timeline and check its tracks."
        }
        fun bound(originals:Map<String,NexusRegistry.Item>):JSONArray=JSONArray(locations.keys.sorted().map{sha->
            val item=originals.getValue(sha)
            require(item.locationId==locations.getValue(sha))
            val exact=registry.exactVerifiedCloudLocation(item)
            if(item.sourceKind=="cloud-verified")require(exact!=null){"The exact selected cloud location no longer has verified source evidence."}
            locationPin(item,exact)
        })
        val exactLocations=bound(inputs.mapValues{it.value.item})
        fun recheckSources(){
            if(locations.isEmpty())return
            val live=locations.mapValues{(sha,location)->
                stopped(cancel);NexusVideoInputs.selected(context,sha,location)
            }
            require(NexusCorpusProtocol.canonical(bound(live))==NexusCorpusProtocol.canonical(exactLocations)){
                "The source location or authorized object revision changed. Reopen this video selection."
            }
        }
        val duration=clips.zip(sources).fold(0L){total,(clip,source)->
            require(clip.startMs>=0&&clip.startMs<clip.endMs&&clip.endMs<=source.duration){"Trim outside source duration"}
            Math.addExact(total,clip.endMs-clip.startMs)
        }
        require(duration<=12L*60*60*1000){"Timeline exceeds 12 hours"}
        require(profile.omitOtherTracks||sources.none{it.otherTracks>0}){"Explicitly acknowledge subtitles/other tracks retained in originals"}
        val selected=clips.zip(sources).map{(clip,source)->NexusTrackMapping.resolve(source.audioTracks.map{it.index},clip.audioTrack,profile.mute)}
        val hasAudio=selected.any{it>=0}
        // Reopened legacy automatic plans must obey current language selection
        // as well. Manual exports confirm mismatched tracks in the editor.
        if(!ownerEdit && hasAudio && inputs.size>1)NexusEpisodeLanguage.requireCoherent(sources,selected)
        val edl=JSONArray()
        clips.forEachIndexed{i,clip->edl.put(JSONObject().put("sha256",clip.sha).put("start_ms",clip.startMs).put("end_ms",clip.endMs).put("audio_track",selected[i]))}
        val spec=JSONObject().put("version",2).put("title",title).put("clips",edl)
            .put("width",profile.width).put("height",profile.height).put("bitrate",profile.bitrate)
            .put("hevc",profile.hevc).put("mute",profile.mute).put("omit_other_tracks",profile.omitOtherTracks).put("duration_ms",duration)
        if(profile.requiredAudioChannels>0)spec.put("required_audio_channels",profile.requiredAudioChannels)
        if(profile.requiredAudioRate>0)spec.put("required_audio_rate",profile.requiredAudioRate)
        require(reviewEvidence.length<=NexusEpisodeProofReceipt.MAX_REVIEW_CHARS){"Review log too large"}
        val review=JSONArray(reviewEvidence)
        NexusSceneCutReceipt.requireValid(clips,review,profile.mute)
        NexusEpisodeProofReceipt.requireValid(clips,inputs.mapValues{it.value.duration},review,profile.mute,ownerEdit)
        if(review.length()>0)spec.put("review_evidence",review)
        if(locations.isNotEmpty())spec.put("source_locations",exactLocations)
        val identity="video-edl-v2:"+NexusOriginalStore.sourceKey(spec.toString())
        check(identity !in draining){"Previous codec cancellation is still finishing; retry shortly"}
        val dir=File(context.filesDir,"nexus-video-projects").canonicalFile
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val receipt=File(dir,identity.substringAfter(':')+".json")
        onJournal(identity.substringAfter(':'))
        val prior=try{
            JSONObject(AtomicFile(receipt).readFully().toString(Charsets.UTF_8))
        }catch(_:java.io.FileNotFoundException){null}
        if(prior!=null){
            require(spec.keys().asSequence().all{
                prior.has(it)&&NexusCorpusProtocol.canonical(prior.get(it))==NexusCorpusProtocol.canonical(spec.get(it))
            }){"Retained video receipt belongs to a different edit"}
            if(prior.optString("state")=="INDEXED"){
                val item=registry.findSourceIdentity("nexus-video-edit","device",identity)
                if(item!=null&&item.sha256==prior.optString("output_sha256")&&
                    (!prior.has("output_bytes")||item.length==prior.getLong("output_bytes"))&&
                    runCatching{NexusCloudRetention.requireProcessingSource(context,item)}.isSuccess){
                    recheckSources();stopped(cancel);return item
                }
                stopped(cancel)
            }
        }
        var preserveComplete=false
        var durableState="PROCESSING"
        var proof:NexusMediaOutputProof.Proof?=null
        var intervalProof:JSONArray?=null
        fun journal(state:String,error:String?=null){
            val row=JSONObject(spec.toString()).put("state",state)
            proof?.let{NexusMediaOutputProof.bind(row,it)}
            if(state in setOf("VERIFIED","INDEXED"))row.put("validation","track, duration and representative decode")
            intervalProof?.let{row.put("join_validation",NexusEpisodeJoinReadback.METHOD).put("reopened_intervals",it)}
            if(error!=null)row.put("error",error.take(500))
            save(receipt,row)
        }
        val estimate=maxOf(1L,Math.multiplyExact(duration,profile.bitrate.toLong()+512000)/8000)
        val indexHeadroom=1L shl 20
        val output=File(dir,identity.substringAfter(':')+".partial.mp4")
        val mime=if(profile.hevc)MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264
        fun publish():NexusRegistry.Item{
            val exact=checkNotNull(proof)
            if(output.isFile)NexusMediaOutputProof.requireExact(output,exact,cancel::get)
            else check(durableState=="VERIFIED" && registry.hasMovedVideo(exact)){
                "Restore the verified export before registering it."
            }
            if(durableState!="VERIFIED"){
                validate(output,duration,profile,mime,hasAudio)
                if(clips.size>1)intervalProof=NexusEpisodeJoinReadback.inspect(output,clips,selected){stopped(cancel)}
                sources.distinctBy{it.item.sha256}.forEach{
                    stopped(cancel);check(NexusOriginalStore.matches(it.file,it.item.length,it.item.sha256)){"Original changed during export"}
                }
                journal("VERIFIED");durableState="VERIFIED"
            }
            stopped(cancel)
            recheckSources()
            stopped(cancel)
            registry.job(identity,"VERIFIED",exact.bytes(),null)
            val existing=registry.findSourceIdentity("nexus-video-edit","device",identity)
                ?.takeIf{it.sha256==exact.sha256()&&it.length==exact.bytes()&&registry.verifyOriginal(it)}
            val item=existing?:run{
                room(dir,indexHeadroom)
                registry.adoptVideo(identity,true,title.trim().removeSuffix(".mp4")+".mp4",exact,cancel::get)
            }
            check(item.sha256==exact.sha256()&&item.length==exact.bytes()&&registry.verifyOriginal(item)){"Registered video differs from the verified output"}
            clips.map{it.sha}.distinct().forEach{registry.linkDerivative(item.sha256,it,if(inputs.size>1)"assembled_from" else "derived_from","timeline-export")}
            journal("INDEXED")
            registry.job(identity,"INDEXED",item.length,null)
            preserveComplete=false
            return item
        }
        // The atomic move may have completed just before process death.
        // Never promote mere BYTES_COMPLETE metadata without validation.
        val moved=prior!=null && !output.exists() && prior.optString("state") in setOf("VERIFIED","INDEXED") &&
            prior.optString("output_proof")=="complete-sha256/1" &&
            prior.optString("validation")=="track, duration and representative decode" &&
            (clips.size==1 || prior.optString("join_validation")==NexusEpisodeJoinReadback.METHOD &&
                prior.optJSONArray("reopened_intervals")?.length()==clips.size) &&
            registry.hasMovedVideo(NexusMediaOutputProof.read(prior))
        if(prior!=null&&prior.optString("state") in setOf("BYTES_COMPLETE","VERIFIED","INDEXED")&&(output.isFile||moved)){
            if(prior.optString("output_proof")=="complete-sha256/1"){
                proof=NexusMediaOutputProof.read(prior)
                if(prior.optString("join_validation")==NexusEpisodeJoinReadback.METHOD)
                    intervalProof=prior.optJSONArray("reopened_intervals")
                preserveComplete=true
                durableState=if(prior.optString("state")=="BYTES_COMPLETE")"BYTES_COMPLETE" else "VERIFIED"
                // A failed validation or registration retains exact completed
                // bytes; retry does not invoke a codec or overwrite them.
                val recovered=publish()
                output.delete();File(dir,identity.substringAfter(':')+".staging").deleteRecursively()
                return recovered
            }
            // Legacy metadata-only completion cannot establish exact bytes.
            // Retain the old candidate separately before a fresh encode.
            val historical=File(dir,identity.substringAfter(':')+".unverified-"+java.util.UUID.randomUUID()+".mp4")
            check(output.renameTo(historical)){"Historical output could not be preserved"}
        }
        if(output.exists())check(output.delete()){"Old incomplete export cannot be cleared"}
        room(dir,phaseBytes(estimate,0L,indexHeadroom))
        val stageDir=File(dir,identity.substringAfter(':')+".staging")
        val worker=HandlerThread("Nexus video codec").apply{start()}
        val handler=Handler(worker.looper)
        val done=CountDownLatch(1)
        val error=AtomicReference<Throwable?>()
        val transformer=AtomicReference<Transformer?>()
        val abort=AtomicBoolean(false)
        // The codec can outlive a cancelled UI/worker. Keep its temporary
        // cloud sources leased until the actual codec thread has stopped.
        NexusVideoInputs.begin(context)
        try{
            registry.job(identity,"QUEUED",0,null)
            journal("PROCESSING")
            registry.job(identity,"RECEIVING",0,null)
            if(stageDir.exists())check(stageDir.deleteRecursively()){"Old staging files cannot be cleared"}
            val stageKeys=clips.indices.filter{selected[it]>=0&&sources[it].audioTracks.size>1}
                .distinctBy{sources[it].item.sha256 to selected[it]}
            val stagingBytes=stageKeys.fold(0L){total,i->Math.addExact(total,sources[i].item.length)}
            room(dir,phaseBytes(estimate,stagingBytes,indexHeadroom))
            val staged=mutableMapOf<Pair<String,Int>,File>()
            if(stageKeys.isNotEmpty()){
                check(stageDir.mkdirs())
                stageKeys.forEach{i->
                    stopped(cancel)
                    val source=sources[i];val key=source.item.sha256 to selected[i]
                    val target=File(stageDir,source.item.sha256+"-"+selected[i]+".mp4")
                    val writeRoom=object{
                        var window=0L
                        var priorIndex=0L
                        var until=0L
                        fun allocate(packet:Long,index:Long){
                            val now=android.os.SystemClock.elapsedRealtime()
                            val step=phaseBytes(packet,index-priorIndex)
                            if(window<step||now>=until||packet==0L){
                                val available=NexusPhoneBudget.spendable(dir)
                                val reserved=phaseBytes(estimate,index,indexHeadroom)
                                require(available>=phaseBytes(reserved,packet)){"Selected-track staging reached the phone reserve"}
                                window=minOf(4L shl 20,available-reserved)
                                // A single supported packet may be larger than
                                // the polling window. Its full bytes were priced.
                                if(window<packet)window=packet
                                window-=packet
                                until=now+1000L
                            }else window-=step
                            priorIndex=index
                        }
                    }
                    NexusTrackMapping.stage(source.file,target,source.videoTrack,selected[i],cancel,writeRoom::allocate)
                    staged[key]=target
                }
            }
            recheckSources()
            handler.post {
                try{
                    if(cancel.get()||abort.get())throw IOException("Export cancelled")
                    val edited=clips.mapIndexed{i,clip->
                        val source=sources[i]
                        val input=staged[source.item.sha256 to selected[i]]?:source.file
                        val item=MediaItem.Builder().setUri(android.net.Uri.fromFile(input))
                            .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(clip.startMs).setEndPositionMs(clip.endMs).build()).build()
                        EditedMediaItem.Builder(item).setRemoveAudio(selected[i]<0)
                            .setEffects(Effects(emptyList(),listOf(Presentation.createForWidthAndHeight(profile.width,profile.height,Presentation.LAYOUT_SCALE_TO_FIT))))
                            .build()
                    }
                    val sequence=if(hasAudio) EditedMediaItemSequence.withAudioAndVideoFrom(edited) else EditedMediaItemSequence.withVideoFrom(edited)
                    val composition=Composition.Builder(sequence)
                        .setTransmuxAudio(false).setTransmuxVideo(false).build()
                    val encoder=DefaultEncoderFactory.Builder(context)
                        .setEnableFallback(false)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(profile.bitrate).build()).build()
                    val t=Transformer.Builder(context).setLooper(worker.looper).setVideoMimeType(mime)
                        .setAudioMimeType(MimeTypes.AUDIO_AAC).setPortraitEncodingEnabled(true).setEncoderFactory(encoder)
                        .addListener(object:Transformer.Listener{
                            override fun onCompleted(composition:Composition,exportResult:ExportResult){done.countDown()}
                            override fun onError(composition:Composition,exportResult:ExportResult,exportException:ExportException){error.set(exportException);done.countDown()}
                        }).build()
                    transformer.set(t)
                    t.start(composition,output.absolutePath)
                }catch(e:Throwable){error.set(e);done.countDown()}
            }
            val progress=ProgressHolder()
            while(!done.await(500,TimeUnit.MILLISECONDS)){
                stopped(cancel)
                // The codec remains the actual writer. Check live free
                // space periodically instead of treating bitrate as a limit.
                room(dir,maxOf(indexHeadroom,(profile.bitrate.toLong()+512000L)/4L))
                handler.post{
                    runCatching{if(transformer.get()?.getProgress(progress)==Transformer.PROGRESS_STATE_AVAILABLE)onProgress(progress.progress)}
                }
            }
            stopped(cancel);error.get()?.let{throw IOException("Codec export failed: "+it.message,it)}
            check(output.isFile&&output.length()>0){"Empty export"}
            proof=NexusMediaOutputProof.capture(output,cancel::get)
            journal("BYTES_COMPLETE")
            preserveComplete=true;durableState="BYTES_COMPLETE"
            registry.job(identity,"BYTES_COMPLETE",checkNotNull(proof).bytes(),null)
            // The original will own the same inode as this private output,
            // even when no separate selected-track stage exists. Release the
            // codec completely before any transfer to the Library.
            handler.post{worker.quitSafely()}
            worker.join(10000L)
            if(worker.isAlive)throw IOException("Encoded bytes retained. Retry publication after the codec releases its tracks.")
            if(stageDir.exists())check(stageDir.deleteRecursively()){
                "Encoded bytes retained. The private track staging could not be retired."
            }
            return publish()
        }catch(e:Exception){
            try{
                journal(if(preserveComplete)durableState else if(cancel.get()||Thread.currentThread().isInterrupted)"CANCELLED" else "FAILED",e.message.orEmpty())
                registry.job(identity,if(preserveComplete)durableState else "FAILED",
                    if(preserveComplete)checkNotNull(proof).bytes() else 0,e.javaClass.simpleName)
            }catch(journalError:Exception){e.addSuppressed(journalError)}
            throw e
        }finally{
            abort.set(true)
            if(worker.isAlive)handler.post{runCatching{transformer.get()?.cancel()};worker.quitSafely()}
            // Never remove a file while codec cancellation may still write to it.
            var interrupted=Thread.interrupted()
            try{worker.join(10000)}catch(_:InterruptedException){interrupted=true}
            try{
                if(!worker.isAlive){
                    try{if(!preserveComplete)output.delete();stageDir.deleteRecursively()}
                    finally{NexusVideoInputs.end(context)}
                }else{
                    val keep=preserveComplete
                    draining.add(identity)
                    Thread{
                        while(worker.isAlive){
                            try{worker.join()}catch(_:InterruptedException){/* wait for codec ownership to end */}
                        }
                        try{
                            synchronized(this@NexusVideoExport){
                                if(!keep)output.delete()
                                stageDir.deleteRecursively()
                                draining.remove(identity)
                            }
                        }finally{NexusVideoInputs.end(context)}
                    }.start()
                }
            }finally{if(interrupted)Thread.currentThread().interrupt()}
        }
    }
    private fun validate(file:File,duration:Long,profile:Profile,mime:String,audio:Boolean){
        val ex=MediaExtractor()
        var v=0;var a=0
        try{
            ex.setDataSource(file.absolutePath)
            for(i in 0 until ex.trackCount){
                val f=ex.getTrackFormat(i)
                val type=f.getString("mime").orEmpty()
                if(type.startsWith("video/")){
                    v++;check(type==mime){"Unexpected output codec"}
                    val w=f.getInteger("width");val h=f.getInteger("height")
                    val rotation=if(f.containsKey("rotation-degrees"))f.getInteger("rotation-degrees") else 0
                    check(if(rotation%180==0)w==profile.width&&h==profile.height else h==profile.width&&w==profile.height){"Output dimensions differ"}
                    check(abs(f.getLong("durationUs")/1000-duration)<=maxOf(500L,duration/10000)){"Output duration mismatch"}
                }else if(type.startsWith("audio/")){
                    a++;check(type==MimeTypes.AUDIO_AAC){"Unexpected audio format"}
                    if(profile.requiredAudioChannels>0)
                        check(f.containsKey("channel-count")&&f.getInteger("channel-count")==profile.requiredAudioChannels){"Output audio channel count differs"}
                    if(profile.requiredAudioRate>0)
                        check(f.containsKey("sample-rate")&&f.getInteger("sample-rate")==profile.requiredAudioRate){"Output audio sample rate differs"}
                }
            }
            check(v==1&&a==(if(audio)1 else 0)){"Output track mismatch"}
        }finally{ex.release()}
        val retriever=MediaMetadataRetriever()
        try{
            retriever.setDataSource(file.absolutePath)
            for(ms in listOf(0L,duration/2,(duration-250).coerceAtLeast(0))){
                val frame=retriever.getScaledFrameAtTime(ms*1000,MediaMetadataRetriever.OPTION_CLOSEST,320,180)
                    ?:error("Output frame could not be decoded")
                frame.recycle()
            }
        }finally{retriever.release()}
    }
}
