package com.asterion.nexus

import android.content.Context
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openlocal.office.core.FgApplicationAudio

/** UI binding only. Rounder's existing app policy remains authoritative.
 * Null is not a license to start audio, or an instruction to unmute. */
internal class NexusPlaybackAudio(private val app:Context){
    private var muted by mutableStateOf<Boolean?>(null)
    var saving by mutableStateOf(false)
        private set
    var retry by mutableIntStateOf(0)
        private set
    val audible get()=muted==false
    val label get()=when{
        saving->"Updating Nexus audio…"
        muted==null->"Retry Nexus audio settings"
        audible->"Mute Nexus"
        else->"Unmute Nexus"
    }

    fun observe(blocked:()->Unit):AutoCloseable?=try{
        FgApplicationAudio.observe(app){value->
            muted=value
            if(value)blocked()
        }
    }catch(_:RuntimeException){unavailable(blocked);null}
    fun unavailable(blocked:()->Unit){muted=null;blocked()}

    /** Recheck after slow preparation before starting real output. */
    fun canPlay():Boolean{
        if(!audible)return false
        muted=try{FgApplicationAudio.muted(app)}catch(_:RuntimeException){null}
        return audible
    }
    fun act(){
        if(saving)return
        val before=muted
        if(before==null){retry++;return}
        saving=true
        FgApplicationAudio.requestMuted(app,!before){saved->
            saving=false
            if(!saved)Toast.makeText(app,"Could not confirm the audio setting",Toast.LENGTH_SHORT).show()
            // Re-read after the commit, never invert a newer observer value.
            retry++
        }
    }
}

@Composable internal fun rememberNexusPlaybackAudio(onBlocked:()->Unit={}):NexusPlaybackAudio{
    val app=LocalContext.current.applicationContext
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val audio=remember(app,lifecycle){NexusPlaybackAudio(app)}
    val blocked by rememberUpdatedState(onBlocked)
    DisposableEffect(audio,audio.retry){
        var binding:AutoCloseable?=null
        fun detach(){
            val current=binding;binding=null
            runCatching{current?.close()}
            audio.unavailable(blocked)
        }
        val listener=LifecycleEventObserver{_,event->
            when(event){
                Lifecycle.Event.ON_RESUME->if(binding==null)binding=audio.observe{blocked()}
                Lifecycle.Event.ON_PAUSE->detach()
                else->Unit
            }
        }
        lifecycle.addObserver(listener)
        onDispose{lifecycle.removeObserver(listener);detach()}
    }
    return audio
}

@Composable internal fun NexusAudioRecovery(audio:NexusPlaybackAudio){
    if(!audio.audible)TextButton(enabled=!audio.saving,onClick=audio::act){Text(audio.label)}
}
