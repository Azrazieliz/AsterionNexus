package com.asterion.nexus

import android.media.MediaExtractor
import android.media.MediaFormat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.security.MessageDigest

/** An intentionally narrow, independently decoded complete-content proof.
 * This is not a lossy perceptual equivalence policy. All source clips must
 * be full, all displayed Y/U/V bytes and packet clocks must reproduce, and
 * any audio is the exact original compressed payload and codec metadata.
 * Unknown container semantics, edit lists and omitted intervals stay held. */
internal object NexusEpisodeEncodedContent {
    const val METHOD="complete-exact-episode-yuv-and-audio-packets/1"
    private data class PacketClock(val index:Int,val counts:List<Long>,val clocks:List<String>)
    private data class Clocks(val video:PacketClock,val audio:PacketClock?)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Episode content certification paused")}
    private fun number(d:MessageDigest,n:Long){d.update(ByteBuffer.allocate(8).putLong(n).array())}
    private fun hex(d:MessageDigest)=d.digest().joinToString(""){"%02x".format(it)}
    private fun stamp(file:File)=android.system.Os.lstat(file.path).also{require(android.system.OsConstants.S_ISREG(it.st_mode)&&it.st_size>0)}
    private fun stable(a:android.system.StructStat,b:android.system.StructStat)=a.st_dev==b.st_dev&&a.st_ino==b.st_ino&&a.st_mode==b.st_mode&&a.st_size==b.st_size&&
        a.st_mtime==b.st_mtime&&a.st_ctime==b.st_ctime&&a.st_mtim.tv_nsec==b.st_mtim.tv_nsec&&a.st_ctim.tv_nsec==b.st_ctim.tv_nsec

