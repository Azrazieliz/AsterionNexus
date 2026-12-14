package com.asterion.nexus

import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Output track length and three sample frames can miss an entire middle
 * episode. Inspect the reopened stream once and retain only the packet
 * edges of each planned output interval, not an in-memory sample table.
 * This is decodability/timing evidence, NOT a semantic scene oracle. */
internal object NexusEpisodeJoinReadback {
    const val METHOD="transcoded-boundary-decode/1"
    data class Span(val start:Long,val end:Long,val firstFrame:Long,val lastFrame:Long,
                    val firstAudio:Long,val lastAudio:Long)

    class Clocks(durationsMs:List<Long>) {
        private val starts=LongArray(durationsMs.size+1)
        private val firstFrame=LongArray(durationsMs.size){-1L}
        private val lastFrame=LongArray(durationsMs.size){-1L}
        private val firstAudio=LongArray(durationsMs.size){-1L}
        private val lastAudio=LongArray(durationsMs.size){-1L}
        init {
            require(durationsMs.isNotEmpty())
            durationsMs.forEachIndexed { i,d ->
                require(d>0)
                starts[i+1]=Math.addExact(starts[i],Math.multiplyExact(d,1000L))
            }
        }
        /** Extractors can emit B frames out of presentation order. Negative
         * priming timestamps and padded terminal samples are not a clip. */
        fun observe(pts:Long,video:Boolean) {
            if(pts<0 || pts>=starts.last())return
            val position=starts.binarySearch(pts)
            val i=if(position>=0)position else -position-2
            val first=if(video)firstFrame else firstAudio
            val last=if(video)lastFrame else lastAudio
            if(first[i]<0 || pts<first[i])first[i]=pts
            if(pts>last[i])last[i]=pts
        }
        fun finish(audio:List<Boolean>,packetExtentUs:Long):List<Span> {
            require(audio.size==firstFrame.size && packetExtentUs>0)
            return firstFrame.indices.map { i ->
                check(firstFrame[i]>=0){"No output video packet for retained clip "+(i+1)}
                if(audio[i] && starts[i+1]-starts[i]>=packetExtentUs)
                    check(firstAudio[i]>=0){"No output audio packet for retained clip "+(i+1)}
                Span(starts[i],starts[i+1],firstFrame[i],lastFrame[i],firstAudio[i],lastAudio[i])
            }
        }
    }

    fun inspect(file:File,clips:List<NexusVideoExport.Clip>,selected:List<Int>,stop:()->Unit):JSONArray {
        val clocks=Clocks(clips.map{it.endMs-it.startMs})
        var video=-1
        var audio=-1
        var extent=Long.MAX_VALUE
        val extractor=MediaExtractor()
        val spans=try {
            extractor.setDataSource(file.absolutePath)
            for(i in 0 until extractor.trackCount) {
                val format=extractor.getTrackFormat(i)
                val mime=format.getString("mime").orEmpty()
                when {
                    mime.startsWith("video/") -> video=i
                    mime.startsWith("audio/") -> {
                        audio=i
                        val rate=format.getInteger("sample-rate")
                        check(rate>0)
                        // Allow two complete HE-AAC access units for rounding.
                        extent=(4096L*1_000_000L+rate-1L)/rate
                    }
                    else -> continue
                }
                extractor.selectTrack(i)
            }
            check(video>=0 && (audio>=0)==selected.any{it>=0}){"Output track mapping changed."}
            while(extractor.sampleTrackIndex>=0) {
                stop()
                check(extractor.sampleSize>0L){"Empty sample in output."}
                clocks.observe(extractor.sampleTime,extractor.sampleTrackIndex==video)
                if(!extractor.advance())break
            }
            clocks.finish(selected.map{it>=0},extent)
        } finally { extractor.release() }
        val rows=JSONArray()
        val retriever=MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            for(span in spans) {
                for(time in longArrayOf(span.firstFrame,span.lastFrame).distinct()) {
                    stop()
                    val frame=retriever.getScaledFrameAtTime(time,MediaMetadataRetriever.OPTION_CLOSEST,240,160)
                        ?: error("Could not decode a retained clip boundary.")
                    frame.recycle()
                }
                rows.put(JSONObject().put("output_from_us",span.start).put("output_until_us",span.end)
                    .put("first_frame_us",span.firstFrame).put("last_frame_us",span.lastFrame)
                    .put("first_audio_us",span.firstAudio).put("last_audio_us",span.lastAudio))
            }
        } finally { retriever.release() }
        return rows
    }
}
