package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean

/**
 * All formerly legacy-only Pixiv commands in the Asterion home Pixiv panel.
 * This is a UI adapter to the SAME native Pixiv API, database and foreground
 * sync service; it does not create a second sync/download engine.
 */
internal object PixivUnifiedFeatures {
    private val ui=NocturneDesign
    private val importing=AtomicBoolean(false)
    private val stopImport=AtomicBoolean(false)
    private data class ImportNotice(val owner:String,val message:String,val resumable:Boolean=false,
                                    val problem:PixivAccountIssue?=null)
    @Volatile private var importStatus:ImportNotice?=null
    private val feedLoading=AtomicBoolean(false)
    // Only UI status lives here. The existing account-keyed preview cache
    // is the single source, including when a successful refresh is empty.
    private data class FeedAttempt(val owner:String,val failed:Boolean=false)
    private var feedAttempt:FeedAttempt?=null
    private val artistPreviews=java.util.concurrent.ThreadPoolExecutor(2,2,0L,
        java.util.concurrent.TimeUnit.MILLISECONDS,java.util.concurrent.ArrayBlockingQueue<Runnable>(24),
        { task->Thread(task,"nexus-pixiv-preview").apply{isDaemon=true} },
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy())

    private fun notice(a:Activity,message:String){
        if(!a.isFinishing && !a.isDestroyed)
            Toast.makeText(a,message,Toast.LENGTH_LONG).show()
    }
    private fun action(a:Activity,p:LinearLayout,title:String,primary:Boolean=false,
                       callback:()->Unit){
        p.addView(ui.action(a,title,primary,callback),ui.lp(a,8))
    }
    private fun pair(a:Activity,p:LinearLayout,left:String,right:String,
                     first:()->Unit,second:()->Unit){
        val row=ui.row(a)
        row.addView(ui.action(a,left,false,first),LinearLayout.LayoutParams(0,-2,1f))
        row.addView(ui.action(a,right,false,second),
            LinearLayout.LayoutParams(0,-2,1f).apply{leftMargin=ui.px(a,8)})
        p.addView(row,ui.lp(a,7))
    }

    private fun service(a:Activity,mode:SyncMode,
                        artist:String?=null,artwork:String?=null,feedOnly:Boolean=false,expectedOwner:String?=SessionStore.verifiedAccount(a)){
        if(!AppPower.enabled(a)){
            notice(a,"Resume Asterion in Settings before starting Pixiv downloads")
            return
        }
        if(mode!=SyncMode.CLOUD && !SessionStore.isLoggedIn(a)){
            notice(a,"Connect your Pixiv account first")
            return
        }
        val state=SyncControl.snapshot()
        if(state.running && mode!=SyncMode.BACKFILL){
            notice(a,if(mode==SyncMode.LIVE)
                "Pixiv is busy; new artwork can be checked after this run"
                else "Pixiv is already running; finish or stop the current job first")
            return
        }
        // The EXISTING Kuroha service already durably queues a manual
        // BACKFILL while another sync runs. Do not block it in this unified
        // UI: that was why legacy backfill worked but regular artist actions
        // silently rejected the same valid request.
        val req=Intent(a,SyncForegroundService::class.java)
            .setAction(SyncForegroundService.ACTION_START)
            .putExtra(SyncForegroundService.EXTRA_MODE,mode.name)
            .putExtra(SyncForegroundService.EXTRA_SELECTED_ONLY,artist==null)
            .putExtra(SyncForegroundService.EXTRA_FEED_ONLY,feedOnly)
        if(artist!=null)req.putExtra(SyncForegroundService.EXTRA_TARGET_ARTIST_ID,artist)
        if(artwork!=null)req.putExtra(SyncForegroundService.EXTRA_TARGET_ARTWORK_ID,artwork)
        runCatching{PixivForegroundAdmission.launch(a,req,expectedOwner)}
            .onSuccess{notice(a,if(state.running && mode==SyncMode.BACKFILL)
                "Pixiv history request queued after the active run"
                else "Pixiv "+mode.name.lowercase()+" request sent")}
            .onFailure{notice(a,"Pixiv could not start: "+it.message)}
    }

