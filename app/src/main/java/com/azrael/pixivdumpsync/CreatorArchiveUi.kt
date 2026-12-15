package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.Spinner
import android.widget.Switch
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

// Native Android UI for public creator archives. No browser paywall trick or premium credential entry.
object CreatorArchiveUi {
    /** Serialize owner choices off the main thread. Never drop a toggle
     * when another button starts a durable job or the view is detached. */
    private val edits=java.util.concurrent.ThreadPoolExecutor(1,1,20L,
        java.util.concurrent.TimeUnit.SECONDS,java.util.concurrent.ArrayBlockingQueue<Runnable>(48)
    ).apply{allowCoreThreadTimeOut(true)}
    internal fun edit(a:Activity,body:android.view.View,work:(android.content.Context)->Unit,
                      done:(Boolean)->Unit){
        val app=a.applicationContext
        fun finish(ok:Boolean){
            a.runOnUiThread{
                if(!a.isFinishing&&!a.isDestroyed&&body.isAttachedToWindow)done(ok)
            }
        }
        try{
            edits.execute{finish(runCatching{work(app)}.isSuccess)}
        }catch(_:java.util.concurrent.RejectedExecutionException){finish(false)}
    }
    private val services=listOf("All","Patreon","FANBOX","Fantia","Gumroad",
        "OnlyFans","Fansly","SubscribeStar","Boosty","DLsite","Discord")
    private fun pref(a:Activity)=a.getSharedPreferences("asterion_creator_archive_ui",Activity.MODE_PRIVATE)
    private fun openUrl(a:Activity,url:String) {
        runCatching{a.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}
            .onFailure{Toast.makeText(a,"No browser available",Toast.LENGTH_LONG).show()}
    }
    private fun savedResults(a:Activity):List<ArchiveCreator> = runCatching {
        val raw=pref(a).getString("results","[]")
        val arr=JSONArray(raw)
        (0 until minOf(arr.length(),60)).mapNotNull { i ->
            val row=arr.optJSONObject(i)?:return@mapNotNull null
            val url=row.optString("url")
            CreatorArchives.parseCreatorUrl(url)?.copy(name=row.optString("name"))
        }
    }.getOrDefault(emptyList())
    private fun remember(a:Activity,query:String,creators:List<ArchiveCreator>) {
        val arr=JSONArray()
        creators.take(60).forEach{
            arr.put(JSONObject().put("url",it.url).put("name",it.name))
        }
        pref(a).edit().putString("query",query).putString("results",arr.toString()).apply()
    }

    fun render(a:Activity,body:LinearLayout,section:ArchiveSection=ArchiveSection.ARTWORK) {
        val ui=NocturneDesign
        val directory=section==ArchiveSection.ALL
        val heading=ui.card(a)
        heading.addView(ui.text(a,if(directory)"Creators" else section.label.uppercase()+" · CREATOR SOURCES",19f,ui.white,true),ui.lp(a,5))
        if(!directory)heading.addView(ui.text(a,
            "Search public archives for Patreon, FANBOX, Fantia, Gumroad, OnlyFans, Fansly and other creator posts. " +
            "Search results are filtered to "+section.label+" file types. Preview availability and original-file access vary by source.",
            12f,ui.secondary),ui.lp(a,10))
        val query=EditText(a).apply{
            hint="Creator name, handle, or profile URL"
            setText(pref(a).getString("query","").orEmpty())
            setSingleLine(true);imeOptions=EditorInfo.IME_ACTION_SEARCH
            textSize=14f;setTextColor(ui.white);setHintTextColor(ui.subdued)
            background=ui.shape(a,ui.raised,11)
            setPadding(ui.px(a,12),ui.px(a,10),ui.px(a,12),ui.px(a,10))
        }
        heading.addView(query,ui.lp(a,8))
        heading.addView(ui.text(a,"Platform filter",12f,ui.secondary),ui.lp(a,7))
        val filter=Spinner(a)
        filter.adapter=ArrayAdapter(a,android.R.layout.simple_spinner_dropdown_item,services)
        filter.setSelection(pref(a).getInt("platform",0).coerceIn(0,services.lastIndex))
        heading.addView(filter,ui.lp(a,7))
        val status=ui.text(a,"",12f,ui.secondary)
        val results=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        val saved=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        val posts=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        lateinit var openCreator:(ArchiveCreator,Long)->Unit
        var searchWork=LatestSuggestionWork()
        var postsWork=LatestSuggestionWork()
        var lastCreators=savedResults(a)
        var selectedCreator:String?=null
        var backRegistered=false
        var detached=false
        val back=object:androidx.activity.OnBackPressedCallback(false){
            override fun handleOnBackPressed(){
                postsWork.close();postsWork=LatestSuggestionWork()
                selectedCreator=null;isEnabled=false
                posts.removeAllViews();posts.visibility=android.view.View.GONE
                results.visibility=android.view.View.VISIBLE;saved.visibility=android.view.View.VISIBLE
                status.text=""
            }
        }
        fun registerBack(){
            if(!backRegistered){
                (a as? androidx.activity.OnBackPressedDispatcherOwner)?.onBackPressedDispatcher?.addCallback(back)
                backRegistered=true
            }
        }
        body.addOnAttachStateChangeListener(object:android.view.View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(view:android.view.View){
                if(detached){searchWork=LatestSuggestionWork();postsWork=LatestSuggestionWork();detached=false}
                registerBack()
            }
            override fun onViewDetachedFromWindow(view:android.view.View){
                detached=true;searchWork.close();postsWork.close();back.remove();backRegistered=false
            }
        })
        if(body.isAttachedToWindow)registerBack()

