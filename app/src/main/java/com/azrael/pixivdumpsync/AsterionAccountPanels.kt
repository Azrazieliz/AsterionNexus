package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.Toast
import com.azrael.galleryflow.AdapterRegistry
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.Prefs
import com.azrael.galleryflow.SyncMode as GallerySyncMode

/**
 * The original account/creator archival engines stay as the source of truth.
 * These are first-class panels in ONE launcher, not independent applications.
 */
object AsterionAccountPanels {
    private val ui=NocturneDesign
    private fun say(a:Activity,s:String)=Toast.makeText(a,s,Toast.LENGTH_LONG).show()
    private fun add(a:Activity,p:LinearLayout,v:View,margin:Int=10){
        p.addView(v,ui.lp(a,margin))
    }
    private fun title(a:Activity,p:LinearLayout,h:String,desc:String){
        add(a,p,ui.text(a,h,23f,ui.white,true),12)
        add(a,p,ui.text(a,desc,13f,ui.secondary),5)
    }
    private fun entry(a:Activity,hint:String)=EditText(a).apply {
        this.hint=hint
        textSize=16f
        setSingleLine(true)
        setTextColor(ui.white)
        setHintTextColor(ui.subdued)
        background=ui.shape(a,ui.raised,12)
        setPadding(ui.px(a,14),ui.px(a,12),ui.px(a,14),ui.px(a,12))
        minimumHeight=ui.px(a,52)
    }
    private fun card(a:Activity,p:LinearLayout):LinearLayout=ui.card(a,15).also{add(a,p,it,12)}
    private fun action(a:Activity,p:LinearLayout,label:String,primary:Boolean=false,onTap:()->Unit){
        add(a,p,ui.action(a,label,primary,onTap),9)
    }
    private fun switch(a:Activity,p:LinearLayout,label:String,value:Boolean,onChange:(Boolean)->Unit){
        add(a,p,Switch(a).apply{
            text=label
            minimumHeight=ui.px(a,48)
            textSize=14f
            setTextColor(ui.white)
            isChecked=value
            setOnCheckedChangeListener{_,v->onChange(v)}
        },8)
    }
    private fun pair(a:Activity,p:LinearLayout,left:String,right:String,
                     runLeft:()->Unit,runRight:()->Unit){
        val row=ui.row(a)
        row.addView(ui.action(a,left,false,runLeft),
            LinearLayout.LayoutParams(0,-2,1f))
        row.addView(ui.action(a,right,false,runRight),
            LinearLayout.LayoutParams(0,-2,1f).apply{leftMargin=ui.px(a,8)})
        add(a,p,row)
    }
    internal fun pixivSync(a:Activity,mode:SyncMode,id:String?=null,expectedOwner:String?=SessionStore.verifiedAccount(a)){
        if(!AppPower.enabled(a)){
            say(a,"Asterion is globally paused. Tap RESUME before Pixiv sync or backfill.")
            return
        }
        if(mode!=SyncMode.CLOUD && !SessionStore.isLoggedIn(a)){
            say(a,"Connect your Pixiv account before downloading.")
            return
        }
        // Match the working legacy Pixiv interface. In particular, never
        // insert a second folder-permission gate or a UI-side running-state
        // rejection before dispatching to the same native SyncForegroundService.
        // The service and SyncEngine remain the authoritative coordinators.
        // Do not enumerate 1,000+ artist records and contend on SQLite on
        // the Activity/main thread before accepting a manual Backfill tap.
        // The foreground worker validates selection and records exact errors.
        val intent=Intent(a,SyncForegroundService::class.java).apply{
            action=SyncForegroundService.ACTION_START
            putExtra(SyncForegroundService.EXTRA_MODE,mode.name)
            putExtra(SyncForegroundService.EXTRA_SELECTED_ONLY,id==null)
            if(id!=null)putExtra(SyncForegroundService.EXTRA_TARGET_ARTIST_ID,id)
        }
        runCatching{PixivForegroundAdmission.launch(a,intent,expectedOwner)}
            .onSuccess{say(a,if(id==null)
                "Pixiv "+mode.name.lowercase()+" request sent to sync service"
                else "Pixiv "+mode.name.lowercase()+" requested for artist "+id)}
            .onFailure{say(a,"Pixiv sync error: "+it.message)}
    }
    data class PixivSnapshot(val page:AppDb.ArtistPage,val connected:Boolean,val summary:String,val owner:String?=null,
                            val automatic:Boolean=false,val following:Boolean=false,val revision:Long=0)
    class PixivPanelState(var accountExpanded:Boolean=false,var artistExpanded:String?=null,var feedExpanded:Boolean=false){
        private var boundOwner:String?=null
        var position=0
        var page=-1
        fun bind(owner:String?){
            if(owner==null||owner!=boundOwner){
                accountExpanded=false;artistExpanded=null;feedExpanded=false;boundOwner=owner
                position=0;page=-1
            }
        }
        // Only a presentation cursor. Never a token, profile, grant or snapshot.
        fun save():String=org.json.JSONObject().put("owner",boundOwner).put("settings",accountExpanded)
            .put("artist",artistExpanded).put("feed",feedExpanded).put("position",position).put("page",page).toString()
        companion object{
            fun restore(raw:String)=runCatching{
                val row=org.json.JSONObject(raw)
                PixivPanelState().apply{
                    boundOwner=row.optString("owner").takeIf{it.matches(Regex("[0-9]{1,32}"))}
                    accountExpanded=row.optBoolean("settings")
                    feedExpanded=row.optBoolean("feed")
                    artistExpanded=row.optString("artist").takeIf{it.matches(Regex("[0-9]{1,32}"))}
                    position=row.optInt("position").coerceAtLeast(0)
                    page=row.optInt("page",-1)
                }
            }.getOrElse{PixivPanelState()}
        }
    }
    internal fun artistPageKey(owner:String?)="artists_page:"+owner.orEmpty()

