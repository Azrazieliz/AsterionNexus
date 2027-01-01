package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.azrael.pixivdumpsync.NocturneDesign as Design
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Main-thread admission for the panel's existing single worker. A tap
 * replaces a pending status observation, never another owner command. */
internal class NexusTranslationPanelTurns{
    class Turn(val owner:Boolean)
    private var current:Turn?=null
    private var contact:Any?=null
    val ownerBusy get()=current?.owner==true
    val idle get()=current==null
    val touching get()=contact!=null
    fun beginContact(){contact=Any()}
    fun releaseAfterDispatch():()->Unit{
        val ending=contact
        return {if(contact===ending)contact=null}
    }
    fun mayRender(turn:Turn)=turn.owner||!touching
    fun claim(owner:Boolean):Turn?{
        if(ownerBusy || !owner&&!idle)return null
        return Turn(owner).also{current=it}
    }
    fun complete(turn:Turn):Boolean{
        if(current!==turn)return false
        current=null
        return true
    }
}

/** The same owner workflow from Activity, the reader and file actions. Only
 * the visible panel observes this one local job. Opening it does not enqueue,
 * retry, contact a provider or start a model. */
internal class NexusTranslationPanel(private val activity:Activity,private val uri:Uri){
    private val app=activity.applicationContext
    private val registry=NexusRegistry(app)
    private val queue=NexusTranslationQueue(app)
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private val closed=AtomicBoolean(false)
    private val body=LinearLayout(activity).apply{
        orientation=LinearLayout.VERTICAL
        val inset=Design.px(activity,16)
        setPadding(inset,inset/2,inset,inset)
        setBackgroundColor(Design.surface)
    }
    private val turns=NexusTranslationPanelTurns()
    private val scroll=object:ScrollView(activity){
        override fun dispatchTouchEvent(event:MotionEvent):Boolean{
            val action=event.actionMasked
            if(action==MotionEvent.ACTION_DOWN)turns.beginContact()
            val handled=super.dispatchTouchEvent(event)
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||
                (action==MotionEvent.ACTION_DOWN&&!handled)){
                // Child Views may post performClick from UP. Keep them
                // attached until that dispatched click can claim its turn.
                val release=turns.releaseAfterDispatch()
                main.post{release()}
            }
            return handled
        }
    }.apply{addView(body)}
    private val dialog=AlertDialog.Builder(activity).setTitle("Translation")
        .setView(scroll).setNegativeButton("Close",null).create()
    private var shown:Display?=null
    private var selected:Target?=null
    private var automaticRequested=false
    private val tick=Runnable{
        if(active()&&!turns.touching&&dialog.window?.decorView?.hasWindowFocus()==true)observe() else later()
    }
    private data class Target(val id:Long,val sha:String,val title:String,val mime:String,val account:String,
                              val kind:String,val bytes:Long)
    private fun target(item:NexusRegistry.Item)=Target(item.locationId,item.sha256,item.displayName,
        item.mime,item.accountKey,item.sourceKind,item.length)
    private data class Display(val book:Target,val derivative:Boolean,val job:NexusTranslationQueue.CursorState?,
                               val status:String,val output:Target?,val missingWake:Boolean=false,
                               val upload:Target?=null)
    private fun active()=!closed.get() && !activity.isFinishing && !activity.isDestroyed && dialog.isShowing
    private fun later(){
        main.removeCallbacks(tick)
        if(active() && turns.idle)main.postDelayed(tick,if(shown?.job?.state in setOf("queued","running"))2500L else 6000L)
    }

    private fun read():Display {
        val item=NexusTranslationCopies.selected(app,uri)
        val book=target(item)
        check(selected==null || selected==book){"The selected copy changed. Reopen this book."}
        selected=book
        val sha=book.sha
        val derivative=registry.hasTranslationSource(sha)
        if(derivative)return Display(book,true,null,
            "Retained English edition.",null,
            upload=book.takeIf{NexusMediaEditionUpload.available(app,item)})
        val job=queue.cursorState(sha)
        // The ordinary UI is a status surface, not an acquisition or
        // language-selection gate. Existing automatic indexing schedules
        // eligible originals, and a lost Android wake is recovered here.
        if(job==null&&!automaticRequested&&!NexusLibraryProvider.retainedPin(app,uri)){
            NexusBookIndex(app).enqueueAutomatic(item);automaticRequested=true
        }
        if(job?.state in setOf("queued","running")&&!NexusBookWake.TRANSLATION.scheduled(app))
            queue.schedule()
        val status=if(job==null)NexusBookIndex(app).status(sha) else queue.status(sha)
        val output=NexusTranslationReadingReadiness.existingReading(app,sha,book.id)
        return Display(book,false,job,status,output?.let(::target))
    }

    fun show(){
        dialog.setOnDismissListener{
            closed.set(true)
            main.removeCallbacks(tick)
            worker.shutdownNow()
        }
        dialog.show()
        body.addView(ProgressBar(activity))
        observe()
    }

    private fun <T> submit(owner:Boolean,title:String="Checking book…",work:()->T,done:(Result<T>)->Unit){
        if(!active())return
        val turn=turns.claim(owner)?:return
        main.removeCallbacks(tick)
        if(owner)dialog.setTitle(title)
        worker.execute{
            val result=runCatching{
                if(closed.get()||Thread.currentThread().isInterrupted)throw InterruptedException()
                work()
            }
            main.post{
                if(!turns.complete(turn)||!active())return@post
                // A passive read started before DOWN is not permission to
                // remove the button the owner is still pressing.
                if(!turns.mayRender(turn)){later();return@post}
                if(owner)dialog.setTitle("Translation")
                done(result)
                later()
            }
        }
    }

    private fun observe(expected:Display?=null,operation:((Display)->Unit)?=null,
                        after:((Display)->Unit)?=null){
        submit(expected!=null || operation!=null || after!=null,work={
            val live=read()
            if(expected!=null){
                check(live.book==expected.book && live.derivative==expected.derivative &&
                    live.job?.location==expected.job?.location && live.job?.state==expected.job?.state &&
                    live.job?.language==expected.job?.language &&
                    live.job?.model==expected.job?.model && live.job?.lease==expected.job?.lease &&
                    live.job?.generation==expected.job?.generation && live.job?.output==expected.job?.output &&
                    live.output==expected.output && live.upload==expected.upload){"Translation changed. Check its current state and try again."}
            }
            if(closed.get())throw InterruptedException()
            if(operation!=null){operation(live);read()} else live
        }){result->
            result.onSuccess{value->
                if(value!=shown){
                    shown=value
                    render(value)
                }
                if(after!=null)runCatching{after(value)}.onFailure{
                    Toast.makeText(activity,it.message?:"Could not open this edition.",Toast.LENGTH_LONG).show()
                }
            }.onFailure{
                shown=null
                body.removeAllViews()
                label(it.message?:"This copy is no longer available.")
                action("Refresh"){observe()}
            }
        }
    }

    private fun label(text:String,heading:Boolean=false){
        body.addView(Design.text(activity,text,if(heading)17f else 15f,
            if(heading)Design.white else Design.secondary,heading),Design.lp(activity,8,6))
    }
    private fun action(text:String,primary:Boolean=false,run:()->Unit){
        body.addView(Design.action(activity,text,primary){if(!turns.ownerBusy && active())run()},Design.lp(activity,4,4))
    }

    private fun readSelected(value:Display,label:String){
        action(label){
            // Reading this copy is independent of the translation job's
            // source location, lease, next part and any draft edition.
            submit(true,"Opening book…",work={
                val selected=NexusTranslationCopies.selected(app,uri)
                val book=target(selected)
                check(book==value.book){"The selected copy changed. Reopen this book."}
                // The worker may admit a sole copy for a legacy hash URI.
                // Hand that exact row to the Reader, never the old alias.
                // An already qualified pin/receipt keeps its access mode.
                val exact=if(uri.getQueryParameter("location")==null)
                    NexusLibraryProvider.uriForItem(app,selected) else uri
                book to exact
            }){result->
                if((activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED)==false)
                    return@submit
                result.mapCatching{(book,exact)->
                    check(NexusFileOpen.openNative(activity,exact,book.mime,book.title,-1L)){
                        "No native reader for this file."
                    }
                }.onFailure{Toast.makeText(activity,it.message?:"Reopen the selected book.",Toast.LENGTH_LONG).show()}
            }
        }
    }

    private fun render(value:Display){
        val job=value.job
        val state=job?.state
        body.removeAllViews()
        label(value.book.title,true)
        label(value.status)
        if(job!=null&&job.total>0&&state !in setOf("draft_verified","cancelled")){
            body.addView(ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply{
                max=job.total;progress=job.next.coerceIn(0,max)
                contentDescription="${job.next} of ${job.total} parts"
                progressTintList=android.content.res.ColorStateList.valueOf(Design.primary)
            },Design.lp(activity,4,10))
        }
        value.output?.let{
            action("Read English edition",true){
                observe(value,after={live->
                    val ready=checkNotNull(live.output)
                    val exact=NexusLibraryProvider.uriForCollection(activity,ready.sha,ready.id,false)
                    check(NexusFileOpen.openNative(activity,exact,ready.mime,ready.title,-1L)){
                        "No native reader for this verified edition."
                    }
                })
            }
        }
        if(!value.derivative&&!NexusLibraryProvider.retainedPin(app,uri)&&
            (job==null||job.location==value.book.id||job.location==0L)){
            if(state=="paused"&&job!=null)action("Resume translation"){
                observe(value,{queue.retry(it.book.sha,it.book.id,checkNotNull(it.job))})
            }
            // Exceptional source-language corrections remain optional; the
            // indexed source detector, not this screen, starts normal work.
            if(state=="language_review")action("Correct source language"){
                AlertDialog.Builder(activity).setTitle("Source language")
                    .setItems(arrayOf("Japanese","Korean","Chinese")){_,index->
                        observe(value,{live->
                            queue.confirmLanguage(live.book.sha,listOf("ja","ko","zh")[index],live.book.id,live.job)
                            NexusBookIndex(app).retry(live.book.sha,live.book.id)
                        })
                    }.setNegativeButton("Cancel",null).show()
            }
        }
        // Historical accepted clean books stay readable; technical drafts
        // are never exposed by the ordinary reader/status route.
        if(value.derivative&&value.book.kind=="nexus-translation"&&
            (NexusComicEdition.supports(value.book.mime)||value.upload==null)){
            label("Private translation evidence. The verified English reading edition is published automatically.")
            return
        }
        readSelected(value,if(value.derivative)"Read this edition" else "Read original")
    }
}