        fun queue(items:List<ArchivePost>,completePost:Boolean=false) {
            val selected=items.map{ArchiveContent.filtered(section,it)}.filter{it.files.isNotEmpty()}
            if(!AppPower.enabled(a)){status.text="Downloads are paused";return}
            status.text="Queuing selected originals…"
            thread(name="asterion-selected-creator-post"){
                val result=runCatching{
                    if(completePost)CreatorArchiveDownloads.enqueue(a.applicationContext,selected,selected.sumOf{it.files.size})
                    else CreatorArchiveDownloads.enqueue(a.applicationContext,selected)
                }
                a.runOnUiThread{
                    if(a.isFinishing||a.isDestroyed||!body.isAttachedToWindow)return@runOnUiThread
                    status.text=result.fold({outcome->
                        buildList{
                            add("${outcome.queued} queued for TeraBox")
                            if(outcome.skipped>0)add("${outcome.skipped} already tracked")
                            if(outcome.deferred>0)add("${outcome.deferred} more on this page")
                            if(outcome.failed>0)add("${outcome.failed} unavailable")
                        }.joinToString(" · ")
                    },{it.message?:"Originals could not be queued"})
                }
            }
        }

        fun change(message:String,refresh:()->Unit,work:(android.content.Context)->Unit){
            status.text="Saving your choice…"
            edit(a,body,work){ok->
                refresh()
                status.text=if(ok)message else "Could not confirm that change. Check Saved creators and retry."
            }
        }
        fun renderSaved() {
            saved.removeAllViews()
            val watches=CreatorArchiveStore.list(a)
            saved.addView(ui.text(a,"SAVED CREATORS (${watches.size})",16f,ui.white,true),ui.lp(a,7))
            if(watches.isEmpty()){
                saved.addView(ui.text(a,"No saved creators yet.",12f,ui.secondary),ui.lp(a,5))
            }
            watches.forEach{creator->
                val c=ui.card(a)
                c.addView(ui.text(a,creator.name,15f,ui.white,true),ui.lp(a,4))
                c.addView(ui.text(a,"${creator.host.title} · ${creator.service}",12f,ui.secondary),ui.lp(a,5))
                c.addView(ui.text(a,CreatorArchiveScheduler.status(a,creator).take(170),
                    11f,ui.secondary),ui.lp(a,5))
                val toggle=Switch(a).apply {
                    text="Queue new originals automatically"
                    setTextColor(ui.white)
                    isChecked=CreatorArchiveScheduler.enabled(a,creator)
                    setOnCheckedChangeListener{_,checked->
                        isEnabled=false
                        change(if(checked)"New originals enabled" else "New originals paused",::renderSaved){
                            CreatorArchiveScheduler.enable(it,creator,checked)
                        }
                    }
                }
                c.addView(toggle,ui.lp(a,5))
                c.addView(Switch(a).apply{
                    text="Queue older originals automatically"
                    setTextColor(ui.white)
                    isChecked=CreatorArchiveScheduler.older(a,creator)
                    setOnCheckedChangeListener{_,checked->
                        isEnabled=false
                        change(if(checked)"Older originals enabled" else "Older originals paused",::renderSaved){
                            CreatorArchiveScheduler.enableOlder(it,creator,checked)
                        }
                    }
                },ui.lp(a,5))
                val progress=ui.text(a,"",11f,ui.secondary)
                val sync=ui.action(a,"Queue latest originals",true){}
                sync.setOnClickListener{
                    sync.isEnabled=false;progress.text="Checking saved source preferences…"
                    CreatorArchiveScheduler.scanNow(a.applicationContext,creator){message->
                        a.runOnUiThread{
                            if(!a.isFinishing&&!a.isDestroyed&&c.isAttachedToWindow){
                                sync.isEnabled=true;progress.text=message
                            }
                        }
                    }
                }
                c.addView(sync,ui.lp(a,7))
                c.addView(ui.action(a,"Backfill this creator",false){
                    progress.text="Requesting older originals for this creator…"
                    CreatorArchiveScheduler.backfill(a.applicationContext,creator){message->
                        a.runOnUiThread{
                            if(!a.isFinishing&&!a.isDestroyed&&c.isAttachedToWindow)
                                progress.text=message
                        }
                    }
                },ui.lp(a,6))
                c.addView(ui.action(a,"Stop manual requests",false){
                    change("Stopped outstanding requests. Saved originals remain in Downloads.",::renderSaved){
                        CreatorArchiveScheduler.stopRequests(it,creator)
                    }
                },ui.lp(a,6))
                c.addView(progress,ui.lp(a,4))
                CreatorArchiveScheduler.reviewOffset(a,creator)?.let{offset->
                    c.addView(ui.action(a,"Review attachment formats · page "+(offset/50L+1),false){
                        openCreator(creator,offset)
                    },ui.lp(a,6))
                }
                c.addView(ui.action(a,"View posts",true){openCreator(creator,0)},ui.lp(a,7))
                c.addView(ui.action(a,"Unfollow",false){
                    change("Unfollowed. Saved originals were kept.",::renderSaved){
                        CreatorArchiveStore.set(it,creator,false)
                    }
                },ui.lp(a,6))
                ui.appendTwoColumn(saved,c)
            }
        }

