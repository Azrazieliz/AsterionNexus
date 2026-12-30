package com.asterion.nexus

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.Clock
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaExtractor
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.transformer.AssetLoader
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.ExoPlayerAssetLoader
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** Exact-index demux for source codecs that cannot be packet-remuxed to MP4.
 * Android's existing extractor supplies the actual selected compressed packets
 * and codec configuration directly to the existing Media3 decode/encode path.
 * No alternate track, transcoded intermediate or fabricated source is created. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object NexusSelectedMediaInput {
    const val METHOD="exact-selected-source-packets/1"

    /** A clip-specific admission observation, not a byte-equality claim about
     * the later lossy encode. The final output still requires independent
     * duration, track, full interval clocks, boundary decode and SHA checks. */
    class Selection(val source:NexusVideoExport.Source,val clip:NexusVideoExport.Clip,val audio:Int){
        private var videoPackets=0L
        private var audioPackets=0L
        private var firstVideo=Long.MAX_VALUE
        private var lastVideo=Long.MIN_VALUE
        private var firstAudio=Long.MAX_VALUE
        private var lastAudio=Long.MIN_VALUE
        val fromUs=Math.multiplyExact(clip.startMs,1000L)
        val untilUs=Math.multiplyExact(clip.endMs,1000L)
        init{
            require(clip.sha==source.item.sha256&&source.videoTrack>=0&&audio!=source.videoTrack)
            require(audio<0||source.audioTracks.any{it.index==audio})
        }
        @Synchronized fun observed(track:Int,time:Long){
            if(time<fromUs||time>=untilUs)return
            when(track){
                source.videoTrack->{videoPackets=Math.addExact(videoPackets,1);firstVideo=minOf(firstVideo,time);lastVideo=maxOf(lastVideo,time)}
                audio->{audioPackets=Math.addExact(audioPackets,1);firstAudio=minOf(firstAudio,time);lastAudio=maxOf(lastAudio,time)}
                else->error("Unselected packet admitted")
            }
        }
        @Synchronized fun verify():JSONObject{
            check(videoPackets>0){"No original video packets admitted for a retained interval"}
            val rate=source.audioTracks.firstOrNull{it.index==audio}?.rate?:0
            val minimumAudioExtent=if(rate>0)(4096L*1_000_000L+rate-1)/rate else 0
            if(audio>=0&&untilUs-fromUs>=minimumAudioExtent)check(audioPackets>0){"No selected main-audio packets admitted for a retained interval"}
            return JSONObject().put("source_sha",source.item.sha256).put("video_track",source.videoTrack).put("main_audio_track",audio)
                .put("from_us",fromUs).put("until_us",untilUs).put("video_packets",videoPackets).put("audio_packets",audioPackets)
                .put("first_video_us",firstVideo).put("last_video_us",lastVideo)
                .put("first_audio_us",if(audioPackets>0)firstAudio else JSONObject.NULL)
                .put("last_audio_us",if(audioPackets>0)lastAudio else JSONObject.NULL)
        }
    }

    /** One exact admitted source per edited item. Other items keep the
     * established decoder/asset loader and already packet-verified stages. */
    fun factory(context:Context,selections:Map<String,Selection>,cancel:AtomicBoolean):AssetLoader.Factory {
        val decoders=DefaultDecoderFactory.Builder(context).build()
        val normal=ExoPlayerAssetLoader.Factory(context,decoders,Clock.DEFAULT)
        return AssetLoader.Factory{edited,looper,listener,settings->
            val selected=selections[edited.mediaItem.mediaId]
            if(selected==null)normal.createAssetLoader(edited,looper,listener,settings)
            else{
                require(edited.mediaItem.localConfiguration?.uri==Uri.fromFile(selected.source.file))
                require(edited.removeAudio==(selected.audio<0)&&!edited.removeVideo)
                val factory=ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context),
                    ProgressiveMediaExtractor.Factory{SelectedExtractor(selected,cancel)})
                ExoPlayerAssetLoader.Factory(context,decoders,Clock.DEFAULT,factory)
                    .createAssetLoader(edited,looper,listener,settings)
            }
        }
    }

    private class SelectedExtractor(private val selection:Selection,private val cancel:AtomicBoolean):ProgressiveMediaExtractor {
        private var media:MediaExtractor?=null
        private var outputs:Map<Int,TrackOutput> = emptyMap()
        // ProgressiveMediaPeriod needs progress to bound its sample queues.
        // This is the actual number of submitted selected packet bytes since
        // the last requested seek, not an asserted physical container offset.
        private var position=0L
        private var data=ByteBuffer.allocateDirect(1024)
        private val extent=selection.source.file.length()
        private val modified=selection.source.file.lastModified()
        private fun stop(){
            if(cancel.get()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Selected input cancelled")
        }
        private val packetReader=DataReader{target,offset,length->
            if(!data.hasRemaining())C.RESULT_END_OF_INPUT else {
                val count=minOf(length,data.remaining())
                data.get(target,offset,count);count
            }
        }
        override fun init(input:DataReader,uri:Uri,responseHeaders:Map<String,List<String>>,position:Long,length:Long,
                          output:ExtractorOutput){
            stop()
            val source=selection.source
            check(uri==Uri.fromFile(source.file)&&source.file.length()==extent&&source.file.lastModified()==modified&&extent==source.item.length)
            if(media!=null)return
            val extractor=MediaExtractor()
            try{
                extractor.setDataSource(source.file.absolutePath)
                val trackIds=listOfNotNull(source.videoTrack,selection.audio.takeIf{it>=0})
                outputs=trackIds.associateWith{index->
                    val f=extractor.getTrackFormat(index)
                    val video=index==source.videoTrack
                    val mime=f.getString(MediaFormat.KEY_MIME).orEmpty()
                    if(video)require(mime.startsWith("video/")&&(source.videoMime.isEmpty()||source.videoMime==mime))
                    else require(source.audioTracks.single{it.index==index}.mime==mime)
                    val format=selectedFormat(f,index,video)
                    val track=output.track(index,if(video)C.TRACK_TYPE_VIDEO else C.TRACK_TYPE_AUDIO)
                    track.format(format)
                    // Audio samples do not need video keyframe dependencies.
                    extractor.selectTrack(index)
                    track
                }
                output.endTracks()
                output.seekMap(object:SeekMap{
                    override fun isSeekable()=true
                    override fun getDurationUs()=Math.multiplyExact(source.duration,1000L)
                    // The actual demux seeks on its own time clock to the
                    // previous synchronization packet. A request returns
                    // zero as its adapter input position, not a byte claim.
                    override fun getSeekPoints(timeUs:Long)=SeekMap.SeekPoints(SeekPoint(timeUs.coerceAtLeast(0L),0L))
                })
                media=extractor
                this.position=position
            }catch(e:Throwable){extractor.release();throw e}
        }
        private fun selectedFormat(f:MediaFormat,index:Int,video:Boolean):Format{
            val builder=MediaFormatUtil.createFormatFromMediaFormat(f).buildUpon()
                .setId(index).setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            if(video){
                for((horizontal,vertical) in listOf("sar-width" to "sar-height","pixel-aspect-ratio-width" to "pixel-aspect-ratio-height")){
                    if(!f.containsKey(horizontal)&&!f.containsKey(vertical))continue
                    require(f.containsKey(horizontal)&&f.containsKey(vertical))
                    val h=f.getInteger(horizontal);val v=f.getInteger(vertical)
                    require(h>0&&v>0);builder.setPixelWidthHeightRatio(h.toFloat()/v.toFloat());break
                }
            }else{
                if(f.containsKey(MediaFormat.KEY_ENCODER_DELAY))builder.setEncoderDelay(f.getInteger(MediaFormat.KEY_ENCODER_DELAY))
                if(f.containsKey(MediaFormat.KEY_ENCODER_PADDING))builder.setEncoderPadding(f.getInteger(MediaFormat.KEY_ENCODER_PADDING))
            }
            return builder.build()
        }
        override fun seek(position:Long,timeUs:Long){
            stop()
            check(position==0L){"Unexpected selected-input seek address"}
            checkNotNull(media).seekTo(timeUs.coerceAtLeast(0L),MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            this.position=position
        }
        override fun getCurrentInputPosition()=position
        override fun disableSeekingOnMp3Streams()=Unit
        override fun read(holder:PositionHolder):Int{
            stop()
            val ex=checkNotNull(media)
            val index=ex.sampleTrackIndex
            if(index<0)return Extractor.RESULT_END_OF_INPUT
            val track=outputs[index]?:throw IOException("Unselected stream appeared in decoder input")
            val size=ex.sampleSize
            require(size>0L&&size<=Int.MAX_VALUE)
            val count=size.toInt()
            val flags=ex.sampleFlags
            require(flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0){
                "Encrypted or incomplete selected packet cannot be verified"
            }
            if(data.capacity()<count){
                NexusEpisodeResources.requireHeap(Math.multiplyExact(size,2L),"Selected decoder packet workspace")
                data=ByteBuffer.allocateDirect(count)
            }
            data.clear();check(ex.readSampleData(data,0)==count){"Selected source packet was truncated"}
            data.position(0);data.limit(count)
            var remaining=count
            while(remaining>0){
                stop()
                val consumed=track.sampleData(packetReader,remaining,false)
                check(consumed in 1..remaining){"Decoder input did not receive the complete selected packet"}
                remaining-=consumed
            }
            check(!data.hasRemaining())
            val timestamp=ex.sampleTime
            val video=index==selection.source.videoTrack
            track.sampleMetadata(timestamp,if(!video||flags and MediaExtractor.SAMPLE_FLAG_SYNC!=0)C.BUFFER_FLAG_KEY_FRAME else 0,
                count,0,null)
            selection.observed(index,timestamp)
            position=Math.addExact(position,size)
            ex.advance()
            return Extractor.RESULT_CONTINUE
        }
        override fun release(){media?.release();media=null;outputs=emptyMap()}
    }
}
