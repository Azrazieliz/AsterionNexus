package com.azrael.pixivdumpsync

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import java.lang.ref.WeakReference
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicLong

/** An actual view attachment owns exactly one current preview request.
 * Detach cancels obsolete queued work; reattach validates the account/cache
 * again. The same key cannot accidentally deliver a previous generation. */
internal object ViewPreviewRequests {
    private val main=Handler(Looper.getMainLooper())
    private val accessEpoch=AtomicLong()
    private val attached=java.util.WeakHashMap<Binding,Unit>()
    private var observing:android.content.Context?=null
    private val refreshAttached=Runnable{
        attached.keys.toList().forEach{it.refreshAccess()}
    }
    private val observer=object:android.database.ContentObserver(main){
        override fun onChange(selfChange:Boolean){invalidateAccess()}
    }

    /** Invalidate the worker ticket immediately; then clear and revalidate
     * only attached views on the main thread. No raw session data leaves
     * the session owner, and no global derived-cache purge is required. */
    fun invalidateAccess(){
        accessEpoch.incrementAndGet()
        main.removeCallbacks(refreshAttached)
        main.post(refreshAttached)
    }
    private fun attach(binding:Binding,context:android.content.Context){
        attached[binding]=Unit
        if(observing==null){
            val app=context.applicationContext
            if(runCatching{app.contentResolver.registerContentObserver(
                DownloadStateSignals.previewAccessUri(app),false,observer)}.isSuccess)observing=app
        }
    }
    private fun unregister(binding:Binding){
        attached.remove(binding)
        if(attached.isEmpty()){
            observing?.let{app->runCatching{app.contentResolver.unregisterContentObserver(observer)}}
            observing=null
        }
    }

    private class Binding(
        image:ImageView,val key:String,val executor:ThreadPoolExecutor,
        var callback:((RemotePreviewState)->Unit)?,
        val placeholder:(ImageView)->Unit,
        val load:(()->Boolean)->Bitmap?,
        val render:(ImageView,Bitmap)->Unit
    ):View.OnAttachStateChangeListener{
        private val target=WeakReference(image)
        private val generation=AtomicLong()
        private var future:Future<*>?=null
        private var retry:Runnable?=null
        private var state=RemotePreviewState.LOADING
        private var completedAt=0L
        @Volatile private var admittedEpoch=accessEpoch.get()
        private fun valid(ticket:Long):Boolean{
            if(ticket!=generation.get()||admittedEpoch!=accessEpoch.get()||Thread.currentThread().isInterrupted)return false
            val v=target.get()?:return false
            return v.getTag(R.id.nexus_preview_request)===this&&v.tag==key&&v.isAttachedToWindow
        }
        private fun publish(ticket:Long,value:Bitmap?){
            main.post{
                if(!valid(ticket))return@post
                future=null;completedAt=android.os.SystemClock.elapsedRealtime()
                val v=target.get()?:return@post
                state=if(value==null)RemotePreviewState.UNAVAILABLE else RemotePreviewState.READY
                if(value!=null)render(v,value)else placeholder(v)
                callback?.invoke(state)
            }
        }
        private fun cancel(){
            generation.incrementAndGet()
            future?.cancel(true);future=null
            retry?.let{main.removeCallbacks(it)};retry=null
            executor.purge()
        }
        fun detach(){
            unregister(this)
            cancel()
            target.get()?.removeOnAttachStateChangeListener(this)
            callback=null
        }
        fun update(next:((RemotePreviewState)->Unit)?){
            callback=next
            val v=target.get()?:return
            if(v.isAttachedToWindow&&(admittedEpoch!=accessEpoch.get()||
                state==RemotePreviewState.UNAVAILABLE&&
                android.os.SystemClock.elapsedRealtime()-completedAt>15_000L))start()
            else callback?.invoke(state)
        }
        fun refreshAccess(){
            val v=target.get()?:return
            if(v.isAttachedToWindow&&v.getTag(R.id.nexus_preview_request)===this&&v.tag==key&&
                admittedEpoch!=accessEpoch.get())start()
        }
        fun start(){
            cancel()
            val v=target.get()?:return
            attach(this,v.context)
            admittedEpoch=accessEpoch.get()
            val ticket=generation.get()
            if(!valid(ticket))return
            state=RemotePreviewState.LOADING
            placeholder(v);callback?.invoke(state)
            submit(ticket,0)
        }
        private fun submit(ticket:Long,attempt:Int){
            if(!valid(ticket))return
            try{
                future=executor.submit{
                    if(valid(ticket)){
                        val bitmap=try{load{valid(ticket)}}catch(_:Exception){null}catch(_:OutOfMemoryError){null}
                        if(valid(ticket))publish(ticket,bitmap)
                    }
                }
            }catch(_:RejectedExecutionException){
                if(attempt<3){
                    val task=Runnable{retry=null;submit(ticket,attempt+1)}
                    retry=task;main.postDelayed(task,250L*(attempt+1))
                }else publish(ticket,null)
            }
        }
        override fun onViewAttachedToWindow(v:View){start()}
        override fun onViewDetachedFromWindow(v:View){
            unregister(this)
            cancel()
            if(v.getTag(R.id.nexus_preview_request)===this&&v.tag==key){
                placeholder(v as ImageView);state=RemotePreviewState.LOADING
            }
        }
    }
    fun clear(image:ImageView){
        (image.getTag(R.id.nexus_preview_request) as? Binding)?.detach()
        image.setTag(R.id.nexus_preview_request,null);image.tag=null
    }
    fun bind(image:ImageView,key:String,executor:ThreadPoolExecutor,
             onState:((RemotePreviewState)->Unit)?,
             placeholder:(ImageView)->Unit,load:(()->Boolean)->Bitmap?,
             render:(ImageView,Bitmap)->Unit){
        val old=image.getTag(R.id.nexus_preview_request) as? Binding
        if(old!=null&&old.key==key&&image.tag==key){old.update(onState);return}
        clear(image)
        val binding=Binding(image,key,executor,onState,placeholder,load,render)
        image.tag=key;image.setTag(R.id.nexus_preview_request,binding)
        placeholder(image);image.addOnAttachStateChangeListener(binding)
        if(image.isAttachedToWindow)binding.start() else onState?.invoke(RemotePreviewState.LOADING)
    }
}