        fun showCreators(creators:List<ArchiveCreator>){
            results.removeAllViews()
            val selected=services[filter.selectedItemPosition.coerceIn(0,services.lastIndex)]
            val filtered=if(selected=="All")creators else creators.filter{
                it.service.equals(selected,true)
            }
            results.addView(ui.text(a,"Creator matches (${filtered.size})",16f,ui.white,true),ui.lp(a,7))
            filtered.forEach{creator->
                val c=ui.card(a)
                c.addView(ui.text(a,creator.name,15f,ui.white,true),ui.lp(a,4))
                c.addView(ui.text(a,"${creator.host.title} · ${creator.service}",
                    12f,ui.secondary),ui.lp(a,5))
                CreatorArchiveScheduler.reviewOffset(a,creator)?.let{offset->
                    c.addView(ui.action(a,"Review attachment formats · page "+(offset/50L+1),false){
                        openCreator(creator,offset)
                    },ui.lp(a,6))
                }
                c.addView(ui.action(a,"View posts",true){openCreator(creator,0)},ui.lp(a,7))
                c.addView(ui.action(a,"Follow",false){
                    change("Saved "+creator.name+". Choose new or older originals in Saved creators.",::renderSaved){
                        CreatorArchiveStore.set(it,creator,true)
                    }
                },ui.lp(a,5))
                ui.appendTwoColumn(results,c)
            }
        }