    /** Read actual packet clocks, flags and order of each track. No table of
     * timestamps or frames resides in heap. The raw sample proof separately
     * certifies the physical MP4 packet extents and actual audio bytes. */
    private fun clocks(file:File,ranges:List<Pair<Long,Long>>,stop:()->Boolean,indices:List<Int>?=null):Clocks{
        require(ranges.isNotEmpty());var duration=0L
        for((from,until) in ranges){require(from==duration&&until>from);duration=until}
        return clocksIndependently(file,ranges,duration,stop,indices)
    }
    private fun clocksIndependently(file:File,ranges:List<Pair<Long,Long>>,duration:Long,stop:()->Boolean,indices:List<Int>?):Clocks{
        val header=MediaExtractor();val formats=try{header.setDataSource(file.absolutePath);(0 until header.trackCount).map{header.getTrackFormat(it)}}finally{header.release()}
        val selected=indices?:formats.indices.toList()
        require(selected.size in 1..2&&selected.distinct().size==selected.size&&selected.all{it in formats.indices})
        var video:PacketClock?=null;var audio:PacketClock?=null
        for(track in selected){
            val format=formats[track];val mime=format.getString(MediaFormat.KEY_MIME)
            require(mime in setOf("video/avc","audio/mp4a-latm")&&format.getLong(MediaFormat.KEY_DURATION)==duration)
            val hashes=List(ranges.size){MessageDigest.getInstance("SHA-256")};val counts=LongArray(ranges.size);var previousSegment=0
            val ex=MediaExtractor()
            try{ex.setDataSource(file.absolutePath);ex.selectTrack(track)
                while(ex.sampleTrackIndex>=0){active(stop);require(ex.sampleTrackIndex==track&&ex.sampleSize>0)
                    val pts=ex.sampleTime;val flags=ex.sampleFlags;require(pts>=0&&pts<duration&&flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                    val segment=ranges.binarySearchBy(pts){it.first}.let{if(it>=0)it else -it-2}
                    require(segment in ranges.indices&&segment>=previousSegment&&pts<ranges[segment].second);previousSegment=segment
                    number(hashes[segment],pts-ranges[segment].first);number(hashes[segment],flags.toLong());counts[segment]=Math.addExact(counts[segment],1L)
                    ex.advance()
                }
            }finally{ex.release()}
            require(counts.all{it>0L});val result=PacketClock(track,counts.toList(),hashes.map(::hex))
            if(mime=="video/avc"){require(video==null);video=result}else{require(audio==null);audio=result}
        }
        return Clocks(checkNotNull(video),audio)
    }
    private data class Complete(val clocks:Clocks,val metadata:NexusDownloadV11MediaEvidence.AssemblyMetadata)
    private fun inspect(file:File,ranges:List<Pair<Long,Long>>,stop:()->Boolean,indices:List<Int>?=null):Complete{
        val clock=clocks(file,ranges,stop,indices)
        val ids=if(indices==null)null else MediaExtractor().let{extractor->
            try{extractor.setDataSource(file.absolutePath);indices.map{index->
                val format=extractor.getTrackFormat(index)
                require(format.containsKey("track-id"))
                format.getInteger("track-id").also{require(it>0)}
            }.toSet().also{require(it.size==indices.size)}}finally{extractor.release()}
        }
        val facts=NexusDownloadV11MediaEvidence.inspectAssemblyMetadata(file,clock.video.counts,clock.audio?.counts,stop,ids)
        return Complete(clock,facts)
    }
    fun certify(sources:List<NexusVideoExport.Source>,spans:List<NexusEpisodeRetirementProof.Span>,output:File,
                outputItem:NexusRegistry.Item,journalDigest:String,stop:()->Boolean):JSONObject?{
        require(sources.size==spans.size&&sources.size>=2)
        var clock=0L
        for(i in sources.indices){val source=sources[i];val span=spans[i];val duration=Math.multiplyExact(source.duration,1000L)
            require(span.sha==source.item.sha256&&span.from==0L&&span.until==duration&&span.outputFrom==clock&&
                span.outputUntil-span.outputFrom==duration&&
                span.audioTrack==(source.audioTracks.firstOrNull()?.index?:-1));clock=span.outputUntil}
        val targetStamp=stamp(output);val ranges=spans.map{it.outputFrom to it.outputUntil};val target=inspect(output,ranges,stop)
        // Metadata and full raw AAC payload comparison is deliberately
        // first. Most ordinary lossy encodes cannot pass this subset;
        // do not spend a full video decode session on those cases.
        val priors=sources.map{stamp(it.file)}
        val originals=sources.mapIndexed{i,source->active(stop);val span=spans[i]
            val length=span.outputUntil-span.outputFrom;val actual=inspect(source.file,listOf(0L to length),stop,listOf(source.videoTrack,span.audioTrack).filter{it>=0})
            val a=actual.metadata;val b=target.metadata
            require(a.geometry==b.geometry&&a.global==b.global&&a.videoMetadata==b.videoMetadata&&a.audioMetadata==b.audioMetadata)
            require(actual.clocks.video.counts.single()==target.clocks.video.counts[i]&&actual.clocks.video.clocks.single()==target.clocks.video.clocks[i]&&a.videoSides.single()==b.videoSides[i])
            require((actual.clocks.audio==null)==(target.clocks.audio==null))
            if(actual.clocks.audio!=null){val audio=checkNotNull(target.clocks.audio)
                require(actual.clocks.audio.counts.single()==audio.counts[i]&&actual.clocks.audio.clocks.single()==audio.clocks[i]&&a.audioPackets.single()==b.audioPackets[i])}
            actual
        }
        val targetFrames=NexusVideoSpatialEdition.assemblyFrames(output,target.clocks.video.index,target.metadata.geometry,ranges,target.clocks.video.counts,stop)
        val rows=JSONArray()
        for(i in sources.indices){active(stop);val source=sources[i];val span=spans[i];val actual=originals[i];val a=actual.metadata
            val frames=NexusVideoSpatialEdition.assemblyFrames(source.file,actual.clocks.video.index,a.geometry,listOf(0L to (span.outputUntil-span.outputFrom)),actual.clocks.video.counts,stop)
            require(frames.decoder==targetFrames.decoder&&frames.frames.single()==targetFrames.frames[i])
            active(stop);require(NexusOriginalStore.matches(source.file,source.item.length,source.item.sha256)&&stable(priors[i],stamp(source.file))){"Source changed during full episode proof"}
            rows.put(JSONObject().put("sha",source.item.sha256).put("location",source.item.locationId).put("bytes",source.item.length)
                .put("fromUs",span.outputFrom).put("untilUs",span.outputUntil).put("frames",actual.clocks.video.counts.single())
                .put("frameDigest",frames.frames.single()).put("videoClock",actual.clocks.video.clocks.single()).put("videoSide",a.videoSides.single())
                .put("audioCount",actual.clocks.audio?.counts?.single()?:0L).put("audioClock",actual.clocks.audio?.clocks?.single()?:JSONObject.NULL)
                .put("audioPayload",a.audioPackets.singleOrNull()?:JSONObject.NULL))
        }
        active(stop);require(NexusOriginalStore.matches(output,outputItem.length,outputItem.sha256)&&stable(targetStamp,stamp(output))){"Output changed during full episode proof"}
        return JSONObject().put("method",METHOD).put("outputSha",outputItem.sha256).put("outputLocation",outputItem.locationId)
            .put("outputBytes",outputItem.length).put("journalDigest",journalDigest).put("durationUs",clock)
            .put("width",target.metadata.geometry.width).put("height",target.metadata.geometry.height).put("decoder",targetFrames.decoder)
            .put("container",target.metadata.global).put("videoMetadata",target.metadata.videoMetadata)
            .put("audioMetadata",target.metadata.audioMetadata?:JSONObject.NULL).put("sources",rows)
    }
}
