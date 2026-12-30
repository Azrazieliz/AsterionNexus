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
            "Independent English edition. Change language or terminology on the original.",null,
            upload=book.takeIf{NexusMediaEditionUpload.available(app,item)})
        val job=queue.cursorState(sha)
        val status=if(job==null)NexusBookIndex(app).status(sha) else queue.status(sha)
        // The exact published Registry origin, never another location with
        // identical bytes. Historic drafts remain available via linked review.
        val output=if(job?.state=="draft_verified" && job.output!=null && job.model!=null &&
            registry.translationSourceMatches(job.output,sha,job.model)){
            val receipt=queue.issued(sha,job.model,job.output)
            val saved=if(receipt!=null)registry.findLocation(receipt.draft,job.output)
                else registry.findSourceIdentity("nexus-translation","device",sha+":"+job.model+":draft-v2")
            saved?.takeIf{it.sha256==job.output && (receipt==null || receipt.source==job.location)}
        }else null
        val missingWake=(job?.state=="queued" || job?.state=="running") &&
            !NexusBookWake.TRANSLATION.scheduled(app)
        val upload=output?.takeIf{job?.location==book.id && NexusMediaEditionUpload.available(app,it)}
        return Display(book,false,job,status,output?.let(::target),missingWake,upload?.let(::target))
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

    private fun stop(expected:Display,cancel:Boolean){
        val job=checkNotNull(expected.job)
        submit(true,if(cancel)"Cancelling…" else "Pausing…",work={
            val original=NexusTranslationCopies.selected(app,uri)
            check(target(original)==expected.book && !expected.derivative &&
                !NexusLibraryProvider.retainedPin(app,uri) && !registry.hasTranslationSource(original.sha256))
            if(closed.get() || Thread.currentThread().isInterrupted)throw InterruptedException()
            if(cancel)queue.cancel(original.sha256,original.locationId,original.mime,job)
            else queue.pause(original.sha256,original.locationId,job)
        }){result->
            if(result.getOrDefault(false).not())Toast.makeText(activity,
                "The translation changed. Check its current status.",Toast.LENGTH_LONG).show()
            observe()
        }
    }

    private fun cancelAction(value:Display){
        action("Cancel translation"){
            AlertDialog.Builder(activity).setTitle("Cancel this translation?")
                .setMessage(value.book.title+"\n\nThis ends the job and its automatic retries. "+
                    "The original, earlier editions and saved parts stay intact. "+
                    "Starting another translation requires a new language choice.")
                .setNegativeButton("Keep job",null)
                .setPositiveButton("Cancel translation"){_,_->stop(value,true)}.show()
        }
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
        val sha=value.book.sha
        val state=job?.state
        body.removeAllViews()
        label(value.book.title,true)
        if(NexusLibraryProvider.retainedPin(app,uri)){
            label("Book processing uses the registered original.")
            readSelected(value,"Read")
            action("Use the registered original",true){
                observe(value,after={live->
                    dialog.dismiss()
                    NexusTranslationBrowser.open(activity,live.book.sha,live.book.id)
                })
            }
            return
        }
        if(job!=null && job.location>0 && job.location!=value.book.id){
            label("This book has another Library copy. Its translation is tied to that original.")
            readSelected(value,"Read this copy")
            action("Open the translation’s original",true){
                observe(value,after={
                    dialog.dismiss()
                    NexusTranslationBrowser.open(activity,sha,job.location)
                })
            }
            return
        }
        if(job!=null && job.location==0L && state!="draft_verified"){
            label("Earlier job · translation controls apply to copy #"+value.book.id+
                if(value.book.kind=="cloud-verified")" from TeraBox." else " from Library.")
        }
        label(value.status)
        if(job!=null && job.total>0 && state!="draft_verified" && state!="cancelled"){
            body.addView(ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply{
                max=job.total
                progress=job.next.coerceIn(0,max)
                contentDescription="${job.next} of ${job.total} parts"
                progressTintList=android.content.res.ColorStateList.valueOf(Design.primary)
            },Design.lp(activity,4,10))
        }
        val comic=NexusComicEdition.supports(value.book.mime)
        if(value.output!=null){
            action(if(comic)"Read lettered draft" else "Read English edition",true){
                observe(value,after={live->
                    val draft=checkNotNull(live.output)
                    val exact=NexusLibraryProvider.uriForCollection(activity,draft.sha,draft.id,false)
                    check(NexusFileOpen.openNative(activity,exact,draft.mime,draft.title,-1L)){
                        "No native reader for this edition."
                    }
                })
            }
        }else if(state=="draft_verified")label("Direct edition link unavailable. Check linked editions or restore the saved copy.")
        if(value.upload!=null){
            action("Upload accepted edition to TeraBox"){
                observe(value,after={live->
                    val edition=checkNotNull(live.upload)
                    val exact=NexusLibraryProvider.uriForCollection(activity,edition.sha,edition.id,false)
                    NexusPhoneUploadActions.offerEdition(activity,exact)
                })
            }
            if(value.upload.kind==NexusComicRelease.KIND)
                label("This copy includes the visible English pages only, not the private review file.")
            else if(value.upload.mime!="text/plain")
                label("This sends the complete book file, including its original resources, notes and document metadata.")
        }
        if(comic && (value.output!=null || value.derivative)){
            if(value.book.kind!=NexusComicRelease.KIND)
                label("Review files stay private. After accepting the lettering, prepare an image-only CBZ from the page review.")
            else if(value.upload==null){
                label("This is an earlier or unavailable image-only copy. Open the original to review the current lettering.")
                return
            }
            action("Review lettering"){
                observe(value,after={live->
                    val draft=live.output
                    val source=if(draft==null)uri else NexusLibraryProvider.uriForCollection(activity,draft.sha,draft.id,false)
                    if(draft==null)NexusComicReviewDialog.show(activity,source,0)
                    else NexusComicReviewDialog.showPair(activity,source,0,live.book.id)
                })
            }
        }else if(!comic && (value.derivative||job!=null) && NexusTranslationQueue.supportsEdition(value.book.mime)){
            action(if(state=="wording_review")"Supply missing English wording" else "Review translated passages",
                state=="wording_review"){
                observe(value,after={NexusProseReviewDialog(activity,uri).show()})
            }
        }
        if(!value.derivative){
            if(state=="queued" || state=="running"){
                if(value.missingWake){
                    label("Android hasn’t confirmed a background job. Resume the queue from the last saved part.")
                    action("Restore queued translations",true){
                        observe(value,{check(NexusBookWake.TRANSLATION.request(app)){
                            "Android could not schedule the queue. Check background restrictions and try again."
                        }})
                    }
                }
                action("Pause translation"){stop(value,false)}
            }else{
                if(job!=null && NexusTranslationQueue.canRetry(job) && NexusTranslationQueue.supportsEdition(value.book.mime)&&
                    (job.language!="zh"||NexusMarianEngine.chineseModelAvailable(app)))
                    action(if(state=="paused")"Resume translation" else "Retry translation",true){
                        observe(value,{queue.retry(sha,it.book.id,checkNotNull(it.job))})
                    }
                val start=job==null || state=="language_review" || state=="cancelled"
                if(start)label("Choose the source language to start now. "+NexusReaderBooks.editionNotice(comic))
                action(when{
                    state=="cancelled"->"Start a new translation"
                    start->"Translate / choose language"
                    else->"Confirm source language"
                },start){
                    AlertDialog.Builder(activity).setTitle("Source language")
                        .setItems(arrayOf("Japanese → English draft","Korean → English draft",if(NexusMarianEngine.chineseModelAvailable(app))"Chinese → English draft" else "Chinese → English (translation resources unavailable)")){_,index->
                            val language=listOf("ja","ko","zh")[index]
                            observe(value,{
                                queue.confirmLanguage(sha,language,it.book.id,it.job)
                                if(language=="zh")NexusBookIndex(app).retry(sha,it.book.id)
                            })
                        }.setNegativeButton("Cancel",null).show()
                }
            }
            if(job!=null && NexusTranslationQueue.canCancel(job))cancelAction(value)
            action("Start / refresh private book index"){
                var notice=""
                observe(value,{notice=NexusBookIndex(app).retry(sha,it.book.id)},{
                    Toast.makeText(activity,notice,Toast.LENGTH_LONG).show()
                })
            }
        }
        readSelected(value,if(value.derivative)"Read this edition" else "Read original")
    }
}