        openCreator={creator,offset->
            selectedCreator=creator.url;back.isEnabled=true
            results.visibility=android.view.View.GONE;saved.visibility=android.view.View.GONE
            posts.visibility=android.view.View.VISIBLE;posts.removeAllViews()
            posts.addView(ui.action(a,"Back to creators",false){back.handleOnBackPressed()},ui.lp(a,5))
            status.text="Loading ${creator.name} · page ${offset/50+1}…"
            val requestWork=postsWork
            requestWork.submit({CreatorArchives.page(creator,offset)}){token,outcome->
                a.runOnUiThread{
                    if(postsWork!==requestWork||!requestWork.isCurrent(token)||selectedCreator!=creator.url||a.isFinishing||a.isDestroyed||!body.isAttachedToWindow)
                        return@runOnUiThread
                    outcome.onFailure {
                        status.text="${creator.host.title} unavailable: ${it.message ?: "Unknown error"}"
                        posts.addView(ui.action(a,"Retry this page",true){openCreator(creator,offset)},ui.lp(a,7))
                        if(!directory)posts.addView(ui.action(a,"OPEN ORIGINAL ARCHIVE PAGE",false){
                            openUrl(a,creator.url)
                        },ui.lp(a,7))
                    }.onSuccess{result->
                        val page=result.posts
                        status.text=if(result.incomplete)
                            "${page.size} posts available. Some rows or files were not verified. Retry this page."
                            else "${page.size} posts checked · ${creator.host.title} · offset $offset"
                        val header=ui.card(a)
                        header.addView(ui.text(a,creator.name,19f,ui.white,true),ui.lp(a,5))
                        header.addView(ui.text(a,creator.host.title+" · "+creator.service+" · "+creator.id,
                            12f,ui.secondary),ui.lp(a,6))
                        if(!directory)header.addView(ui.action(a,"OPEN IN BROWSER",false){openUrl(a,creator.url)},ui.lp(a,5))
                        if(result.incomplete)header.addView(ui.action(a,"Retry incomplete page",false){
                            openCreator(creator,offset)
                        },ui.lp(a,5))
                        if(offset>0)header.addView(ui.action(a,"Previous page",false){openCreator(creator,(offset-50).coerceAtLeast(0))},ui.lp(a,5))
                        header.addView(ui.action(a,"Follow creator",false){
                            change("Creator saved. Choose automatic updates in Saved creators.",::renderSaved){
                                CreatorArchiveStore.set(it,creator,true)
                            }
                        },ui.lp(a,5))
                        posts.addView(header,ui.lp(a,8))
                        if(page.isEmpty())posts.addView(ui.text(a,
                            "No posts returned on this page. This may be an empty archive or an incomplete upstream import.",
                            12f,ui.secondary),ui.lp(a,7))
                        else{
                            posts.addView(ui.action(a,"Queue next 40 files",true){
                                queue(page)
                            },ui.lp(a,10))
                            page.map{it to ArchiveContent.filtered(section,it)}.filter{it.second.files.isNotEmpty()}.forEach{(original,post)->
                                val card=ui.card(a)
                                ArchiveContent.preview(original)?.let{url->
                                    val thumbnail=ImageView(a).apply{
                                        scaleType=ImageView.ScaleType.CENTER_CROP
                                        setBackgroundColor(ui.raised)
                                    }
                                    card.addView(thumbnail,LinearLayout.LayoutParams(-1,ui.px(a,172)))
                                    RemoteImageLoader.load(a,thumbnail,url,post.url)
                                }
                                card.addView(ui.text(a,post.title,15f,ui.white,true),ui.lp(a,4))
                                card.addView(ui.text(a,
                                    (post.published.take(10).ifBlank{"Undated"})+
                                    " · ${post.files.size} files",12f,ui.secondary),ui.lp(a,5))
                                post.files.take(3).forEach{file->
                                    card.addView(ui.text(a,file.title.take(80),11f,ui.secondary),ui.lp(a,3))
                                }
                                card.addView(ui.action(a,"Acquire post",true){queue(listOf(post),completePost=true)},ui.lp(a,7))
                                if(!directory)card.addView(ui.action(a,"OPEN POST",false){openUrl(a,post.url)},ui.lp(a,5))
                                posts.addView(card,ui.lp(a,8))
                            }
                            if(!result.incomplete)result.advance(offset)?.let{next->
                                posts.addView(ui.action(a,"Next page",true){
                                    openCreator(creator,next)
                                },ui.lp(a,12))
                            }
                        }
                    }
                }
            }
        }

        filter.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
            override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:android.view.View?,position:Int,id:Long){
                if(lastCreators.isNotEmpty())showCreators(lastCreators)
            }
            override fun onNothingSelected(parent:android.widget.AdapterView<*>?)=Unit
        }
        fun search(){
            val name=query.text.toString().trim()
            if(name.length !in 2..150){
                status.text="Enter a creator name or profile URL"
            }else{
                back.handleOnBackPressed()
                pref(a).edit().putInt("platform",filter.selectedItemPosition).apply()
                status.text="Looking up creators…"
                results.removeAllViews();posts.removeAllViews()
                lastCreators=emptyList()
                val requestWork=searchWork
                requestWork.submit({CreatorArchives.search(name)}){token,outcome->
                    a.runOnUiThread {
                        if(searchWork!==requestWork||!requestWork.isCurrent(token)||a.isFinishing||a.isDestroyed||
                            !body.isAttachedToWindow)return@runOnUiThread
                        outcome.onSuccess{
                            remember(a,name,it.creators)
                            lastCreators=it.creators
                            status.text=when{
                                it.errors.isEmpty()->""
                                it.checked==0->"Creator sources are temporarily unavailable"
                                else->"Some creator sources are temporarily unavailable"
                            }
                            showCreators(it.creators)
                        }.onFailure {
                            status.text="Creator search failed: ${it.message ?: "Unknown error"}"
                        }
                    }
                }
            }
        }
        query.setOnEditorActionListener{_,action,_->
            if(action==EditorInfo.IME_ACTION_SEARCH){search();true}else false
        }
        heading.addView(ui.action(a,"Search creators",true){search()},ui.lp(a,10))
        heading.addView(status,ui.lp(a,9))
        body.addView(heading,ui.lp(a,10))
        body.addView(posts,ui.lp(a,8))
        body.addView(results,ui.lp(a,8))
        body.addView(saved,ui.lp(a,8))
        if(lastCreators.isNotEmpty())showCreators(lastCreators)
        renderSaved()
    }
}
