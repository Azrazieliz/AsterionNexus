package com.azrael.pixivdumpsync

import android.app.Activity
import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference

/** One metadata fetch, multiple real consumers. Recreated creator cards
 * subscribe to the in-flight response instead of losing the update. */
internal class PreviewSubscribers<T> {
    private data class Observer<T>(val activity:WeakReference<Activity>,val callback:(T)->Unit)
    private val pending=HashMap<String,MutableList<Observer<T>>>()
    // Pure catalogue parsing must not require Android UI initialization.
    // Only actual asynchronous delivery needs the platform main looper.
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Synchronized fun subscribe(key:String,activity:Activity,callback:(T)->Unit):Boolean{
        val existing=pending[key]
        val observer=Observer(WeakReference(activity),callback)
        if(existing!=null){
            existing.removeAll{it.activity.get()?.let{owner->owner.isFinishing||owner.isDestroyed}!=false}
            // A pathological same-key redraw loop cannot retain unbounded
            // old view trees. Keep the newest current consumers.
            if(existing.size>=64)existing.removeAt(0)
            existing.add(observer);return false
        }
        pending[key]=arrayListOf(observer);return true
    }
    fun complete(key:String,value:T){
        val subscribers=synchronized(this){pending.remove(key)?.toList().orEmpty()}
        if(subscribers.isEmpty())return
        main.post{
            for(observer in subscribers){
                val activity=observer.activity.get()?:continue
                if(!activity.isFinishing&&!activity.isDestroyed)
                    runCatching{observer.callback(value)}.onFailure{
                        android.util.Log.w("NexusPreview","A creator preview view could not be updated")
                    }
            }
        }
    }
}
