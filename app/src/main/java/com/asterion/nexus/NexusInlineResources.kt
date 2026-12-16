package com.asterion.nexus

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.azrael.pixivdumpsync.AcquisitionPowerMarker
import com.azrael.pixivdumpsync.AppPower
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** An automatic inline decoder is optional, never a condition for Open. */
internal object NexusInlineResources{
    // AppPower atomically replaces a marker in the app-private directory;
    // watching the old file inode or legacy preference misses later changes.
    internal fun powerInvalidated(marker:String,path:String?)=path==null||path==marker

    fun available(powered:Boolean,motion:Boolean,saving:Boolean,heat:Int,lowMemory:Boolean)=
        powered&&motion&&!saving&&!lowMemory&&heat in PowerManager.THERMAL_STATUS_NONE until PowerManager.THERMAL_STATUS_SEVERE

    private fun sample(app:Context,power:PowerManager):Boolean{
        val manager=app.getSystemService(ActivityManager::class.java)?:return false
        val memory=ActivityManager.MemoryInfo()
        manager.getMemoryInfo(memory)
        return available(AppPower.enabled(app),ValueAnimator.areAnimatorsEnabled(),
            power.isPowerSaveMode,power.currentThermalStatus,memory.lowMemory)
    }

    /** A single observer set per visible gallery, not per row. Lose focus,
     * change section or pause and the entire effect is disposed. An explicit
     * memory trim retires animation for this visit; refocus samples anew. */
    @Composable fun permitted():Boolean{
        val app=LocalContext.current.applicationContext
        return produceState(false,app){
            val power=runCatching{app.getSystemService(PowerManager::class.java)}.getOrNull()?:return@produceState
            val marker=withContext(Dispatchers.IO){
                runCatching{AcquisitionPowerMarker(app.noBackupFilesDir).file}.getOrNull()
            }?:return@produceState
            val directory=marker.parentFile?:return@produceState
            val signals=Channel<Unit>(Channel.CONFLATED)
            var version=0L
            var trimmed=false
            fun refresh(hold:Boolean=false){
                if(hold)value=false
                version++
                signals.trySend(Unit)
            }
            val heat=PowerManager.OnThermalStatusChangedListener{refresh(it>=PowerManager.THERMAL_STATUS_SEVERE)}
            val battery=object:BroadcastReceiver(){
                override fun onReceive(context:Context,intent:Intent){refresh(true)}
            }
            val main=Handler(Looper.getMainLooper())
            val motion=object:ContentObserver(main){
                override fun onChange(selfChange:Boolean){refresh(true)}
            }
            var observing=true
            val switched=object:FileObserver(directory,
                FileObserver.CREATE or FileObserver.MOVED_TO or FileObserver.MOVED_FROM or
                FileObserver.DELETE or FileObserver.CLOSE_WRITE or FileObserver.ATTRIB or
                FileObserver.DELETE_SELF or FileObserver.MOVE_SELF){
                override fun onEvent(event:Int,path:String?){
                    if(powerInvalidated(marker.name,path))main.post{
                        if(observing){
                            if(path==null)trimmed=true
                            refresh(true)
                        }
                    }
                }
            }
            val memory=object:ComponentCallbacks2{
                override fun onConfigurationChanged(newConfig:Configuration)=Unit
                override fun onTrimMemory(level:Int){
                    if(level>=ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)onLowMemory()
                }
                override fun onLowMemory(){trimmed=true;refresh(true)}
            }
            try{
                app.registerComponentCallbacks(memory)
                power.addThermalStatusListener(app.mainExecutor,heat)
                ContextCompat.registerReceiver(app,battery,IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED)
                app.contentResolver.registerContentObserver(
                    Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),false,motion)
                switched.startWatching()
                refresh()
                // Some devices can silently lose an inotify watch. Resample
                // only while this gallery is visible, without decoder churn.
                while(!trimmed){
                    withTimeoutOrNull(5000L){signals.receive()}
                    if(trimmed)break
                    val before=version
                    val permitted=withContext(Dispatchers.IO){sample(app,power)}
                    if(before==version&&!trimmed)value=permitted
                }
            }catch(cancel:kotlinx.coroutines.CancellationException){
                throw cancel
            }catch(_:RuntimeException){
                // Keep the poster and explicit player when a device does not
                // expose a reliable resource or accessibility signal.
                value=false
            }finally{
                observing=false
                runCatching{switched.stopWatching()}
                runCatching{app.contentResolver.unregisterContentObserver(motion)}
                runCatching{app.unregisterReceiver(battery)}
                runCatching{power.removeThermalStatusListener(heat)}
                runCatching{app.unregisterComponentCallbacks(memory)}
                signals.close()
            }
        }.value
    }
}
