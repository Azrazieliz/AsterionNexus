package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.media.MediaPlayer
import android.net.Uri
import android.widget.*

/** A read-only preview never opens the watched player, its durable queue,
 * its saved language preferences, or its progress writer. Both the editor
 * and join review use this same explicit, fail-quiet audio selection. */
internal data class NexusClipPlayback(val name:String,val uri:Uri,val duration:Long,
    val audioTracks:List<NexusVideoExport.AudioTrack>,val selectedTrack:Int)

internal class NexusClipHandle(val dialog:AlertDialog,val pause:()->Unit){
    fun dismiss(){dialog.dismiss()}
}

internal fun Activity.showNexusClip(source:NexusClipPlayback,initial:NexusCutLayout.Marks,
        cue:Int?=null,applyMarks:((NexusCutLayout.Marks)->Unit)?=null,
        closed:(AlertDialog)->Unit):NexusClipHandle{
    val reviewOnly=applyMarks==null
    val selectedTrack=source.selectedTrack
    var boundary=cue
    var marks:NexusCutLayout.Marks=initial
    val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    val video=VideoView(this)
    panel.addView(video,LinearLayout.LayoutParams(-1,(240*resources.displayMetrics.density).toInt()))
    val position=TextView(this)
    panel.addView(position)
    val listening=TextView(this).apply{text=if(selectedTrack<0)"Silent preview" else "Checking selected audio…"}
    panel.addView(listening)
    val seek=SeekBar(this).apply{max=source.duration.toInt();isEnabled=false}
    panel.addView(seek)
    val controls=LinearLayout(this)
    var prepared=false
    var failed=false
    var dragging=false
    val handler=android.os.Handler(mainLooper)
    val scroll=ScrollView(this).apply{addView(panel)}
    val dialog=AlertDialog.Builder(this).setTitle(source.name).setView(scroll)
        .setPositiveButton(if(reviewOnly)"Close" else "Apply marks"){_,_->
            if(marks!=initial)applyMarks?.invoke(marks)
        }.apply{if(!reviewOnly)setNegativeButton("Cancel",null)}.create()
    var audioSubscription:AutoCloseable?=null
    var heard:(()->Boolean)?=null
    fun detachAudio(){heard=null;runCatching{audioSubscription?.close()};audioSubscription=null}
    fun stopPreview(){
        failed=true
        prepared=false
        seek.isEnabled=false
        detachAudio()
        handler.removeCallbacksAndMessages(null)
        runCatching{video.stopPlayback()}
        position.text=if(reviewOnly)"Preview unavailable. Check that the original still opens." else "Preview unavailable. Use numerical marks."
    }
    fun display(){
        fun stamp(ms:Int)=NexusCutLayout.clock(ms.toLong())
        position.text=stamp(video.currentPosition)+" · Clip "+stamp(marks.start)+" – "+stamp(marks.end)+
            (boundary?.let{"\nBoundary · "+stamp(it)}?:"")
    }
    var seekMedia:MediaPlayer?=null
    fun jump(to:Int){
        if(reviewOnly)checkNotNull(seekMedia).seekTo(
            to.coerceIn(marks.start,marks.end-1).toLong(),MediaPlayer.SEEK_CLOSEST)
        else video.seekTo(to)
    }
    fun fence(){
        if(reviewOnly){
            seek.min=0
            seek.max=marks.end-1
            seek.min=marks.start
        }
    }
    val ticker=object:Runnable{
        override fun run(){
            if(!prepared || !dialog.isShowing || isDestroyed)return
            try{
                if(video.isPlaying){
                    if(heard?.invoke()==false)detachAudio()
                    if(video.currentPosition>=marks.end){video.pause();jump(marks.start)}
                }
                if(!dragging)seek.progress=video.currentPosition
                display();handler.postDelayed(this,if(reviewOnly)50L else 150L)
            }catch(_:RuntimeException){
                stopPreview()
            }
        }
    }
    fun button(label:String,action:()->Unit){controls.addView(Button(this).apply{
        text=label;isAllCaps=false
        setOnClickListener{if(prepared)try{action()}catch(_:RuntimeException){stopPreview()}}
    },LinearLayout.LayoutParams(0,-2,1f))}
    button("Play / pause"){
        if(video.isPlaying)video.pause()else{
            if(heard?.invoke()==false)detachAudio()
            if(video.currentPosition !in marks.start until marks.end)jump(marks.start)
            video.start()
        }
    }
    if(!reviewOnly){
        fun setMark(first:Boolean){
            val value=video.currentPosition.toLong()
            val proposed=NexusCutLayout.preview(NexusCutLayout.Span(
                if(first)value else marks.start.toLong(),if(first)marks.end.toLong() else value,source.duration))
            if(proposed==null){
                Toast.makeText(this,if(first)"Mark in before the end." else "Mark out after the start.",Toast.LENGTH_SHORT).show()
                return
            }
            marks=proposed
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled=marks!=initial
            display()
        }
        button("Mark in"){setMark(true)}
        button("Mark out"){setMark(false)}
    }else if(cue==null){
        fun context(at:Int?){
            video.pause()
            marks=if(at==null)initial else NexusCutLayout.around(at.toLong(),source.duration)
            boundary=at
            fence();jump(marks.start);display()
        }
        button("Start ±4s"){context(initial.start)}
        button("End ±4s"){context(initial.end)}
        button("Scene"){context(null)}
    }
    panel.addView(controls)
    seek.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
        override fun onStartTrackingTouch(bar:SeekBar){dragging=true;runCatching{video.pause()}.onFailure{stopPreview()}}
        override fun onStopTrackingTouch(bar:SeekBar){dragging=false}
        override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean){
            if(fromUser&&prepared)runCatching{jump(value)}.onFailure{stopPreview()}
        }
    })
    dialog.setOnDismissListener{
        seekMedia=null
        video.setOnPreparedListener(null);video.setOnErrorListener(null)
        stopPreview()
        closed(dialog)
    }
    video.setOnPreparedListener{media->
        detachAudio()
        if(failed || !dialog.isShowing || isDestroyed || runCatching{media.setVolume(0f,0f)}.isFailure){
            stopPreview();return@setOnPreparedListener
        }
        val kind=android.media.MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO
        if(selectedTrack>=0 && dialog.isShowing){
            audioSubscription=runCatching{
                val available=media.trackInfo.mapIndexedNotNull{index,info->
                    if(info.trackType==kind)index to info.language else null
                }.toMap()
                val playerTrack=checkNotNull(NexusEpisodeLanguage.previewIndex(source.audioTracks,selectedTrack,available))
                if(media.getSelectedTrack(kind)!=playerTrack)media.selectTrack(playerTrack)
                check(media.getSelectedTrack(kind)==playerTrack)
                val label="Selected track "+selectedTrack+
                    (if(available.size>1)" by declared language" else "")
                fun matches():Boolean{
                    if(media.getSelectedTrack(kind)==playerTrack)return true
                    media.setVolume(0f,0f)
                    listening.text="Audio selection changed · silent preview"
                    return false
                }
                heard=::matches
                com.openlocal.office.core.FgApplicationAudio.observe(this){muted->
                    if(dialog.isShowing && !isDestroyed)runCatching{
                        if(matches()){
                            val level=com.openlocal.office.core.FgApplicationAudio.volume(muted,false)
                            media.setVolume(level,level)
                            listening.text=if(muted)"Nexus muted · $label" else label
                        }
                    }.onFailure{stopPreview()}
                }
            }.getOrElse{
                heard=null
                if(runCatching{media.setVolume(0f,0f)}.isFailure){stopPreview();return@setOnPreparedListener}
                listening.text="Silent preview · cannot identify track "+selectedTrack+" in the player. Export choice unchanged."
                null
            }
        }
        // Policy observers deliver their first value synchronously.
        // A failed mute must not be undone by this ready callback.
        if(failed){detachAudio();return@setOnPreparedListener}
        runCatching{
            seekMedia=media;fence();jump(marks.start);display()
            prepared=true;seek.isEnabled=true
            handler.removeCallbacks(ticker);handler.post(ticker)
        }.onFailure{stopPreview()}
    }
    video.setOnErrorListener{_,_,_->stopPreview();true}
    val handle=NexusClipHandle(dialog){runCatching{video.pause()}.onFailure{stopPreview()}}
    dialog.show()
    if(!reviewOnly)dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled=false
    runCatching{video.setVideoURI(source.uri)}.onFailure{stopPreview()}
    return handle
}
