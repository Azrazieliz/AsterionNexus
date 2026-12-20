package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.InterruptedIOException

/** Microseconds come from the accepted render receipt, not a fresh estimate
 * from file lengths. Null OUT means the actual end of the selected stream.
 * Null audio means the MP4's sole main track, -1 means an intentional mute. */
internal data class NexusJoinClip private constructor(
    val item:NexusRegistry.Item,val cueUs:Long?,val leftUs:Long,val rightUs:Long?,val track:Int?,val rendered:Boolean,
    private val selection:Boolean=false
){
    data class Window(val cue:Int?,val marks:NexusCutLayout.Marks)
    fun window(duration:Long):Window{
        require(duration in 1L..Int.MAX_VALUE.toLong() && leftUs>=0)
        if(selection){
            // The one-clip editor stores whole milliseconds. Reject a
            // shortened original rather than clamp its reviewed trim.
            require(leftUs%1000L==0L && (rightUs==null || rightUs%1000L==0L))
            val span=NexusCutLayout.Span(leftUs/1000L,rightUs?.div(1000L)?:duration,duration)
            // A null cue enables Scene / Start / End in the read-only player.
            return Window(null,requireNotNull(NexusCutLayout.preview(span)))
        }
        val cue=cueUs?.let{require(it>=0L);it/1000L}?:duration
        val right=rightUs?.let{require(it>0L);minOf(duration,1L+(it-1L)/1000L)}?:duration
        val bounds=NexusCutLayout.around(cue,duration,leftUs/1000L,right)
        return Window(cue.toInt(),bounds)
    }
    fun selectedAudio(tracks:List<NexusVideoExport.AudioTrack>):Int{
        val selected=track?:return checkNotNull(tracks.singleOrNull()).index
        require(selected==-1||selected>=0 && tracks.count{it.index==selected}==1)
        return selected
    }
    companion object {
        fun single(review:NexusEpisodeJoinReview.Review,rendered:Boolean):NexusJoinClip{
            val clip=review.clips.single()
            require(review.encoded && clip.start==0L)
            if(rendered)return NexusJoinClip(review.output,null,0L,null,
                if(review.muted)-1 else null,true,selection=true)
            val original=requireNotNull(review.originals[clip.sha])
            require(original.sha256==clip.sha)
            return NexusJoinClip(original,null,clip.from,requireNotNull(clip.until),clip.track,
                false,selection=true)
        }
        fun outgoing(item:NexusRegistry.Item,clip:NexusEpisodeJoinReview.Interval):NexusJoinClip{
            require(item.sha256==clip.sha)
            return NexusJoinClip(item,clip.until,clip.from,null,clip.track,false)
        }
        fun incoming(item:NexusRegistry.Item,clip:NexusEpisodeJoinReview.Interval):NexusJoinClip{
            require(item.sha256==clip.sha)
            return NexusJoinClip(item,clip.from,0,clip.until,clip.track,false)
        }
        fun output(review:NexusEpisodeJoinReview.Review,before:NexusEpisodeJoinReview.Interval,
                   after:NexusEpisodeJoinReview.Interval):NexusJoinClip{
            require(before.end==after.start)
            return NexusJoinClip(review.output,after.start,before.start,after.end,
                if(review.muted)-1 else null,true)
        }
    }

    private fun exact(app:Context,registry:NexusRegistry,review:NexusEpisodeJoinReview.Review){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
        val current=if(rendered){
            check(item.registeredSelectionKey()==review.output.registeredSelectionKey())
            registry.findLocation(item.locationId,item.sha256)
        }else NexusEpisodeJoinReview.original(app,registry,item.sha256,review.pins[item.sha256])
        check(current?.registeredSelectionKey()==item.registeredSelectionKey())
    }
    fun prepare(app:Context,review:NexusEpisodeJoinReview.Review):Pair<NexusClipPlayback,Window>{
        val registry=NexusRegistry(app)
        exact(app,registry,review)
        // A private location never falls through to an arbitrary cloud
        // duplicate. A cloud position keeps its full checked remote version.
        val remote=item.sourceKind=="cloud-verified"
        val file=if(!remote)registry.original(item) else null
        val stamp=file?.let{NexusPrivateFileStamp(android.system.Os.lstat(it.path))}
        // The metadata probe and later VideoView open independently. Give
        // both the same verified row URI, not an unchecked private path.
        val uri=if(file!=null)NexusLibraryProvider.uriForJoinPreview(app,item)
            else NexusCloudRetention.exactPreviewUri(app,item)
        val audio=mutableListOf<NexusVideoExport.AudioTrack>()
        var duration:Long?=null
        val extractor=MediaExtractor()
        try{
            extractor.setDataSource(app,uri,null)
            for(i in 0 until extractor.trackCount){
                val format=extractor.getTrackFormat(i)
                val mime=format.getString(MediaFormat.KEY_MIME).orEmpty()
                if(mime.startsWith("video/")){
                    check(duration==null)
                    duration=if(format.containsKey(MediaFormat.KEY_DURATION))
                        format.getLong(MediaFormat.KEY_DURATION)/1000L else 0L
                }else if(mime.startsWith("audio/")){
                    val language=format.getString(MediaFormat.KEY_LANGUAGE).orEmpty().ifBlank{"und"}
                    audio+=NexusVideoExport.AudioTrack(i,language,mime)
                }
            }
        }finally{extractor.release()}
        val measured=checkNotNull(duration)
        val length=if(measured>0)measured else {
            val metadata=android.media.MediaMetadataRetriever()
            try{
                metadata.setDataSource(app,uri)
                checkNotNull(metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull())
            }finally{metadata.release()}
        }
        val bounds=window(length)
        exact(app,registry,review)
        if(file!=null)check(stamp==NexusPrivateFileStamp(android.system.Os.lstat(file.path)))
        return NexusClipPlayback(item.displayName,uri,length,audio,selectedAudio(audio)) to bounds
    }
}

@Composable internal fun NexusReviewJoinClip(review:NexusEpisodeJoinReview.Review,clip:NexusJoinClip,
        recheck:(NexusRegistry.Item)->Unit,close:()->Unit){
    val host=LocalContext.current as Activity
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val dismiss by rememberUpdatedState(close)
    var prepared by remember(review,clip){mutableStateOf<Pair<NexusClipPlayback,NexusJoinClip.Window>?>(null)}
    var failed by remember(review,clip){mutableStateOf(false)}
    LaunchedEffect(review,clip){
        try{
            val ready=runInterruptible(Dispatchers.IO){
                recheck(clip.item)
                clip.prepare(host.applicationContext,review)
            }
            if(host.isDestroyed||host.isFinishing||!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))dismiss()
            else prepared=ready
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){failed=true}
    }
    val ready=prepared
    if(failed||ready==null){
        AlertDialog(onDismissRequest=close,title={Text(if(failed)"Preview unavailable" else "Checking selected clip")},
            text={if(failed)Text("The exact source, timing or audio track couldn’t be reopened. Restore the original or reconnect TeraBox.")
                else LinearProgressIndicator()},
            confirmButton={TextButton(onClick=close){Text(if(failed)"Close" else "Cancel")}})
        return
    }
    DisposableEffect(ready,lifecycle){
        val handle=host.showNexusClip(ready.first,ready.second.marks,ready.second.cue){dismiss()}
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_PAUSE)handle.pause()
            if(event==Lifecycle.Event.ON_STOP)handle.dismiss()
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);handle.dismiss()}
    }
}
