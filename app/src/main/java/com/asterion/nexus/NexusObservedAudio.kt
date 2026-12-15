package com.asterion.nexus

import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openlocal.office.core.FgMediaPlayer
import com.openlocal.office.core.FgVideoTiming

/** This passively receives metadata from the admitted, ready stream. No
 * storage read, inferred credit, external cover lookup or Library mutation.
 * Dropping a memory-only observation returns the original format caption. */
internal object NexusObservedAudio {
    private val retained by lazy {
        val budget=(Runtime.getRuntime().maxMemory()/48L).coerceIn(256L*1024,12L*1024*1024).toInt()
        object:LruCache<String,FgMediaPlayer.AudioObservation>(budget){
            override fun sizeOf(key:String,value:FgMediaPlayer.AudioObservation):Int=
                256+2*(key.length+value.title().length+value.artist().length+value.album().length)+
                    (value.artwork()?.allocationByteCount?:0)
        }
    }

    fun registered(location:Long,sha:String):String?=
        if(location>0&&sha.matches(Regex("[0-9a-f]{64}")))"track:$location:$sha" else null

    fun device(uri:Uri,length:Long,modified:Long):String?=
        NexusDeviceRevision.Observation(length,modified).revision(uri)?.identity()

    fun cloud(uri:Uri):String?=FgVideoTiming.cloudKey(uri)?.let{"track:$it"}

    @JvmStatic fun observe(uri:Uri,kind:String,revision:String,value:FgMediaPlayer.AudioObservation){
        val key=when(kind){
            "local"->registered(uri.getQueryParameter("location")?.toLongOrNull()?:return,revision)
            "device"->revision.takeIf{it.startsWith("device-revision:")}
            "cloud"->cloud(uri)
            else->null
        }?:return
        if(key.length<=384)retained.put(key,value)
    }

    @Composable fun current(key:String?):FgMediaPlayer.AudioObservation? {
        if(key==null)return null
        val lifecycle=LocalLifecycleOwner.current.lifecycle
        var value by remember(key){mutableStateOf(retained.get(key))}
        DisposableEffect(lifecycle,key){
            val observer=LifecycleEventObserver{_,event->
                if(event==Lifecycle.Event.ON_RESUME)value=retained.get(key)
            }
            lifecycle.addObserver(observer)
            onDispose{lifecycle.removeObserver(observer)}
        }
        return value
    }
}
