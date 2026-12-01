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
        lateinit var openCreator:(ArchiveCreator,Int)->Unit
        var runningSearch:Thread?=null
        val searchVersion=java.util.concurrent.atomic.AtomicInteger()
        var lastCreators=savedResults(a)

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
                    text="Automatic updates"
                    setTextColor(ui.white)
                    isChecked=CreatorArchiveScheduler.enabled(a,creator)
                    setOnCheckedChangeListener{_,checked->
                        CreatorArchiveScheduler.enable(a,creator,checked)
                    }
                }
                c.addView(toggle,ui.lp(a,5))
                c.addView(ui.action(a,"SYNC NEW + CONTINUE BACKFILL",true){
                    CreatorArchiveScheduler.scanNow(a)
                    status.text="Background sync requested; reopen this page for latest status"
                },ui.lp(a,7))
                c.addView(ui.action(a,"CHECK NEW POSTS",true){openCreator(creator,0)},ui.lp(a,7))
                c.addView(ui.action(a,"REMOVE SAVED CREATOR",false){
                    CreatorArchiveStore.set(a,creator,false)
                    renderSaved()
                },ui.lp(a,6))
                saved.addView(c,ui.lp(a,8))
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
                c.addView(ui.action(a,"View posts",true){openCreator(creator,0)},ui.lp(a,7))
                c.addView(ui.action(a,"Follow",false){
                    CreatorArchiveStore.set(a,creator,true)
                    renderSaved()
                    status.text="Saved "+creator.name+"; periodic updates scheduled."
                },ui.lp(a,5))
                results.addView(c,ui.lp(a,8))
            }
        }

        openCreator={creator,offset->
            posts.removeAllViews()
            status.text="Loading ${creator.host.title} ${creator.service} posts at offset $offset…"
            thread(name="asterion-archive-posts") {
                val outcome=runCatching{CreatorArchives.posts(creator,offset)}
                a.runOnUiThread{
                    outcome.onFailure {
                        status.text="${creator.host.title} unavailable: ${it.message ?: "Unknown error"}"
                        if(!directory)posts.addView(ui.action(a,"OPEN ORIGINAL ARCHIVE PAGE",false){
                            openUrl(a,creator.url)
                        },ui.lp(a,7))
                    }.onSuccess{page->
                        status.text="${page.size} posts checked · ${creator.host.title} · offset $offset"
                        val header=ui.card(a)
                        header.addView(ui.text(a,creator.name,19f,ui.white,true),ui.lp(a,5))
                        header.addView(ui.text(a,creator.host.title+" · "+creator.service+" · "+creator.id,
                            12f,ui.secondary),ui.lp(a,6))
                        if(!directory)header.addView(ui.action(a,"OPEN IN BROWSER",false){openUrl(a,creator.url)},ui.lp(a,5))
                        header.addView(ui.action(a,"SAVE CREATOR",false){
                            CreatorArchiveStore.set(a,creator,true);renderSaved()
                        },ui.lp(a,5))
                        posts.addView(header,ui.lp(a,8))
                        if(page.isEmpty())posts.addView(ui.text(a,
                            "No posts returned on this page. This may be an empty archive or an incomplete upstream import.",
                            12f,ui.secondary),ui.lp(a,7))
                        else{
                            posts.addView(ui.action(a,"QUEUE NEXT 40 UNQUEUED FILES · REPEAT TO COMPLETE PAGE",true){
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
                            if(page.size>=50 && offset<50000)posts.addView(
                                ui.action(a,"BACKFILL · NEXT 50 POSTS",true){
                                    openCreator(creator,offset+50)
                                },ui.lp(a,12))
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
                val version=searchVersion.incrementAndGet()
                runningSearch?.interrupt()
                pref(a).edit().putInt("platform",filter.selectedItemPosition).apply()
                status.text="Looking up creators…"
                results.removeAllViews();posts.removeAllViews()
                lastCreators=emptyList()
                runningSearch=thread(name="asterion-creator-search") {
                    val outcome=runCatching{CreatorArchives.search(name)}
                    a.runOnUiThread {
                        if(version!=searchVersion.get()||a.isFinishing||a.isDestroyed||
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