    /** Never bury cancellation under settings. This strip exists only while
     * an actual run is active, and only on the originating attached account. */
    fun runControls(a:Activity,p:LinearLayout,owner:String,refresh:()->Unit){
        val initialScope=NduSettings.currentAccountScope(a)
        val initiallyPowered=AppPower.enabled(a)
        val state=ui.text(a,"",13f,ui.secondary).apply{visibility=View.GONE}
        p.addView(state,ui.lp(a,7))
        val runActions=ui.row(a).apply{visibility=View.GONE}
        var displayed:Pair<Long,SyncControl.Snapshot>?=null
        fun send(action:String,lease:Long){
            if(!p.isAttachedToWindow||a.isDestroyed||a.isFinishing)return
            if(SessionStore.verifiedAccount(a)!=owner){refresh();return}
            val active=SyncControl.activeFor(owner)
            if(active==null||active.first!=lease||active.second.stopping){refresh();return}
            try{
                a.startService(Intent(a,SyncForegroundService::class.java).setAction(action)
                    .putExtra(SyncForegroundService.EXTRA_VISIBLE_LEASE,lease)
                    .putExtra(SyncForegroundService.EXTRA_PIXIV_ACCOUNT,owner))
            }catch(_:RuntimeException){notice(a,"Sync controls unavailable. Reopen Pixiv to check the run.")}
        }
        val pause=ui.action(a,"Pause sync",false){
            displayed?.let{(lease,visible)->
                send(if(visible.paused)SyncForegroundService.ACTION_RESUME else SyncForegroundService.ACTION_PAUSE,lease)
            }
        }
        val stop=ui.action(a,"Stop sync",false){
            displayed?.first?.let{lease->
                if(p.isAttachedToWindow&&!a.isFinishing&&!a.isDestroyed)
                    AlertDialog.Builder(a).setTitle("Stop Pixiv sync?")
                        .setMessage("Stop this run and cancel queued backfills for this account. Already saved artwork stays in your Library.")
                        .setPositiveButton("Stop"){_,_->send(SyncForegroundService.ACTION_STOP,lease)}
                        .setNegativeButton("Keep running",null).show()
            }
        }
        runActions.addView(pause,LinearLayout.LayoutParams(0,-2,1f))
        runActions.addView(stop,LinearLayout.LayoutParams(0,-2,1f).apply{
            leftMargin=ui.px(a,8)
        })
        p.addView(runActions,ui.lp(a,7))
        // The status view is inserted before this listener is installed;
        // onViewAttached can already have fired. Arm once after layout and
        // invalidate pending timers when the user leaves the page.
        val statusGeneration=java.util.concurrent.atomic.AtomicLong()
        fun status(token:Long){
            if(token!=statusGeneration.get() || a.isDestroyed ||
                a.isFinishing || !state.isAttachedToWindow)return
            if(SessionStore.verifiedAccount(a)!=owner||NduSettings.currentAccountScope(a)!=initialScope||
                AppPower.enabled(a)!=initiallyPowered){
                refresh();return
            }
            val previous=displayed?.first
            displayed=SyncControl.activeFor(owner)
            val current=displayed?.second
            if(previous!=null&&previous!=displayed?.first){
                // Re-read the completed summary and any saved-copy labels
                // once, not on every status update while work is running.
                refresh()
            }
            if(current==null){
                state.visibility=View.GONE;runActions.visibility=View.GONE
                state.postDelayed({status(token)},1200L)
                return
            }
            state.visibility=if(current.running||current.stopping)View.VISIBLE else View.GONE
            runActions.visibility=if(current.running&&!current.stopping)View.VISIBLE else View.GONE
            state.text=when {
                current.stopping->"Pixiv · stopping safely"
                current.paused->"Pixiv · paused · "+current.message
                current.running->"Pixiv · "+current.message
                else->"Pixiv · idle · "+SessionStore.lastSyncSummary(a)
            }
            pause.text=if(current.paused)"Resume sync" else "Pause sync"
            pause.isEnabled=current.running && !current.stopping
            stop.isEnabled=current.running && !current.stopping
            state.postDelayed({status(token)},900L)
        }
        fun armStatus(){
            val token=statusGeneration.incrementAndGet()
            state.post{status(token)}
        }
        state.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(view:View){armStatus()}
            override fun onViewDetachedFromWindow(view:View){
                statusGeneration.incrementAndGet()
            }
        })
        state.post{
            if(statusGeneration.get()==0L && state.isAttachedToWindow)
                armStatus()
        }

    }

    fun controls(a:Activity,p:LinearLayout,refresh:()->Unit,owner:String,following:Boolean){
        val feedSwitch=android.widget.Switch(a).apply{
            text="Archive new artwork from Pixiv Following"
            minimumHeight=ui.px(a,48)
            textSize=14f
            setTextColor(ui.white)
            isChecked=following
            setOnCheckedChangeListener{_,on->
                if(!isAttachedToWindow||SessionStore.verifiedAccount(a)!=owner){refresh();return@setOnCheckedChangeListener}
                AsterionAccountPanels.pixivWrite(a,p,refresh){ctx->
                    SessionStore.setFollowingFeedEnabled(ctx,on,owner)
                    Scheduler.ensure(ctx)
                }
            }
        }
        p.addView(feedSwitch,ui.lp(a,7))
        action(a,p,"Excluded Pixiv tags",false){editExcludedTags(a)}
    }

    /** Keep import accessible independently of the collapsed sync settings.
     * Attached views observe real committed counts, not a blocking toast. */
    fun importControl(a:Activity,p:LinearLayout,expectedOwner:String?=SessionStore.verifiedAccount(a),refresh:()->Unit){
        val owner=expectedOwner?:return
        val state=ui.text(a,"",12f,ui.secondary).apply{visibility=View.GONE}
        var recovered:ImportNotice?=null
        val button=ui.action(a,"Import followed artists",false){
            if(SessionStore.verifiedAccount(a)!=owner)refresh()
            else if(importing.get()){
                if(importStatus?.owner==owner)stopImport.set(true)
            }else importFollows(a,owner){if(p.isAttachedToWindow)refresh()}
        }
        p.addView(button,ui.lp(a,5))
        p.addView(state,ui.lp(a,3))
        val route=ui.action(a,"Check Pixiv network route",false){
            if(!importing.get()&&SessionStore.verifiedAccount(a)==owner&&p.isAttachedToWindow&&
                !a.isFinishing&&!a.isDestroyed)com.asterion.nexus.NexusNetworkRouteDialog.show(a,PixivApi.BASE)
        }.apply{visibility=View.GONE}
        p.addView(route,ui.lp(a,4))
        AsterionAccountPanels.readWhileAttached(state,{
            AppDb(a.applicationContext,owner).use{it.latestFollowImport(owner)}
        }){result->
            if(SessionStore.verifiedAccount(a)==owner){
                recovered=result.getOrNull()?.let{run->
                    val prefix=when(run.state){
                        "active"->"Interrupted · "
                        "changed"->"Following list changed · "
                        "unconfirmed"->"Count unavailable · "
                        else->""
                    }
                    val guidance=run.problem?.let{"Import incomplete · "+it.guidance+" · "}?:prefix
                    ImportNotice(owner,guidance+PixivFollowImport.progress(run),run.state=="active",run.problem)
                }
            }
        }
        val tick=object:Runnable{
            override fun run(){
                if(!state.isAttachedToWindow||a.isFinishing||a.isDestroyed)return
                if(SessionStore.verifiedAccount(a)!=owner){
                    state.visibility=View.GONE;route.visibility=View.GONE;button.isEnabled=false;return
                }
                val live=importStatus?.takeIf{it.owner==owner}
                val active=importing.get()
                val report=live?:recovered
                button.isEnabled=!active||live!=null
                button.text=when{
                    active&&live!=null->if(stopImport.get())"Stopping import…" else "Stop import"
                    active->"Finishing previous import…"
                    report?.resumable==true->"Resume followed artists"
                    else->"Import followed artists"
                }
                state.text=report?.message.orEmpty()
                state.visibility=if(report==null)View.GONE else View.VISIBLE
                route.visibility=if(!active&&report?.problem?.needsRoute==true)View.VISIBLE else View.GONE
                state.postDelayed(this,450L)
            }
        }
        state.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(view:View){state.post(tick)}
            override fun onViewDetachedFromWindow(view:View){state.removeCallbacks(tick)}
        })
        if(state.isAttachedToWindow)state.post(tick)
    }

    private fun editExcludedTags(a:Activity){
        val input=EditText(a).apply{
            setText(SessionStore.excludedTagsText(a))
            textSize=15f
            minLines=5
            setSingleLine(false)
            setTextColor(ui.white)
            setHintTextColor(ui.secondary)
            hint="One excluded tag per line"
        }
        AlertDialog.Builder(a).setTitle("Excluded Pixiv artwork tags")
            .setMessage("Original and translated tag matches are excluded. Existing files are not deleted.")
            .setView(input)
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Save"){_,_->
                SessionStore.setExcludedTagsText(a,input.text.toString())
                notice(a,"Pixiv exclusions saved")
            }.show()
    }

    private fun importFollows(a:Activity,owner:String,refresh:()->Unit){
        if(SessionStore.verifiedAccount(a)!=owner){notice(a,"Reconnect this Pixiv account first");return}
        if(importing.get())return
        AlertDialog.Builder(a).setTitle("Import followed Pixiv artists?")
            .setMessage("Import or resume your actual followed accounts. Existing records, settings and artwork are retained. New follows are saved without enabling downloads.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Import"){_,_->
                if(SessionStore.verifiedAccount(a)!=owner){refresh();return@setPositiveButton}
                if(!importing.compareAndSet(false,true))return@setPositiveButton
                stopImport.set(false)
                importStatus=ImportNotice(owner,"Reading your Pixiv Following list")
                val app=a.applicationContext
                kotlin.concurrent.thread(name="asterion-pixiv-follow-import"){
                    var latest:AppDb.FollowRun?=null
                    var rechecking=false
                    val result=runCatching{
                        val cookie=SessionStore.verifiedCookie(app)
                            ?:throw PixivAccountRequestException(PixivAccountIssue.ACCOUNT)
                        val api=PixivApi(app,owner)
                        AppDb(app,owner).use{db->
                            PixivFollowImport.run(api,db,{
                                if(SessionStore.verifiedCookie(app)!=cookie)
                                    throw PixivAccountRequestException(PixivAccountIssue.ACCOUNT)
                                if(stopImport.get()||Thread.currentThread().isInterrupted)
                                    throw java.io.InterruptedIOException("Follow import stopped")
                            }){run->
                                if(latest!=null&&latest?.id!=run.id)rechecking=true
                                latest=run
                                val prefix=if(rechecking)"Rechecking changed list · " else ""
                                importStatus=ImportNotice(owner,prefix+PixivFollowImport.progress(run))
                            }
                        }
                    }
                    val receipt=latest?.let{PixivFollowImport.progress(it)}
                    val failure=result.exceptionOrNull()
                    val stopped=stopImport.get()||failure?.let(PixivAccountPolicy::cancelled)==true
                    val problem=failure?.takeUnless{stopped}?.let(PixivAccountPolicy::issue)
                    val message=when{
                        result.getOrNull()?.state=="complete"->"Import complete"
                        result.getOrNull()?.state=="changed"->"List still changing · observations retained; retry when stable"
                        result.isSuccess->"Observed list retained · count unavailable"
                        stopped->"Import stopped"
                        else->"Import incomplete · "+(problem?:PixivAccountIssue.RESPONSE).guidance
                    }+(receipt?.let{" · "+it}?:"")
                    importStatus=ImportNotice(owner,message,latest?.state=="active",problem)
                    importing.set(false)
                    a.runOnUiThread{
                        AsterionAccountPanels.pixivChanged()
                        if(a.isFinishing||a.isDestroyed||SessionStore.verifiedAccount(a)!=owner)return@runOnUiThread
                        notice(a,message)
                        refresh()
                    }
                }
            }.show()
    }

    /** The artist page must show artworks before any download/backfill is
     * started. Only visible cards with missing previews initiate a request. */
    fun artworkStrip(a:Activity,p:LinearLayout,artist:ArtistRecord){
        if(!ui.showPreviews(a)){
            p.addView(ui.text(a,"Previews hidden",12f,ui.secondary),ui.lp(a,4))
            return
        }
        val strip=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
        val scroller=android.widget.HorizontalScrollView(a).apply{
            isHorizontalScrollBarEnabled=false
            addView(strip)
        }
        val state=ui.text(a,"",12f,ui.secondary).apply{visibility=View.GONE}
        fun status(message:String){
            state.text=message
            state.visibility=if(message.isEmpty())View.GONE else View.VISIBLE
        }
        p.addView(scroller,ui.lp(a,4))
        p.addView(state,ui.lp(a,2))
        fun display(items:List<PixivApi.ArtworkPreview>){
            strip.removeAllViews()
            if(!ui.showPreviews(a)){status("Previews hidden");return}
            for(art in items.filter{!it.thumbnailUrl.isNullOrBlank()}.take(5)){
                val image=ImageView(a).apply{
                    scaleType=ImageView.ScaleType.FIT_CENTER
                    adjustViewBounds=true
                    minimumWidth=ui.px(a,48);maxWidth=ui.px(a,184)
                    contentDescription=art.title.ifBlank{"Artwork "+art.id}
                    setOnClickListener{showArtwork(a,art,artist.pixivAccount)}
                }
                val width=ui.px(a,112);val height=ui.px(a,96)
                strip.addView(image,LinearLayout.LayoutParams(width,height).apply{rightMargin=ui.px(a,4)})
                PixivPreviewViewport.bind(image,
                    allowed={ui.showPreviews(a)&&SessionStore.verifiedAccount(a)==artist.pixivAccount}){
                    RemoteImageLoader.load(a,image,art.thumbnailUrl,"https://www.pixiv.net/artworks/"+art.id,
                        requestedPx=width){outcome->
                        if(outcome==RemotePreviewState.UNAVAILABLE&&image.isAttachedToWindow&&ui.showPreviews(a))
                            status("Artwork preview unavailable")
                    }
                }
            }
            scroller.visibility=if(strip.childCount>0)View.VISIBLE else View.GONE
        }
        val cached=ArtworkPreviewCodec.decode(artist.previewJson).filter{it.userId==artist.userId}
        display(cached)
        if(!ArtworkPreviewCodec.needsThumbnailRecovery(cached))return
        if(!SessionStore.isLoggedIn(a)){
            if(strip.childCount==0)status("Connect Pixiv to view artist artwork")
            return
        }
        var task:java.util.concurrent.Future<*>?=null
        var attempted=false
        var generation=0
        fun requestIfVisible(){
            if(attempted||!p.isAttachedToWindow||!p.isShown||!p.hasWindowFocus()||p.windowVisibility!=View.VISIBLE||
                a.isDestroyed||a.isFinishing||!ui.showPreviews(a))return
            if(!p.getGlobalVisibleRect(android.graphics.Rect()))return
            attempted=true
            val token=++generation
            val app=a.applicationContext
            status("Loading artist artwork")
            task=try{artistPreviews.submit{
                val result=runCatching{
                    check(SessionStore.verifiedAccount(app)==artist.pixivAccount){"Pixiv account changed"}
                    val retained=AppDb(app,artist.pixivAccount).use{db->ArtworkPreviewCodec.decode(db.artist(artist.userId)?.previewJson)}
                        .filter{it.userId==artist.userId}
                    if(!ArtworkPreviewCodec.needsThumbnailRecovery(retained))return@runCatching retained to false
                    check(ui.showPreviews(app)){"Previews hidden"}
                    val cookie=SessionStore.cookie(app)
                    val found=PixivApi(app,artist.pixivAccount).userArtworkSnapshot(artist.userId,5,true)
                    check(SessionStore.cookie(app)==cookie){"Pixiv account changed"}
                    val actual=found.previews.filter{it.userId==artist.userId&&!it.thumbnailUrl.isNullOrBlank()}
                    if(actual.isNotEmpty()&&ui.showPreviews(app))AppDb(app,artist.pixivAccount).use{
                        it.updateArtistPresentation(artist.userId,previewJson=ArtworkPreviewCodec.encode(actual))
                    }
                    actual to found.ids.isEmpty()
                }
                p.post{
                    if(token!=generation||!p.isAttachedToWindow||!p.isShown||!p.hasWindowFocus()||p.windowVisibility!=View.VISIBLE||
                        a.isDestroyed||!p.getGlobalVisibleRect(android.graphics.Rect())||
                        SessionStore.verifiedAccount(app)!=artist.pixivAccount||!ui.showPreviews(app))return@post
                    task=null
                    result.onSuccess{(items,empty)->
                        if(items.isNotEmpty())display(items)
                        status(when{
                            items.isNotEmpty()->""
                            empty->"No accessible artworks"
                            else->"Artwork previews unavailable · tap to retry"
                        })
                    }.onFailure{status("Artwork previews unavailable · tap to retry")}
                }
            }}catch(_:java.util.concurrent.RejectedExecutionException){
                status("Artwork preview queue is busy · tap to retry")
                null
            }
        }
        fun reconcile(){
            if(p.isShown&&p.hasWindowFocus()&&p.windowVisibility==View.VISIBLE&&p.getGlobalVisibleRect(android.graphics.Rect()))requestIfVisible()
            else if(task!=null){
                generation++
                task?.cancel(true);task=null;artistPreviews.purge();attempted=false
                status("")
            }
        }
        val listener=android.view.ViewTreeObserver.OnScrollChangedListener{reconcile()}
        val layout=android.view.ViewTreeObserver.OnGlobalLayoutListener{reconcile()}
        val visible=android.view.ViewTreeObserver.OnWindowFocusChangeListener{reconcile()}
        var observer:android.view.ViewTreeObserver?=null
        fun attach(){
            if(observer==null)p.viewTreeObserver.takeIf{it.isAlive}?.let{
                observer=it
                it.addOnScrollChangedListener(listener)
                it.addOnGlobalLayoutListener(layout)
                it.addOnWindowFocusChangeListener(visible)
            }
            p.post{reconcile()}
        }
        p.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(view:View){attach()}
            override fun onViewDetachedFromWindow(view:View){
                generation++
                observer?.takeIf{it.isAlive}?.let{
                    it.removeOnScrollChangedListener(listener)
                    it.removeOnGlobalLayoutListener(layout)
                    it.removeOnWindowFocusChangeListener(visible)
                }
                observer=null
                task?.cancel(true);task=null;artistPreviews.purge();attempted=false
            }
        })
        state.setOnClickListener{if(task?.isDone!=false){attempted=false;requestIfVisible()}}
        if(p.isAttachedToWindow)attach()
    }

    private fun showArtwork(a:Activity,preview:PixivApi.ArtworkPreview,owner:String){
        if(a.isDestroyed||a.isFinishing)return
        if(SessionStore.verifiedAccount(a)!=owner){notice(a,"Pixiv account changed; refresh the panel");return}
        val body=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        val image=ImageView(a).apply{
            adjustViewBounds=true
            scaleType=ImageView.ScaleType.FIT_CENTER
            contentDescription=preview.title
        }
        body.addView(image,LinearLayout.LayoutParams(-1,(a.resources.displayMetrics.heightPixels*.55f).toInt()))
        val state=ui.text(a,"Loading artwork",12f,ui.secondary)
        body.addView(state,ui.lp(a,5))
        if(!ui.showPreviews(a)){
            image.visibility=View.GONE
            state.text="Previews hidden"
        }else RemoteImageLoader.load(a,image,preview.thumbnailUrl,
            "https://www.pixiv.net/artworks/"+preview.id,requestedPx=a.resources.displayMetrics.widthPixels,
            onState={status->
                state.text=when(status){
                    RemotePreviewState.READY->""
                    RemotePreviewState.LOADING->"Loading artwork"
                    RemotePreviewState.UNAVAILABLE->"Artwork preview unavailable"
                }
            })
        AlertDialog.Builder(a).setTitle(preview.title.ifBlank{"Artwork "+preview.id}).setView(body)
            .setPositiveButton("Download"){_,_->service(a,SyncMode.DIRECT,artist=preview.userId,artwork=preview.id,expectedOwner=owner)}
            .setNegativeButton("Close",null).show()
    }

    fun artistExtras(a:Activity,p:LinearLayout,artist:ArtistRecord,refresh:()->Unit){
        val status=artist.archiveStatus.uppercase(java.util.Locale.ROOT)
        val expected=if(artist.knownTotal<=0)"total not discovered"
            else artist.knownTotal.toString()+" expected"
        val summary=ui.text(a,"Reading archive status",12f,ui.secondary)
        p.addView(summary,ui.lp(a,5))
        // Exactly two sync choices, both using the native foreground
        // admission path. No second, contradictory set of commands.
        val controls=ui.row(a)
        controls.addView(ui.action(a,"Check new",false){
            AsterionAccountPanels.pixivSync(a,SyncMode.LIVE,artist.userId,artist.pixivAccount)
        },LinearLayout.LayoutParams(0,-2,1f))
        val backfill=ui.action(a,if(status=="RUNNING"&&SyncControl.snapshot().running)"Queue backfill"
            else if(status in setOf("PARTIAL","ERROR","FAILED"))"Retry failed" else "Backfill",false){
            AsterionAccountPanels.pixivSync(a,SyncMode.BACKFILL,artist.userId,artist.pixivAccount)
        }
        controls.addView(backfill,LinearLayout.LayoutParams(0,-2,1f).apply{leftMargin=ui.px(a,6)})
        p.addView(controls,ui.lp(a,6))
        AsterionAccountPanels.readWhileAttached(summary,{
            check(SessionStore.verifiedAccount(a)==artist.pixivAccount){"Pixiv account changed"}
            AppDb(a.applicationContext,artist.pixivAccount).use{it.artistProgress(artist.userId,artist.knownTotal)}
        }){result->
            if(!a.isFinishing&&!a.isDestroyed&&SessionStore.verifiedAccount(a)==artist.pixivAccount){
                result.onSuccess{record->
                    summary.text="Archive: "+artist.archiveStatus+" · "+
                        record.done+" saved · "+expected+" · "+
                        record.pending+" pending · "+record.partial+" partial"+
                        (if(artist.liveCursor.isNullOrBlank())" · Live baseline pending" else " · Live ready")
                    if(record.partial>0&&status!="RUNNING")backfill.text="Retry failed"
                }.onFailure{summary.text="Archive counts unavailable · "+artist.archiveStatus}
            }
        }
        fun viewArtwork(){
            val progress=android.app.ProgressDialog(a).apply{
                setMessage("Reading artist artwork")
                setCancelable(true)
                show()
            }
            val app=a.applicationContext
            val job=try{artistPreviews.submit{
                val result=runCatching{
                    check(SessionStore.verifiedAccount(app)==artist.pixivAccount){"Pixiv account changed"}
                    PixivApi(app,artist.pixivAccount).userArtworkSnapshot(artist.userId,24,true).previews
                }
                a.runOnUiThread{
                    if(!progress.isShowing||a.isDestroyed||a.isFinishing)return@runOnUiThread
                    progress.dismiss()
                    if(!p.isAttachedToWindow||SessionStore.verifiedAccount(app)!=artist.pixivAccount)return@runOnUiThread
                    result.onSuccess{items->
                        if(items.isEmpty()){notice(a,"No accessible artwork");return@onSuccess}
                        val list=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
                        for(art in items){
                            list.addView(ui.action(a,art.title.ifBlank{"Artwork "+art.id},false){showArtwork(a,art,artist.pixivAccount)},ui.lp(a,4))
                        }
                        AlertDialog.Builder(a).setTitle(artist.label?:artist.userId)
                            .setView(android.widget.ScrollView(a).apply{addView(list)})
                            .setNegativeButton("Close",null).show()
                    }.onFailure{notice(a,it.message?:"Artwork unavailable")}
                }
            }}catch(_:java.util.concurrent.RejectedExecutionException){
                progress.dismiss()
                notice(a,"Artwork previews are busy. Try again after the visible works finish.")
                return
            }
            val listener=object:View.OnAttachStateChangeListener{
                override fun onViewAttachedToWindow(view:View){}
                override fun onViewDetachedFromWindow(view:View){
                    job.cancel(true)
                    if(progress.isShowing)progress.dismiss()
                    view.removeOnAttachStateChangeListener(this)
                }
            }
            p.addOnAttachStateChangeListener(listener)
            progress.setOnDismissListener{p.removeOnAttachStateChangeListener(listener)}
            progress.setOnCancelListener{job.cancel(true)}
        }
        fun removeArtist(){
            AlertDialog.Builder(a).setTitle("Remove followed Pixiv artist?")
                .setMessage("Only the artist subscription is removed. Existing images, bookmarks and download history are retained.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Remove"){_,_->
                    if(!p.isAttachedToWindow||SessionStore.verifiedAccount(a)!=artist.pixivAccount)return@setPositiveButton
                    AsterionAccountPanels.pixivWrite(a,p,refresh){ctx->
                        AppDb(ctx,artist.pixivAccount).use{it.removeArtist(artist.userId)}
                    }
                }.show()
        }
        val more=ui.action(a,"⋯",false){}
        more.contentDescription="More actions for artist "+artist.userId
        more.setOnClickListener{
            if(!p.isAttachedToWindow||a.isFinishing||a.isDestroyed)return@setOnClickListener
            if(SessionStore.verifiedAccount(a)!=artist.pixivAccount){refresh();return@setOnClickListener}
            val menu=android.widget.PopupMenu(a,more)
            menu.menu.add("View artwork").setOnMenuItemClickListener{viewArtwork();true}
            menu.menu.add("Remove artist").setOnMenuItemClickListener{removeArtist();true}
            menu.show()
        }
        controls.addView(more,LinearLayout.LayoutParams(ui.px(a,48),-2).apply{leftMargin=ui.px(a,4)})
    }

    fun feed(a:Activity,p:LinearLayout,account:String,refresh:()->Unit){
        if(SessionStore.verifiedAccount(a)!=account){
            action(a,p,"Account changed · Refresh artists"){refresh()}
            return
        }
        p.addView(ui.text(a,"Pixiv · Latest from Following",19f,ui.white,true),ui.lp(a,16))
        val opts=ui.row(a)
        val powered=AppPower.enabled(a)
        val load=ui.action(a,"Refresh Following",false){}
        fun updateButton(){
            load.text=when{
                !powered->"Downloads paused · resume Nexus first"
                feedLoading.get()->"Checking Following…"
                else->"Refresh Following"
            }
            load.isEnabled=powered&&!feedLoading.get()
        }
        fun request(){
            if(!p.isAttachedToWindow||!p.isShown||a.isFinishing||a.isDestroyed)return
            if(SessionStore.verifiedAccount(a)!=account||!AppPower.enabled(a)){refresh();return}
            refreshFeed(a,account)
            updateButton()
        }
        load.setOnClickListener{request()}
        updateButton()
        opts.addView(load,LinearLayout.LayoutParams(-1,-2))
        p.addView(opts,ui.lp(a,6))
        val allowPosters=ui.showPreviews(a)
        if(!allowPosters)p.addView(ui.text(a,"Previews hidden",12f,ui.secondary),ui.lp(a,5))
        val attempted=feedAttempt?.takeIf{it.owner==account}
        val previews=ArtworkPreviewCodec.decode(SessionStore.followingPreviewJson(a,account))
            .distinctBy{it.id}.take(40)
        if(attempted?.failed==true)p.addView(ui.text(a,
            if(previews.isEmpty())"Following unavailable. Check your connection or reconnect Pixiv."
            else "Refresh failed · showing saved previews",12f,ui.secondary),ui.lp(a,5))
        if(previews.isEmpty()){
            if(attempted?.failed!=true)p.addView(ui.text(a,when{
                feedLoading.get()->"Loading followed artwork"
                attempted!=null->"No recent artworks returned"
                else->"No followed artwork loaded"
            },12f,ui.secondary),ui.lp(a,5))
            if(powered&&allowPosters&&attempted==null&&!feedLoading.get()){
                p.post{if(ui.showPreviews(a)&&feedAttempt?.owner!=account&&!feedLoading.get()){
                    request()
                }}
            }
            return
        }
        val prefs=a.getSharedPreferences("asterion_pixiv_unified",0)
        val limit=prefs.getInt("feed_visible",10).coerceIn(10,40)
        val shown=previews.take(limit)
        val savedLabels=linkedMapOf<String,TextView>()
        for(preview in shown){
            val card=ui.card(a,8)
            if(allowPosters){
                val image=ImageView(a).apply{
                    scaleType=ImageView.ScaleType.FIT_CENTER
                    contentDescription=preview.title.ifBlank{"Artwork "+preview.id}
                    setOnClickListener{showArtwork(a,preview,account)}
                }
                val status=ui.text(a,"Loading preview",12f,ui.secondary)
                card.addView(image,LinearLayout.LayoutParams(-1,ui.px(a,220)))
                card.addView(status,ui.lp(a,3))
                PixivPreviewViewport.bind(image,
                    allowed={ui.showPreviews(a)&&SessionStore.verifiedAccount(a).orEmpty()==account}){
                    RemoteImageLoader.load(a,image,preview.thumbnailUrl,
                        "https://www.pixiv.net/artworks/"+preview.id,requestedPx=ui.px(a,220)){state->
                        status.visibility=if(state==RemotePreviewState.READY)View.GONE else View.VISIBLE
                        status.text=if(state==RemotePreviewState.UNAVAILABLE)"Preview unavailable" else "Loading preview"
                    }
                }
            }
            card.addView(ui.text(a,preview.title.ifBlank{"Artwork "+preview.id},13f,ui.white,true),ui.lp(a,4))
            val savedLabel=ui.text(a,"Checking saved copy",11f,ui.secondary)
            savedLabels[preview.id]=savedLabel
            val controls=ui.row(a)
            controls.addView(savedLabel,LinearLayout.LayoutParams(0,-2,1f))
            controls.addView(ui.action(a,"Download",false){
                service(a,SyncMode.DIRECT,artist=preview.userId,artwork=preview.id,expectedOwner=account)
            },LinearLayout.LayoutParams(-2,-2))
            card.addView(controls,ui.lp(a,4))
            ui.appendTwoColumn(p,card)
        }
        val app=a.applicationContext
        val scope=NduSettings.currentAccountScope(app)
        if(scope.isBlank())savedLabels.values.forEach{it.text="Connect TeraBox to check"}
        else AsterionAccountPanels.readWhileAttached(p,{
            AppDb(app,account).use{db->
                shown.associate{preview->
                    if(Thread.currentThread().isInterrupted)throw InterruptedException()
                    check(SessionStore.verifiedAccount(app)==account&&NduSettings.currentAccountScope(app)==scope)
                    preview.id to FileStore.workPublicationVerified(app,db,preview.id,scope)
                }
            }
        }){result->
            if(!a.isFinishing&&!a.isDestroyed&&SessionStore.verifiedAccount(app)==account){
                val sameScope=NduSettings.currentAccountScope(app)==scope
                for((id,label) in savedLabels)label.text=when{
                    !sameScope->"TeraBox changed · refresh"
                    result.isFailure->"Saved copy unavailable"
                    result.getOrNull()?.get(id)==true->"Saved to TeraBox"
                    else->"No verified copy"
                }
            }
        }
        if(previews.size>limit)action(a,p,"SHOW MORE FOLLOWING ARTWORK",false){
            prefs.edit().putInt("feed_visible",(limit+10).coerceAtMost(40)).apply()
            refresh()
        }
    }

    private fun refreshFeed(a:Activity,account:String){
        val app=a.applicationContext
        val cookie=SessionStore.verifiedCookie(app)?:return
        if(SessionStore.accountFromCookie(cookie)!=account||!AppPower.enabled(app))return
        if(!feedLoading.compareAndSet(false,true))return
        feedAttempt=FeedAttempt(account)
        kotlin.concurrent.thread(name="asterion-pixiv-feed-load"){
            val result=runCatching{
                val api=PixivApi(app,account)
                val seen=linkedMapOf<String,PixivApi.ArtworkPreview>()
                for(page in 1..3){
                    check(AppPower.enabled(app)&&SessionStore.verifiedCookie(app)==cookie)
                    val feed=api.followingFeedPage(page)
                    for(preview in feed.items){
                        seen.putIfAbsent(preview.id,preview)
                        if(seen.size>=40)break
                    }
                    if(seen.size>=40||feed.isLastPage||feed.items.isEmpty())break
                }
                val encoded=ArtworkPreviewCodec.encode(seen.values.take(40))
                check(AppPower.enabled(app)&&SessionStore.verifiedCookie(app)==cookie)
                SessionStore.setFollowingPreviewJson(app,encoded,account)
            }
            a.runOnUiThread{
                feedLoading.set(false)
                feedAttempt=if(SessionStore.verifiedCookie(app)==cookie&&AppPower.enabled(app))
                    FeedAttempt(account,result.isFailure) else null
                AsterionAccountPanels.pixivChanged()
            }
        }
    }
}
