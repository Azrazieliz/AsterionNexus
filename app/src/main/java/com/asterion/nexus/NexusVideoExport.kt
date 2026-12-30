package com.asterion.nexus

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.HandlerThread
import android.util.AtomicFile
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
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
    data class AudioTrack @JvmOverloads constructor(val index:Int,val language:String,val mime:String,val main:Boolean=false,
        val rate:Int=0,val channels:Int=0)
    data class Source @JvmOverloads constructor(val item:NexusRegistry.Item,val file:File,val duration:Long,val videoTrack:Int,
        val audioTracks:List<AudioTrack>,val otherTracks:Int,val framesPerSecond:Double=0.0,
        val videoMime:String="",val videoTracks:Int=1){
        val audio:Boolean get()=audioTracks.isNotEmpty()
    }
    /** Only actual container declarations rank the main source audio. If
     * those optional flags are unavailable, preserve declared default and
     * then container order; never substitute a guessed language or bitrate. */
    @JvmStatic fun mainAudioRank(format:android.media.MediaFormat):Int{
        fun flag(key:String)=runCatching{format.containsKey(key)&&format.getInteger(key)==1}.getOrDefault(false)
        val auxiliary=flag("is-commentary")||flag("is-hearing-impaired")||flag("is-visual-impaired")
        return when{
            !auxiliary&&flag("is-original")->3
            !auxiliary&&flag("is-default")->2
            !auxiliary->1
            flag("is-default")->0
            else->-1
        }
    }
    @JvmOverloads fun source(context:Context,sha:String,progress:NexusVideoInputs.InputProgress?=null):Source =
        sourceAt(context,sha,0L,progress)
    internal fun sourceAt(context:Context,sha:String,location:Long,progress:NexusVideoInputs.InputProgress?=null,
                          retained:NexusTimelineHistory.Original?=null):Source {
        val item=if(retained==null)NexusVideoInputs.selected(context,sha,location) else {
            require(location==retained.location && sha==retained.sha)
            retained.live(NexusRegistry(context)).also{
                if(retained.remote.isNotEmpty())NexusCloudRetention.requireProcessingSource(context,it)
            }
        }
        require(item.mime.startsWith("video/")){"Video required"}
        val file=NexusVideoInputs.file(context,item,progress,strictLocal=retained?.remote?.isEmpty()==true)
        return inspectSource(item,file)
    }
    /** Inspect an already independently verified private exact-source stage;
     * callers must own its byte/revision verification and custody. */
    internal fun inspectSource(item:NexusRegistry.Item,file:File):Source {
        require(item.mime.startsWith("video/")&&file.isFile&&file.length()==item.length)
        val extractor=MediaExtractor()
        val audio=mutableListOf<AudioTrack>();val audioRanks=mutableMapOf<Int,Int>();var video=-1;var duration=0L;var other=0;var fps=0.0;var videoMime="";var videoCount=0
        try{
            extractor.setDataSource(file.absolutePath)
            for(i in 0 until extractor.trackCount){
                val format=extractor.getTrackFormat(i)
                val mime=format.getString("mime").orEmpty()
                when{
                    mime.startsWith("video/")->{
                        videoCount++
                        if(video>=0){other++;continue}
                        video=i;videoMime=mime
                        duration=if(format.containsKey("durationUs"))format.getLong("durationUs")/1000 else 0
                        // Some extractors supply a Float here and others an Int.
                        // Missing rate metadata is not evidence that the file is unplayable.
                        fps=runCatching{format.getNumber("frame-rate")?.toDouble()}.getOrNull()
                            ?.takeIf{it.isFinite()&&it>0}?:0.0
                    }
                    mime.startsWith("audio/")->{
                        audioRanks[i]=mainAudioRank(format)
                        val rate=if(format.containsKey("sample-rate"))format.getInteger("sample-rate") else 0
                        val channels=if(format.containsKey("channel-count"))format.getInteger("channel-count") else 0
                        val track=AudioTrack(i,format.getString("language").orEmpty().ifBlank{"und"},mime,false,rate,channels)
                        audio.add(track)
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
        val ordered=audio.sortedByDescending{audioRanks.getValue(it.index)}.mapIndexed{i,track->track.copy(main=i==0)}
        return Source(item,file,duration,video,ordered,other,fps,videoMime,videoCount)
    }
    /** Episode Assembly only: select a deterministic standard MP4 canvas
     * and main audio, without requiring the professional editing surface. */
    internal fun automaticAssemblyProfile(sources:List<Source>):Profile? {
        // Auxiliary tracks never govern main-audio/video admission.
        // The selected source streams reach Media3 directly if an exact
        // compressed MP4 staging step cannot represent their codecs.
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
                NexusEpisodeFallbackPolicy.Layout(displayWidth,displayHeight,bitrate,channels,rate,true)
            }finally{extractor.release()}
        }
        return NexusEpisodeFallbackPolicy.profile(layouts)
    }
    /** Reviewed alternate tracks need the same PCM compatibility as the
     * automatic main-track path. Derive format only from the actual selected
     * tracks, not from the source's default language or another audio stream. */
    internal fun selectedAudioProfile(profile:Profile,tracks:List<AudioTrack>):Profile{
        if(profile.mute||profile.requiredAudioRate!=0||profile.requiredAudioChannels!=0||tracks.isEmpty()||
            tracks.any{it.rate<=0||it.channels<=0})return profile
        val rates=tracks.map{it.rate}.distinct()
        val channels=tracks.map{it.channels}.distinct()
        if(rates.size==1&&channels.size==1)return profile // retain existing single-format export identities
        require(channels.size==1||channels.all{it in 1..2}){"Main audio channel layouts differ; no automatic downmix is allowed"}
        return profile.copy(requiredAudioRate=rates.max(),requiredAudioChannels=channels.max())
    }

    /** One independently configured chain per clip. This operates on decoded
     * PCM before AAC encoding, preserving each selected track and play time. */
    internal fun assemblyAudioProcessors(track:AudioTrack?,profile:Profile):List<AudioProcessor>{
        if(track==null||profile.mute||profile.requiredAudioRate==0)return emptyList()
        require(track.channels>0&&(track.channels==profile.requiredAudioChannels||
            track.channels==1&&profile.requiredAudioChannels==2)&&track.rate>0&&profile.requiredAudioRate>=track.rate){
            "Selected audio no longer matches the assembly format"
        }
        return buildList{
            if(track.channels!=profile.requiredAudioChannels)add(ChannelMixingAudioProcessor().apply{
                putChannelMixingMatrix(ChannelMixingMatrix.createForConstantPower(track.channels,profile.requiredAudioChannels))
            })
            if(track.rate!=profile.requiredAudioRate)add(SonicAudioProcessor().apply{
                setOutputSampleRateHz(profile.requiredAudioRate)
            })
        }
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
    /** Android's editor/player reports duration and seeks in signed Int
     * milliseconds. MediaExtractor and the MP4 readback use Long microseconds.
     * A codec can still refuse the negotiated format; don't silently change it. */
    internal fun timelineDuration(clips:List<Clip>,sources:List<Source>):Long{
        require(clips.isNotEmpty()&&clips.size==sources.size)
        var total=0L
        clips.forEachIndexed{i,clip->
            require(clip.startMs>=0&&clip.startMs<clip.endMs&&clip.endMs<=sources[i].duration){"Trim outside source duration"}
            require(clip.endMs<=Long.MAX_VALUE/1000L){"Trim outside the extractor clock"}
            total=Math.addExact(total,clip.endMs-clip.startMs)
            require(total<=Int.MAX_VALUE.toLong()){"The selected video exceeds the phone's playback clock. Export it in parts."}
        }
        return total
    }
    internal data class EncodeBudget(val payload:Long,val tables:Long,val liveWrites:Long)
    private fun ceilDiv(n:Long,d:Long):Long{
        require(n>=0&&d>0)
        return n/d + if(n%d==0L)0L else 1L
    }
    /** Price only retained spans and the selected audio, not every dub in
     * every source. A mixed audio/silent composition has one continuous AAC
     * timeline. Reserve its silence, priming and short access units too.
     * Rates are planning hints, never a substitute for checking actual bytes. */
    internal fun encodeBudget(clips:List<Clip>,sources:List<Source>,selected:List<Int>,profile:Profile):EncodeBudget{
        val duration=timelineDuration(clips,sources)
        require(selected.size==clips.size)
        var frames=0L
        var channels=0
        var rate=0
        clips.forEachIndexed{i,clip->
            val source=sources[i]
            val fps=source.framesPerSecond.takeIf{it>0&&it.isFinite()}?:60.0
            val count=kotlin.math.ceil((clip.endMs-clip.startMs)*fps/1000.0)
            require(count.isFinite()&&count<Int.MAX_VALUE.toDouble()){"Frame count exceeds the phone's sample index"}
            frames=Math.addExact(frames,count.toLong()+1)
            val audio=selected[i]
            if(audio>=0){
                val track=source.audioTracks.singleOrNull{it.index==audio}?:error("Selected audio track unavailable")
                rate=maxOf(rate,track.rate.takeIf{it>0}?:48000,profile.requiredAudioRate)
                channels=maxOf(channels,track.channels.takeIf{it>0}?:2,profile.requiredAudioChannels)
            }
        }
        val audioPackets=if(rate==0)0L else Math.addExact(
            ceilDiv(Math.multiplyExact(duration,rate.toLong()),512000L),4L*clips.size)
        require(frames<=Int.MAX_VALUE&&audioPackets<=Int.MAX_VALUE){"Output exceeds the phone's MP4 sample index"}
        val audioBits=if(rate==0)0L else maxOf(512000L,Math.multiplyExact(rate.toLong(),4L*channels))
        val bits=Math.addExact(profile.bitrate.toLong(),audioBits)
        val payload=ceilDiv(Math.multiplyExact(duration,bits),8000L)
        val tables=Math.addExact(NexusTrackMapping.INDEX_PREFIX,
            Math.multiplyExact(Math.addExact(frames,audioPackets),NexusTrackMapping.PACKET_INDEX_BYTES))
        // Keep at least two seconds of planned writes in reserve between
        // free-space polls, without requiring that much again after close.
        return EncodeBudget(payload,tables,ceilDiv(bits,4L))
    }
    private fun room(dir:File,bytes:Long){
        val available=NexusPhoneBudget.spendable(dir)
        require(available>=bytes){
            "Video needs "+ceilDiv(bytes,1L shl 20)+" MiB for this step. "+(available.coerceAtLeast(0) shr 20)+" MiB free above the phone reserve."
        }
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
    fun export(context:Context,title:String,clips:List<Clip>,profile:Profile,cancel:AtomicBoolean,reviewEvidence:String="[]",ownerEdit:Boolean=false,
        locations:Map<String,Long> = emptyMap(),onJournal:(String)->Unit={},reviewedTracks:String?=null,
        onProgress:(Int)->Unit):NexusRegistry.Item =
        exportTimeline(context,title,clips,profile,cancel,reviewEvidence,ownerEdit,locations,onJournal,reviewedTracks,null,onProgress)

    @Synchronized internal fun exportTimeline(context:Context,title:String,clips:List<Clip>,requested:Profile,
        cancel:AtomicBoolean,reviewEvidence:String,ownerEdit:Boolean,locations:Map<String,Long>,
        onJournal:(String)->Unit={},reviewedTracks:String?,retained:NexusTimelineHistory.Selection?,
        onProgress:(Int)->Unit):NexusRegistry.Item {
        require(title.isNotBlank()&&title.length<=150&&title.none{it=='/'||it=='\\'||it.isISOControl()}){"Invalid output name"}
        // Admit the real retained timeline and its actual metadata
        // workspace. The Android playback/sample clock and output storage
        // checks below still independently govern the full export.
        require(clips.isNotEmpty()&&requested.width in 320..3840&&requested.height in 240..2160&&requested.width%2==0&&requested.height%2==0&&requested.bitrate in 500000..50000000)
        NexusEpisodeResources.rows(clips.size,4096L,"Complete video export interval roster")
        val registry=NexusRegistry(context)
        val originals=clips.map{it.sha}.distinct()
        require(locations.isEmpty() || (locations.keys==originals.toSet() && locations.values.all{it>0}))
        val checkProgress=NexusVideoInputs.InputProgress{_,_->stopped(cancel)}
        val saved=retained?.originals?.associateBy{it.sha}.orEmpty()
        if(retained!=null)require(ownerEdit && originals.all{saved[it]?.location==locations.getValue(it)})
        val inputs=originals.associateWith{stopped(cancel);sourceAt(context,it,locations[it]?:0L,checkProgress,saved[it])}
        val sources=clips.map{inputs.getValue(it.sha)}
        if(ownerEdit)require(locations.isNotEmpty() &&
            reviewedTracks==NexusEpisodeLanguage.scope(sources,clips.map{it.audioTrack},requested.mute)){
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
                stopped(cancel)
                val original=saved[sha]
                if(original==null)NexusVideoInputs.selected(context,sha,location)
                else original.live(registry).also{
                    if(original.remote.isNotEmpty())NexusCloudRetention.requireProcessingSource(context,it)
                }
            }
            require(NexusCorpusProtocol.canonical(bound(live))==NexusCorpusProtocol.canonical(exactLocations)){
                "The source location or authorized object revision changed. Reopen this video selection."
            }
        }
        val duration=timelineDuration(clips,sources)

        val selected=sources.map{source->if(requested.mute)-1 else source.audioTracks.firstOrNull()?.index?:-1}
        val profile=if(ownerEdit) selectedAudioProfile(requested,
            sources.zip(selected).mapNotNull{(source,track)->source.audioTracks.singleOrNull{it.index==track}})
            else requested
        val hasAudio=selected.any{it>=0}
        // Reopened legacy automatic plans must obey current language selection
        // as well. Manual exports confirm mismatched tracks in the editor.
        if(!ownerEdit && hasAudio && inputs.size>1)NexusEpisodeLanguage.requireCoherent(sources,selected)
        val edl=JSONArray()
        clips.forEachIndexed{i,clip->edl.put(JSONObject().put("sha256",clip.sha).put("start_ms",clip.startMs).put("end_ms",clip.endMs).put("audio_track",selected[i]))}
        val spec=JSONObject().put("version",2).put("title",title).put("clips",edl)
            .put("width",profile.width).put("height",profile.height).put("bitrate",profile.bitrate)
            .put("hevc",profile.hevc).put("mute",profile.mute).put("omit_other_tracks",profile.omitOtherTracks).put("duration_ms",duration)
        // A pre-upgrade export did not distinguish a secondary video
        // stream from the first source video unless staging happened for
        // another reason. Preserve those historical outputs, but never
        // certify one as a fresh exact-selected-main result by identity.
        if(sources.any{it.videoTracks>1})spec.put("selected_main_policy","exact-source-indices/2")
        if(profile.requiredAudioChannels>0)spec.put("required_audio_channels",profile.requiredAudioChannels)
        if(profile.requiredAudioRate>0)spec.put("required_audio_rate",profile.requiredAudioRate)
        NexusEpisodeResources.requireHeap(Math.multiplyExact(reviewEvidence.length.toLong(),12L),"Complete video review evidence")
        val review=JSONArray(reviewEvidence)
        val selectedClips=clips.mapIndexed{i,clip->clip.copy(audioTrack=selected[i])}
        NexusSceneCutReceipt.requireValid(selectedClips,review,profile.mute)
        NexusEpisodeProofReceipt.requireValid(selectedClips,inputs.mapValues{it.value.duration},review,profile.mute,ownerEdit)
        if(review.length()>0)spec.put("review_evidence",review)
        if(locations.isNotEmpty())spec.put("source_locations",exactLocations)
        val identity="video-edl-v2:"+NexusOriginalStore.sourceKey(spec.toString())
        check(identity !in draining){"Previous codec cancellation is still finishing; retry shortly"}
        val dir=File(context.filesDir,"nexus-video-projects").canonicalFile
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val receipt=File(dir,identity.substringAfter(':')+".json")
        onJournal(identity.substringAfter(':'))
        val prior=try{
            AtomicFile(receipt).openRead().use{JSONObject(String(NexusEpisodeResources.readReceipt(it,"Video export journal"),Charsets.UTF_8))}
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
        var selectedInputProof:JSONArray?=null
        fun journal(state:String,error:String?=null){
            val row=JSONObject(spec.toString()).put("state",state)
            proof?.let{NexusMediaOutputProof.bind(row,it)}
            if(state in setOf("VERIFIED","INDEXED"))row.put("validation","track, duration and representative decode")
            intervalProof?.let{row.put("join_validation",NexusEpisodeJoinReadback.METHOD).put("reopened_intervals",it)}
            selectedInputProof?.let{row.put("selected_input_method",NexusSelectedMediaInput.METHOD).put("selected_inputs",it)}
            if(error!=null)row.put("error",error.take(500))
            save(receipt,row)
        }
        // Atomic receipt replacement, retained interval observations and
        // registration still need space when adopting an *existing* MP4.
        // Do not charge a second encoder output or sample tables on retry.
        val journalHeadroom=maxOf(1L shl 20,4L*spec.toString(2).toByteArray(Charsets.UTF_8).size+1024L*clips.size)
        val output=File(dir,identity.substringAfter(':')+".partial.mp4")
        val mime=if(profile.hevc)MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264
        fun verified(item:NexusRegistry.Item):Boolean{
            stopped(cancel)
            return if(registry.localPresent(item))NexusOriginalStore.matches(
                registry.original(item),item.length,item.sha256){stopped(cancel)}
            else registry.retainedOutput(item)
        }
        fun publish():NexusRegistry.Item{
            val exact=checkNotNull(proof)
            if(output.isFile)NexusMediaOutputProof.requireExact(output,exact,cancel::get)
            else check(durableState=="VERIFIED" && (registry.hasMovedVideo(exact)||
                registry.findSourceIdentity("nexus-video-edit","device",identity)?.let{
                    it.sha256==exact.sha256()&&it.length==exact.bytes()&&registry.retainedOutput(it)
                }==true)){
                "Restore the verified export before registering it."
            }
            if(durableState!="VERIFIED"){
                validate(output,duration,profile,mime,hasAudio,cancel)
                if(clips.size>1)intervalProof=NexusEpisodeJoinReadback.inspect(output,clips,selected){stopped(cancel)}
                sources.distinctBy{it.item.sha256}.forEach{
                    stopped(cancel)
                    check(NexusOriginalStore.matches(it.file,it.item.length,it.item.sha256){stopped(cancel)}){"Original changed during export"}
                }
                journal("VERIFIED");durableState="VERIFIED"
            }
            stopped(cancel)
            recheckSources()
            stopped(cancel)
            registry.job(identity,"VERIFIED",exact.bytes(),null)
            val existing=registry.findSourceIdentity("nexus-video-edit","device",identity)
                ?.takeIf{it.sha256==exact.sha256()&&it.length==exact.bytes()&&verified(it)}
            val item=existing?:run{
                room(dir,journalHeadroom)
                registry.adoptVideo(identity,true,title.trim().removeSuffix(".mp4")+".mp4",exact,cancel::get)
            }
            check(item.sha256==exact.sha256()&&item.length==exact.bytes()&&(existing!=null||verified(item))){"Registered video differs from the verified output"}
            stopped(cancel)
            clips.map{it.sha}.distinct().forEach{registry.linkDerivative(item.sha256,it,if(inputs.size>1)"assembled_from" else "derived_from","timeline-export")}
            if(inputs.size>1){
                val ranges=intervalProof?.takeIf{it.length()==clips.size}?.let{rows->
                    clips.indices.groupBy{clips[it].sha}.mapValues{(_,indices)->indices.map{i->
                        val interval=rows.getJSONObject(i)
                        interval.getLong("output_from_us") to interval.getLong("output_until_us")
                    }}
                }.orEmpty()
                NexusEpisodeMembership.record(context,item,title,originals.map{inputs.getValue(it).item},ranges)
            }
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
                if(prior.optString("selected_input_method")==NexusSelectedMediaInput.METHOD)
                    selectedInputProof=prior.optJSONArray("selected_inputs")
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
        val budget=encodeBudget(clips,sources,selected,profile)
        val estimate=budget.payload
        val indexHeadroom=phaseBytes(budget.tables,journalHeadroom)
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
            fun needsExactSelection(i:Int)=sources[i].videoTracks>1||
                selected[i]>=0&&sources[i].audioTracks.size>1
            val stageCandidates=clips.indices.filter{i->
                val source=sources[i];val audio=source.audioTracks.firstOrNull{it.index==selected[i]}
                needsExactSelection(i)&&source.videoMime in setOf("video/avc","video/hevc")&&audio?.mime=="audio/mp4a-latm"
            }.distinctBy{sources[it].item.sha256 to selected[it]}
            val stagingBytes=stageCandidates.fold(0L){total,i->Math.addExact(total,sources[i].item.length)}
            // Old staging is an exact packet path, not a prerequisite for
            // an extra track. On incompatible containers/space pressure the
            // original selected indices go directly into the same decoder.
            val stageKeys=if(NexusPhoneBudget.spendable(dir)>=phaseBytes(estimate,stagingBytes,indexHeadroom))
                stageCandidates else emptyList()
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
                    try{
                        NexusTrackMapping.stage(source.file,target,source.videoTrack,selected[i],cancel,writeRoom::allocate)
                        staged[key]=target
                    }catch(failure:IOException){
                        stopped(cancel)
                        // No staged packet or failed readback enters the
                        // output. The original exact extractor indices are
                        // an independent decoder input, not a certification
                        // of a rejected remux.
                        if(target.exists())check(target.delete()){"Rejected track staging could not be retired"}
                    }
                }
            }
            val direct=clips.indices.filter{i->needsExactSelection(i)&&
                (sources[i].item.sha256 to selected[i]) !in staged}.associate{i->
                "nexus-source-clip-$i" to NexusSelectedMediaInput.Selection(sources[i],selectedClips[i],selected[i])
            }
            recheckSources()
            handler.post {
                try{
                    if(cancel.get()||abort.get())throw IOException("Export cancelled")
                    val edited=clips.mapIndexed{i,clip->
                        val source=sources[i]
                        val input=staged[source.item.sha256 to selected[i]]?:source.file
                        val item=MediaItem.Builder().setUri(android.net.Uri.fromFile(input)).setMediaId("nexus-source-clip-$i")
                            .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(clip.startMs).setEndPositionMs(clip.endMs).build()).build()
                        val track=source.audioTracks.singleOrNull{it.index==selected[i]}
                        EditedMediaItem.Builder(item).setRemoveAudio(selected[i]<0)
                            .setEffects(Effects(assemblyAudioProcessors(track,profile),
                                listOf(Presentation.createForWidthAndHeight(profile.width,profile.height,Presentation.LAYOUT_SCALE_TO_FIT))))
                            .build()
                    }
                    val sequence=if(hasAudio) EditedMediaItemSequence.withAudioAndVideoFrom(edited) else EditedMediaItemSequence.withVideoFrom(edited)
                    val composition=Composition.Builder(sequence)
                        .setTransmuxAudio(false).setTransmuxVideo(false).build()
                    val encoder=DefaultEncoderFactory.Builder(context)
                        .setEnableFallback(false)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(profile.bitrate).build()).build()
                    val builder=Transformer.Builder(context).setLooper(worker.looper).setVideoMimeType(mime)
                        .setAudioMimeType(MimeTypes.AUDIO_AAC).setPortraitEncodingEnabled(true).setEncoderFactory(encoder)
                    if(direct.isNotEmpty())builder.setAssetLoaderFactory(NexusSelectedMediaInput.factory(context,direct,cancel))
                    val t=builder.addListener(object:Transformer.Listener{
                            override fun onCompleted(composition:Composition,exportResult:ExportResult){done.countDown()}
                            override fun onError(composition:Composition,exportResult:ExportResult,exportException:ExportException){error.set(exportException);done.countDown()}
                        }).build()
                    transformer.set(t)
                    t.start(composition,output.absolutePath)
                }catch(e:Throwable){error.set(e);done.countDown()}
            }
            val progress=ProgressHolder()
            val progressPending=AtomicBoolean(false)
            while(!done.await(500,TimeUnit.MILLISECONDS)){
                stopped(cancel)
                // The codec remains the actual writer. Check live free
                // space periodically instead of treating bitrate as a limit.
                room(dir,phaseBytes(indexHeadroom,budget.liveWrites))
                if(progressPending.compareAndSet(false,true))handler.post{
                    try{
                        if(done.count!=0L&&!abort.get()&&!cancel.get())
                            runCatching{if(transformer.get()?.getProgress(progress)==Transformer.PROGRESS_STATE_AVAILABLE)onProgress(progress.progress)}
                    }finally{progressPending.set(false)}
                }
            }
            stopped(cancel);error.get()?.let{throw IOException("Codec export failed: "+it.message,it)}
            if(direct.isNotEmpty())selectedInputProof=JSONArray(direct.values.map(NexusSelectedMediaInput.Selection::verify))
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
    internal fun requireDuration(duration:Long,reported:Long){
        check(duration in 1..Int.MAX_VALUE.toLong()&&reported in 1..Int.MAX_VALUE.toLong()&&
            abs(reported-duration)<=maxOf(500L,duration/10000)){"Output duration mismatch. The encoded clock is not usable on this phone."}
    }
    private fun validate(file:File,duration:Long,profile:Profile,mime:String,audio:Boolean,cancel:AtomicBoolean){
        stopped(cancel)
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
                    requireDuration(duration,f.getLong("durationUs")/1000L)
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
            // Some muxers have shorter movie-header clocks than the track
            // timeline. A wrapped movie duration is not a playable success.
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.let{
                requireDuration(duration,it.toLongOrNull()?:0L)
            }
            for(ms in listOf(0L,duration/2,(duration-250).coerceAtLeast(0))){
                stopped(cancel)
                val frame=retriever.getScaledFrameAtTime(ms*1000,MediaMetadataRetriever.OPTION_CLOSEST,320,180)
                    ?:error("Output frame could not be decoded")
                frame.recycle()
            }
        }finally{retriever.release()}
    }
}