    // An in-flight edit may finish between Activity recreation and delivery
    // of the replacement panel's SQLite read. Only attached panels observe
    // invalidations; no credentials or preview contents are broadcast.
    private val pixivRevision=java.util.concurrent.atomic.AtomicLong()
    private val attachedPixiv=mutableSetOf<()->Unit>()
    private fun watchPixiv(view:View,revision:Long,refresh:()->Unit){
        val changed:()->Unit={
            if(view.isAttachedToWindow&&revision!=pixivRevision.get())refresh()
        }
        view.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(v:View){attachedPixiv.add(changed);v.post{changed()}}
            override fun onViewDetachedFromWindow(v:View){attachedPixiv.remove(changed)}
        })
        if(view.isAttachedToWindow){attachedPixiv.add(changed);view.post{changed()}}
    }
    /** Main thread only. Refresh even if the initiating panel was replaced. */
    internal fun pixivChanged(){
        pixivRevision.incrementAndGet()
        attachedPixiv.toList().forEach{it()}
    }

    fun readPixivSnapshot(c:android.content.Context):PixivSnapshot{
        val revision=pixivRevision.get()
        val owner=SessionStore.verifiedAccount(c)
        // An empty owner is neither a live account nor permission to inspect
        // legacy subscriptions. Keep connect reachable even if a DB is unavailable.
        if(owner==null)return PixivSnapshot(AppDb.ArtistPage(emptyList(),0,0,0,20),false,"",revision=revision)
        val page=c.getSharedPreferences("asterion_pixiv_unified",0).getInt(artistPageKey(owner),0)
        // Settings are publication-table reads, not cheap UI preferences.
        // Opening Options or choosing a tab must never block on SQLite.
        val result=AppDb(c,owner).use{db->
            PixivSnapshot(db.readArtistPage(page),true,SessionStore.lastSyncSummary(c),owner,
                db.accountPublicationSetting(owner,"automatic"),db.accountPublicationSetting(owner,"feed"),revision)
        }
        check(SessionStore.verifiedAccount(c)==owner){"Pixiv account changed during refresh"}
        return result
    }

    /** A view owns its snapshot read, including legacy callers. Closing the
     * request on detach prevents a former panel from repainting a new route. */
    internal fun <T> readWhileAttached(view:View,work:()->T,deliver:(Result<T>)->Unit){
        var request:LatestSuggestionWork?=null
        var completed=false
        fun start(){
            if(completed||request!=null||!view.isAttachedToWindow)return
            val active=LatestSuggestionWork()
            request=active
            active.submit(work){token,result->
                view.post{
                    if(request!==active||!active.isCurrent(token)||!view.isAttachedToWindow)return@post
                    completed=true;request=null;active.close()
                    deliver(result)
                }
            }
        }
        view.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(v:View){start()}
            override fun onViewDetachedFromWindow(v:View){request?.close();request=null}
        })
        if(view.isAttachedToWindow)start()
    }

    /** Source-compatible trailing-lambda entry point used by the retained
     * specialist Activity. Do not execute SQLite during its render. */
    fun pixiv(a:Activity,p:LinearLayout,refresh:()->Unit){
        val host=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        add(a,p,host,0)
        add(a,host,ui.text(a,"Opening Pixiv artists",14f,ui.secondary),4)
        readWhileAttached(host,{readPixivSnapshot(a.applicationContext)}){result->
            if(!a.isFinishing&&!a.isDestroyed){
                host.removeAllViews()
                val failure=result.fold(
                    onSuccess={snapshot->runCatching{pixiv(a,host,refresh,snapshot,PixivPanelState())}.exceptionOrNull()},
                    onFailure={it})
                if(failure!=null){
                    android.util.Log.w("NexusPixiv","panel_read_failed type="+failure.javaClass.simpleName)
                    host.removeAllViews()
                    add(a,host,ui.text(a,"Unable to open Pixiv artists",14f,ui.secondary),4)
                    action(a,host,"Retry"){refresh()}
                }
            }
        }
    }

    private val pixivMutation=java.util.concurrent.atomic.AtomicBoolean(false)
    internal fun pixivWrite(a:Activity,p:LinearLayout,refresh:()->Unit,work:(android.content.Context)->Unit){
        if(!p.isAttachedToWindow||a.isFinishing||a.isDestroyed)return
        if(!pixivMutation.compareAndSet(false,true)){
            say(a,"A Pixiv change is already in progress")
            // Reconcile any optimistic switch with the stored value.
            if(p.isAttachedToWindow)refresh()
            return
        }
        kotlin.concurrent.thread(name="nexus-pixiv-artist-change"){
            val result=runCatching{work(a.applicationContext)}
            a.runOnUiThread{
                pixivMutation.set(false)
                if(result.isFailure&&!a.isDestroyed&&!a.isFinishing&&p.isAttachedToWindow){
                    android.util.Log.w("NexusPixiv","artist_change_failed type="+result.exceptionOrNull()?.javaClass?.simpleName)
                    say(a,"Could not confirm the change. Check the refreshed settings before retrying.")
                }
                pixivChanged()
            }
        }
    }

    fun pixiv(a:Activity,p:LinearLayout,refresh:()->Unit,
              snapshot:PixivSnapshot,panelState:PixivPanelState){
        val artists=snapshot.page.rows
        val connected=snapshot.connected
        val owner=snapshot.owner
        if(SessionStore.verifiedAccount(a)!=owner){
            action(a,p,"Account changed · Refresh artists"){refresh()}
            return
        }
        panelState.bind(owner)
        fun currentOwner():String{
            check(owner!=null&&SessionStore.verifiedAccount(a)==owner){"Pixiv account changed; refresh the panel"}
            return owner
        }
        val account=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        watchPixiv(account,snapshot.revision,refresh)
        add(a,p,account,8)
        add(a,account,ui.text(a,"Pixiv",21f,ui.white,true).apply{isAccessibilityHeading=true},0)
        if(!connected||owner==null){
            add(a,account,ui.text(a,"Connect the original account to see followed artists, artwork and sync settings.",14f,ui.secondary),4)
            action(a,account,"Connect Pixiv",true){
                if(account.isAttachedToWindow&&!a.isFinishing&&!a.isDestroyed)
                    a.startActivity(Intent(a,LoginActivity::class.java))
            }
            return
        }
        add(a,account,ui.text(a,"${snapshot.page.total} artists · ${snapshot.page.selected} selected",13f,ui.secondary),3)
        if(snapshot.summary.isNotBlank())add(a,account,ui.text(a,snapshot.summary,13f,ui.subdued),3)
        fun current():Boolean{
            if(!account.isAttachedToWindow||a.isDestroyed||a.isFinishing)return false
            if(SessionStore.verifiedAccount(a)==owner)return true
            refresh()
            return false
        }
        val primary=ui.row(a)
        primary.addView(ui.action(a,"Sync new art",true){
            if(current())pixivSync(a,SyncMode.LIVE,expectedOwner=owner)
        }.apply{
            isEnabled=snapshot.page.selected>0||snapshot.following
            if(!isEnabled)alpha=.6f
        },LinearLayout.LayoutParams(0,-2,1f))
        val options=ui.action(a,"Options",false){}
        primary.addView(options,LinearLayout.LayoutParams(-2,-2))
        add(a,account,primary)
        if(snapshot.page.selected==0&&!snapshot.following)
            add(a,account,ui.text(a,"Import follows or select an artist to sync new works.",13f,ui.secondary),4)
        PixivUnifiedFeatures.runControls(a,account,owner,refresh)
        // Attached panel invalidation also reaches a replacement Activity.
        PixivUnifiedFeatures.importControl(a,account,owner,refresh)
        val advanced=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;visibility=View.GONE}
        var prepared=false
        fun prepareAccountOptions(){
            if(!prepared){
                switch(a,advanced,"Check Following automatically",snapshot.automatic){enabled->
                    if(current())pixivWrite(a,advanced,refresh){ctx->
                        SessionStore.setAutoSync(ctx,enabled,owner)
                        Scheduler.ensure(ctx)
                    }
                }
                if(snapshot.automatic&&!snapshot.following)
                    add(a,advanced,ui.text(a,"Automatic checks are waiting for Following archiving to be enabled.",13f,ui.secondary),3)
                pair(a,advanced,"Enable all artists","Disable all artists",
                    {pixivWrite(a,p,refresh){ctx->AppDb(ctx,currentOwner()).use{it.setAllSelected(true);it.setAllLiveEnabled(true)}}},
                    {pixivWrite(a,p,refresh){ctx->AppDb(ctx,currentOwner()).use{it.setAllSelected(false);it.setAllLiveEnabled(false)}}})
                PixivUnifiedFeatures.controls(a,advanced,refresh,owner,snapshot.following)
                prepared=true
            }
        }
        options.setOnClickListener {
            if(!current())return@setOnClickListener
            val menu=android.widget.PopupMenu(a,options)
            menu.menu.add("Add artists").setOnMenuItemClickListener{
                if(!current())return@setOnMenuItemClickListener true
                val input=entry(a,"Artist ID or profile link")
                val dialog=android.app.AlertDialog.Builder(a).setTitle("Add Pixiv artists")
                    .setMessage("Check these profiles with Pixiv. New artists start paused. Existing settings stay as they are.")
                    .setView(input)
                    .setPositiveButton("Add",null).setNegativeButton("Cancel",null).create()
                dialog.setOnShowListener{
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                        val ids=InputParser.parseUserIds(input.text.toString())
                        if(ids.isEmpty())input.error="Check each artist ID or profile link"
                        else{
                            dialog.dismiss()
                            if(current())pixivWrite(a,account,refresh){ctx->PixivProfileAdmission.save(ctx,currentOwner(),ids)}
                        }
                    }
                }
                dialog.show()
                true
            }
            if(connected){
                menu.menu.add("Backfill selected artists").apply{
                    isEnabled=snapshot.page.selected>0
                    setOnMenuItemClickListener{if(current())pixivSync(a,SyncMode.BACKFILL,expectedOwner=owner);true}
                }
                menu.menu.add("Manage account").setOnMenuItemClickListener{if(current())a.startActivity(Intent(a,LoginActivity::class.java));true}
            }
            menu.menu.add(if(panelState.accountExpanded)"Hide sync settings" else "Sync settings").setOnMenuItemClickListener{
                if(!current())return@setOnMenuItemClickListener true
                panelState.accountExpanded=!panelState.accountExpanded
                if(panelState.accountExpanded)prepareAccountOptions()
                advanced.visibility=if(panelState.accountExpanded)View.VISIBLE else View.GONE
                true
            }
            menu.show()
        }
        add(a,account,advanced,0)
        if(panelState.accountExpanded){prepareAccountOptions();advanced.visibility=View.VISIBLE}
        val sections=ui.row(a)
        add(a,p,sections)
        val artistList=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        val feed=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        add(a,p,artistList,0)
        add(a,p,feed,0)
        fun showSection(following:Boolean){
            panelState.feedExpanded=following
            artistList.visibility=if(following)View.GONE else View.VISIBLE
            feed.visibility=if(following)View.VISIBLE else View.GONE
            if(following&&feed.childCount==0)PixivUnifiedFeatures.feed(a,feed,owner,refresh)
            sections.removeAllViews()
            for((label,isFeed) in listOf("Artists" to false,"Following artwork" to true)){
                sections.addView(ui.action(a,label,following==isFeed){if(current())showSection(isFeed)},
                    LinearLayout.LayoutParams(0,-2,1f))
            }
        }
        showSection(panelState.feedExpanded)
        if(artists.isEmpty())add(a,artistList,ui.text(a,"No followed artists imported",13f,ui.secondary))
        val pixivUi=a.getSharedPreferences("asterion_pixiv_unified",0)
        val page=snapshot.page
        val pages=((page.total-1).coerceAtLeast(0)/page.size)+1
        if(pages>1){
            val nav=ui.row(a)
            fun pageControl(label:String,direction:Int){
                val button=ui.action(a,label,false){
                    if(owner!=null&&SessionStore.verifiedAccount(a)==owner){
                        panelState.artistExpanded=null
                        pixivUi.edit().putInt(artistPageKey(owner),page.page+direction).apply()
                    }
                    refresh()
                }
                button.contentDescription=if(direction>0)"Next artists" else "Previous artists"
                nav.addView(button,LinearLayout.LayoutParams(ui.px(a,48),-2))
            }
            if(page.page>0)pageControl("‹",-1)
            val range=(page.page*page.size+1).toString()+"–"+(page.page*page.size+artists.size)+" of "+page.total
            nav.addView(ui.text(a,range,12f,ui.secondary).apply{gravity=Gravity.CENTER},
                LinearLayout.LayoutParams(0,-2,1f))
            if(page.page+1<pages)pageControl("›",1)
            add(a,artistList,nav,3)
        }
        var expandedActions:LinearLayout?=null
        var expandedLabel:android.widget.TextView?=null
        for(artist in artists){
            add(a,artistList,View(a).apply{setBackgroundColor(ui.border);minimumHeight=maxOf(1,ui.px(a,1))},10)
            val c=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}.also{add(a,artistList,it,4)}
            val head=ui.row(a).apply{minimumHeight=ui.px(a,48)}
            if(ui.showPreviews(a) && !artist.avatarUrl.isNullOrBlank()){
                val avatar=ImageView(a).apply{
                    scaleType=ImageView.ScaleType.CENTER_CROP
                    contentDescription=null
                }
                val edge=ui.px(a,40)
                head.addView(avatar,LinearLayout.LayoutParams(edge,edge))
                PixivPreviewViewport.bind(avatar,head,
                    allowed={ui.showPreviews(a)&&SessionStore.verifiedAccount(a)==owner}){
                    RemoteImageLoader.load(a,avatar,artist.avatarUrl,
                        "https://www.pixiv.net/users/${artist.userId}",requestedPx=edge)
                }
            }
            val profile=LinearLayout(a).apply{
                orientation=LinearLayout.VERTICAL
                setPadding(ui.px(a,11),0,0,0)
            }
            profile.addView(ui.text(a,artist.label?.takeIf{it.isNotBlank()}?:"Artist",15f,ui.white,true).apply{
                maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
            })
            val flags=if(artist.selected)"Selected" else "Not selected"
            val live=if(artist.liveEnabled)"Auto on" else "Auto off"
            profile.addView(ui.text(a,"#"+artist.userId+" · "+flags+" · "+live,11f,ui.secondary))
            head.addView(profile,LinearLayout.LayoutParams(0,-2,1f))
            val disclosure=ui.text(a,"Actions",12f,ui.white,true)
            head.addView(disclosure)
            c.addView(head)
            PixivUnifiedFeatures.artworkStrip(a,c,artist)
            if(!artist.lastError.isNullOrBlank())
                add(a,c,ui.text(a,artist.lastError.take(130),12f,ui.danger),5)
            val artistActions=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;visibility=View.GONE}
            var artistActionsPrepared=false
            fun prepareArtistOptions(){
                if(!artistActionsPrepared){
                    val toggles=ui.row(a)
                    fun toggle(label:String,description:String,initial:Boolean,update:(Boolean)->Unit){
                        val control=Switch(a).apply{
                            text=label;textSize=13f;setTextColor(ui.white);minimumHeight=ui.px(a,48)
                            contentDescription=description;isChecked=initial
                            setOnCheckedChangeListener{_,value->update(value)}
                        }
                        toggles.addView(control,LinearLayout.LayoutParams(0,-2,1f))
                    }
                    toggle("Selected","Include in sync",artist.selected){selected->
                        pixivWrite(a,p,refresh){ctx->AppDb(ctx,currentOwner().also{check(it==artist.pixivAccount)}).use{db->db.setArtistSelected(artist.userId,selected)}}
                    }
                    toggle("Auto","Sync new works automatically",artist.liveEnabled){enabled->
                        pixivWrite(a,p,refresh){ctx->AppDb(ctx,currentOwner().also{check(it==artist.pixivAccount)}).use{db->db.setArtistLiveEnabled(artist.userId,enabled)}}
                    }
                    add(a,artistActions,toggles,2)
                    PixivUnifiedFeatures.artistExtras(a,artistActions,artist,refresh)
                    artistActionsPrepared=true
                }
            }
            head.contentDescription="Artist options for "+(artist.label.orEmpty())+" #"+artist.userId+", "+flags+", "+live
            head.isFocusable=true
            head.setOnClickListener{
                if(!current())return@setOnClickListener
                if(artistActions.visibility==View.VISIBLE){
                    artistActions.visibility=View.GONE
                    disclosure.text="Actions";expandedLabel=null
                    if(panelState.artistExpanded==artist.userId)panelState.artistExpanded=null
                    if(expandedActions===artistActions)expandedActions=null
                }else{
                    expandedActions?.visibility=View.GONE
                    expandedLabel?.text="Actions"
                    disclosure.text="Close";expandedLabel=disclosure
                    expandedActions=artistActions
                    panelState.artistExpanded=artist.userId
                    prepareArtistOptions()
                    artistActions.visibility=View.VISIBLE
                }
            }
            add(a,c,artistActions,0)
            if(panelState.artistExpanded==artist.userId){
                disclosure.text="Close";expandedLabel=disclosure
                expandedActions=artistActions
                prepareArtistOptions();artistActions.visibility=View.VISIBLE
            }
        }
    }
    private fun cosplaySync(a:Activity,mode:GallerySyncMode,
                            entity:com.azrael.galleryflow.SourceEntity?=null){
        runCatching{com.azrael.galleryflow.GalleryRequestLedger.launch(a,mode,entity)}
            .onSuccess{say(a,"Cosplay "+mode.name.lowercase()+" started")}
            .onFailure{say(a,"Cosplay sync error: "+it.message)}
    }
    fun cosplay(a:Activity,p:LinearLayout,refresh:()->Unit){
        val entities=GalleryDb(a).use{it.listEntities()}
        title(a,p,"Cosplay · Creators & Galleries",
            "Saved creators, websites and galleries with new-post sync and full backfill.")
        CreatorPreviews.kyora(a,p)
        val controls=card(a,p)
        add(a,controls,ui.text(a,"${entities.size} connected sources",
            17f,ui.white,true),0)
        switch(a,controls,"Check new cosplay posts automatically",Prefs.autoSync(a)){
            Prefs.setAutoSync(a,it)
            if(it)com.azrael.galleryflow.Scheduler.ensure(a)
            else com.azrael.galleryflow.Scheduler.cancel(a)
        }
        pair(a,controls,"ENABLE ALL SITES","DISABLE ALL SITES",
            {GalleryDb(a).use{it.setAllSelected(true);it.setAllLiveEnabled(true)};refresh()},
            {GalleryDb(a).use{it.setAllSelected(false);it.setAllLiveEnabled(false)};refresh()})
        pair(a,controls,"ENABLE ALL KYORA","DISABLE ALL KYORA",
            {GalleryDb(a).use{it.setAllSelected(true);it.setAllLiveEnabled(true)};refresh()},
            {GalleryDb(a).use{it.setAllSelected(false);it.setAllLiveEnabled(false)};refresh()})
        pair(a,controls,"SYNC NEW","BACKFILL ALL",
            {cosplaySync(a,GallerySyncMode.LIVE)},
            {cosplaySync(a,GallerySyncMode.BACKFILL)})
        action(a,controls,"DISCOVER & DOWNLOAD COSPLAY VIDEOS",true){
            val watched=CreatorPreviews.syncKyoraVideos(a)
            cosplaySync(a,GallerySyncMode.BACKFILL)
            say(a,"Kyora source adapters scanning original galleries for videos and images; "+watched+" video pages monitored")
        }
        action(a,controls,"COSPLAYTELE · FULL VIDEO / GALLERY BACKFILL",true){
            runCatching{ApprovedCosplayActions.backfill(a,"https://cosplaytele.com/")}
                .onSuccess{say(a,it)}.onFailure{say(a,"Reopen the CosplayTele source and retry")}
        }
        action(a,controls,"FULL GALLERY MANAGER & TAG FILTERS",false){
            a.startActivity(Intent(a,com.azrael.galleryflow.MainActivity::class.java))
        }
        val creator=card(a,p)
        add(a,creator,ui.text(a,"Follow a cosplay creator or website",
            17f,ui.white,true),0)
        val input=entry(a,"Creator / gallery URL")
        add(a,creator,input)
        val connect=ui.action(a,"SIGN IN TO SITE"){
            val url=input.text.toString().trim()
            if(!com.azrael.galleryflow.SiteSession.validLoginUrl(url)){
                say(a,"Enter a secure HTTPS website URL above")
            }else if(!com.azrael.galleryflow.SiteSession.bound(a,url)){
                a.startActivity(Intent(a,com.azrael.galleryflow.SiteLoginActivity::class.java)
                    .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,url))
            }
        }
        add(a,creator,connect)
        input.addTextChangedListener(object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){
                connect.visibility=if(com.azrael.galleryflow.SiteSession.bound(a,s.toString().trim()))
                    View.GONE else View.VISIBLE
            }
            override fun afterTextChanged(s:android.text.Editable?){}
        })
        action(a,creator,"FOLLOW & SYNC",true){
            val url=input.text.toString().trim()
            if(!url.startsWith("https://")&&!url.startsWith("http://")){
                say(a,"Enter a creator or gallery website URL")
                return@action
            }
            Thread{
                    val result=runCatching{
                        val entity=com.azrael.galleryflow.GalleryRequestScope.resolve(a.applicationContext,url)
                        GalleryDb(a).use{db->
                            db.ensureManualEntity(entity)
                            SiteControls.setSync(a,entity.canonicalUrl,true)
                            db.setSelected(entity.source,entity.stableId,true)
                            db.setLiveEnabled(entity.source,entity.stableId,true)
                        }
                        entity
                    }
                    a.runOnUiThread{
                        result.onSuccess{
                            say(a,"Source followed")
                            cosplaySync(a,GallerySyncMode.BACKFILL,it)
                            refresh()
                        }.onFailure{say(a,"Cannot follow: "+it.message)}
                    }
                }.start()
        }
        val specific=card(a,p)
        add(a,specific,ui.text(a,"DOWNLOAD A SPECIFIC KYORA LIST / GALLERY",17f,ui.white,true),0)
        add(a,specific,ui.text(a,"Provide a public or signed-in collection URL. Only that collection is enrolled for backfill; original images, tag exclusions and progress remain handled by Kyora.",12f,ui.secondary))
        val listUrl=entry(a,"Collection / creator album URL")
        add(a,specific,listUrl)
        action(a,specific,"SAVE LIST AND BACKFILL",true){
            val link=listUrl.text.toString().trim()
            if(!com.azrael.galleryflow.SiteSession.validLoginUrl(link)){
                say(a,"Enter an HTTPS collection URL")
            }else{
                Thread{
                    val result=runCatching{
                        val entity=com.azrael.galleryflow.GalleryRequestScope.resolve(a.applicationContext,link)
                        GalleryDb(a).use{it.ensureManualEntity(entity)}
                        entity
                    }
                    a.runOnUiThread{
                        result.onSuccess{
                            cosplaySync(a,GallerySyncMode.BACKFILL,it)
                            say(a,"Kyora collection enrolled for backfill")
                            refresh()
                        }.onFailure{say(a,"List cannot be indexed: "+it.message)}
                    }
                }.start()
            }
        }
        add(a,p,ui.text(a,"Followed creators & websites",19f,ui.white,true),20)
        if(entities.isEmpty())add(a,p,
            ui.text(a,"No cosplay sources linked in this installation.",13f,ui.secondary))
        for(entity in entities){
            val c=card(a,p)
            val galleries=GalleryDb(a).use{it.galleryCards(entity.entityId,6,entity.source)}
            if(galleries.isNotEmpty()){
                add(a,c,ui.text(a,"RECENT ORIGINAL GALLERIES",12f,ui.secondary,true),7)
                val images=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
                for(gallery in galleries){
                    val mini=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
                    val preview=android.widget.ImageView(a).apply{
                        scaleType=android.widget.ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(ui.raised)
                    }
                    mini.addView(preview,LinearLayout.LayoutParams(ui.px(a,112),ui.px(a,108)))
                    mini.addView(ui.text(a,gallery.title.take(25),11f,ui.white),ui.lp(a,3))
                    CreatorPreviews.galleryThumbnail(a,preview,gallery.firstUri,gallery.previewUrl)
                    mini.setOnClickListener{
                        a.startActivity(Intent(a,com.azrael.galleryflow.GalleryDetailActivity::class.java).apply{
                            putExtra(com.azrael.galleryflow.GalleryDetailActivity.EXTRA_GALLERY_ID,gallery.galleryId)
                            putExtra(com.azrael.galleryflow.GalleryDetailActivity.EXTRA_SOURCE,gallery.source.wireName)
                            putExtra(com.azrael.galleryflow.GalleryDetailActivity.EXTRA_TITLE,gallery.title)
                        })
                    }
                    images.addView(mini,LinearLayout.LayoutParams(ui.px(a,120),-2))
                }
                c.addView(android.widget.HorizontalScrollView(a).apply{
                    isHorizontalScrollBarEnabled=false;addView(images)
                },ui.lp(a,7))
            }
            val image=android.widget.ImageView(a).apply{
                scaleType=android.widget.ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(ui.raised)
            }
            c.addView(image,LinearLayout.LayoutParams(-1,ui.px(a,154)))
            CreatorPreviews.sourceThumbnail(a,image,entity.canonicalUrl)
            add(a,c,ui.text(a,entity.displayName,16f,ui.white,true),6)
            add(a,c,ui.text(a,entity.canonicalUrl.take(110),12f,ui.secondary),4)
            if(com.azrael.galleryflow.SiteSession.cookie(entity.canonicalUrl)!=null)
                add(a,c,ui.text(a,"Website session cookies available",12f,ui.primary),4)
            val bound=com.azrael.galleryflow.SiteSession.bound(a,entity.canonicalUrl)
            if(bound){
                add(a,c,ui.text(a,"Account bound",13f,ui.primary,true),4)
                action(a,c,"MANAGE CONNECTION",false){
                    android.app.AlertDialog.Builder(a).setTitle(entity.displayName)
                        .setItems(arrayOf("Refresh session","Disconnect account")){_,choice->
                            if(choice==0){
                                a.startActivity(Intent(a,com.azrael.galleryflow.SiteLoginActivity::class.java)
                                    .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,entity.canonicalUrl))
                            }else{
                                com.azrael.galleryflow.SiteSession.disconnect(a,entity.canonicalUrl)
                                refresh()
                            }
                        }.show()
                }
            }else action(a,c,"SIGN IN TO ACCOUNT",false){
                val address=entity.canonicalUrl
                if(com.azrael.galleryflow.SiteSession.validLoginUrl(address))
                    a.startActivity(Intent(a,com.azrael.galleryflow.SiteLoginActivity::class.java)
                        .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,address))
                else say(a,"Account connection requires HTTPS")
            }
            if(!entity.lastError.isNullOrBlank())
                add(a,c,ui.text(a,entity.lastError.take(150),12f,ui.danger),5)
            switch(a,c,"Include in sync",entity.selected){
                GalleryDb(a).use{db->db.setSelected(entity.source,entity.entityId,it)}
            }
            switch(a,c,"Auto-sync creator",entity.liveEnabled&&SiteControls.sync(a,entity.canonicalUrl)){enabled->
                SiteControls.setSync(a,entity.canonicalUrl,enabled)
                GalleryDb(a).use{db->
                    db.setLiveEnabled(entity.source,entity.entityId,enabled)
                    if(enabled)db.setSelected(entity.source,entity.entityId,true)
                }
            }
            pair(a,c,"CHECK NEW","BACKFILL",
                {cosplaySync(a,GallerySyncMode.LIVE,com.azrael.galleryflow.GalleryRequestScope.saved(entity))},
                {cosplaySync(a,GallerySyncMode.BACKFILL,com.azrael.galleryflow.GalleryRequestScope.saved(entity))})
        }
        if(entities.size>25) action(a,p,"SHOW ALL ${entities.size} SOURCES",false){
            a.startActivity(Intent(a,com.azrael.galleryflow.MainActivity::class.java))
        }
    }
    fun x(a:Activity,p:LinearLayout,refresh:()->Unit){
        val accounts=XPhotoQueue(a).use{it.allSources()}
        val count=XPhotoQueue(a).use{it.counts()}
        val recentX=if(ui.showPreviews(a))XPhotoQueue(a).use{it.recent(1000)} else emptyList()
        title(a,p,"X · Artists & Photo Archive",
            "Follow X accounts, save all posted images and keep checking for new photos.")
        CreatorPreviews.x(a,p)
        val summary=card(a,p)
        add(a,summary,ui.text(a,"${accounts.size} X accounts · "+
            "${count["done"]?:0} images saved",17f,ui.white,true),0)
        add(a,summary,ui.text(a,
            "Only images are downloaded from X. Videos are not mixed into this archive.",
            12f,ui.secondary))
        val accountUrl="https://x.com/"
        val xBound=com.azrael.galleryflow.SiteSession.bound(a,accountUrl)
        add(a,summary,ui.text(a,if(xBound)"X account bound" else "X account not connected",
            14f,if(xBound)ui.primary else ui.secondary,true))
        if(!xBound){
            action(a,summary,"SIGN IN TO X",true){
                a.startActivity(Intent(a,com.azrael.galleryflow.SiteLoginActivity::class.java)
                    .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,accountUrl))
            }
        }else{
            action(a,summary,"MANAGE X ACCOUNT",false){
                android.app.AlertDialog.Builder(a).setTitle("X account connection")
                    .setItems(arrayOf("Refresh connection","Disconnect X account")){_,choice->
                        if(choice==0){
                            a.startActivity(Intent(a,com.azrael.galleryflow.SiteLoginActivity::class.java)
                                .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,accountUrl))
                        }else{
                            com.azrael.galleryflow.SiteSession.disconnect(a,accountUrl)
                            refresh()
                        }
                    }.show()
            }
        }
        add(a,summary,ui.text(a,
            "If X metadata requests fail, open an artist's media tab and capture visible photos.",
            12f,ui.secondary))
        pair(a,summary,"RESUME SAVED MODES","PAUSE ALL X",
            {XPhotoQueue(a).use{it.setAllEnabled(true)};refresh()},
            {XPhotoQueue(a).use{it.setAllEnabled(false)};refresh()})
        action(a,summary,"SYNC ALL X ACCOUNTS",true){
            XPhotoEngine.start(a);say(a,"Checking X photo accounts")
        }
        action(a,summary,"VIEW X FOLLOWING FEED & CAPTURE PHOTOS",true){
            a.startActivity(Intent(a,XMediaCaptureActivity::class.java)
                .putExtra(XMediaCaptureActivity.EXTRA_FEED,true))
        }
        action(a,summary,"IMPORT ACCOUNTS I FOLLOW",false){
            a.startActivity(Intent(a,XFollowingImportActivity::class.java))
        }
        add(a,summary,ui.text(a,
            "Automatic checks every 15 minutes when Android allows background jobs.",
            12f,ui.secondary))
        val new=card(a,p)
        add(a,new,ui.text(a,"Follow an X artist",17f,ui.white,true),0)
        val input=entry(a,"@username or x.com/username")
        add(a,new,input)
        action(a,new,"FOLLOW ACCOUNT & BACKFILL",true){
            val raw=input.text.toString().trim()
            val address=if(raw.startsWith("@"))"https://x.com/"+raw.removePrefix("@")
                else if(raw.matches(Regex("[A-Za-z0-9_]{1,15}")))
                    "https://x.com/$raw" else raw
            XProfileAdmission.followAndBackfill(a,address,{say(a,it)},refresh)
        }
        val xLists=card(a,p)
        add(a,xLists,ui.text(a,"DOWNLOAD A SPECIFIC X LIST",17f,ui.white,true),0)
        add(a,xLists,ui.text(a,"Enter an X list URL. The signed-in browser captures its photo posts and queues originals; downloaded images remain outside the app.",12f,ui.secondary))
        val listInput=entry(a,"https://x.com/i/lists/123456789...")
        add(a,xLists,listInput)
        action(a,xLists,"SAVE LIST & OPEN IMAGE DOWNLOAD",true){
            val url=XMediaCaptureActivity.normalizeList(listInput.text.toString())
            if(url==null)say(a,"Enter a valid X list URL")
            else{
                val prefs=a.getSharedPreferences("asterion_x_lists",Activity.MODE_PRIVATE)
                val all=prefs.getStringSet("urls",emptySet()).orEmpty().toMutableSet()
                all.add(url);prefs.edit().putStringSet("urls",all).apply()
                a.startActivity(Intent(a,XMediaCaptureActivity::class.java)
                    .putExtra(XMediaCaptureActivity.EXTRA_LIST_URL,url))
            }
        }
        val savedLists=a.getSharedPreferences("asterion_x_lists",Activity.MODE_PRIVATE)
            .getStringSet("urls",emptySet()).orEmpty().sorted()
        for(listUrl in savedLists){
            action(a,xLists,"OPEN LIST "+listUrl.substringAfterLast('/'),false){
                a.startActivity(Intent(a,XMediaCaptureActivity::class.java)
                    .putExtra(XMediaCaptureActivity.EXTRA_LIST_URL,listUrl))
            }
        }
        add(a,p,ui.text(a,"Followed X accounts",19f,ui.white,true),20)
        if(accounts.isEmpty())add(a,p,ui.text(a,
            "Follow an account above to build a persistent artist archive.",
            13f,ui.secondary))
        for(source in accounts.take(25)){
            val c=card(a,p)
            add(a,c,ui.text(a,"@"+source.handle,16f,ui.white,true),0)
            val photos=recentX.filter{photo->
                runCatching{
                    val path=java.net.URI(photo.source).path.trim('/')
                    path.substringBefore('/').equals(source.handle,true)
                }.getOrDefault(false)
            }.take(6)
            if(photos.isNotEmpty() && ui.showPreviews(a)){
                add(a,c,ui.text(a,"LATEST PHOTOS · "+photos.size+" PREVIEWS",
                    12f,ui.secondary,true),6)
                val thumbnails=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
                for(photo in photos){
                    val preview=android.widget.ImageView(a).apply{
                        scaleType=android.widget.ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(ui.raised)
                        setOnClickListener{
                            a.startActivity(Intent(a,XMediaCaptureActivity::class.java)
                                .putExtra(XMediaCaptureActivity.EXTRA_HANDLE,source.handle))
                        }
                    }
                    thumbnails.addView(preview,LinearLayout.LayoutParams(ui.px(a,130),
                        ui.px(a,130)).apply{rightMargin=ui.px(a,7)})
                    RemoteImageLoader.load(a,preview,photo.photo,source.url)
                }
                c.addView(android.widget.HorizontalScrollView(a).apply{
                    isHorizontalScrollBarEnabled=false;addView(thumbnails)
                },ui.lp(a,8))
            }
            add(a,c,ui.text(a,if(source.cursor.isNullOrBlank())
                "No saved pagination cursor" else "Backfill cursor saved",12f,ui.secondary))
            if(!source.error.isNullOrBlank())add(a,c,
                ui.text(a,source.error.take(150),12f,ui.danger))
            switch(a,c,"Automatic new photos",source.enabled&&source.liveEnabled){enabled->
                XPhotoQueue(a).use{db->db.setMode(source.url,"live_enabled",enabled)}
                XPhotoScheduler.ensure(a)
                refresh()
            }
            pair(a,c,"CHECK NEW",if(source.enabled&&source.backfillEnabled&&!source.historyComplete)
                "PAUSE HISTORY" else "BACKFILL",
                {
                    if(!XPhotoQueue(a).use{it.liveEnabled(source.url)})say(a,"Enable new photos for this profile first")
                    else if(XPhotoEngine.start(a,false,source.url,selection=XPhotoRun.LIVE))
                        say(a,"New photo check requested for @"+source.handle)
                    else say(a,"Could not start. Check download settings.")
                },
                {
                    if(source.enabled&&source.backfillEnabled&&!source.historyComplete)XPhotoEngine.stopSource(a,source.url)
                    else XPhotoEngine.startSourceBackfill(a,source.url)
                    refresh()
                })
            action(a,c,"OPEN X MEDIA & CAPTURE PHOTOS",false) {
                a.startActivity(Intent(a,XMediaCaptureActivity::class.java)
                    .putExtra(XMediaCaptureActivity.EXTRA_HANDLE,source.handle))
            }
            pair(a,c,"RETRY ERRORS","REMOVE ARTIST",
                {
                    if(!source.enabled)say(a,"Choose a sync mode before retrying")
                    else{
                        XPhotoQueue(a).use{it.retryFailed(source.url)}
                        XPhotoEngine.start(a,false,source.url)
                    }
                    refresh()
                },
                {
                    android.app.AlertDialog.Builder(a)
                        .setTitle("Unfollow @"+source.handle+" in the downloader?")
                        .setMessage("Stop monitoring this artist. Already saved images stay intact.")
                        .setNegativeButton("Cancel",null)
                        .setPositiveButton("Remove"){_,_->
                            XPhotoQueue(a).use{it.removeSource(source.url)}
                            refresh()
                        }.show()
                })
        }
    }
}
