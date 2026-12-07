package com.azrael.pixivdumpsync

import android.app.Activity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.Switch
import android.content.Intent

/** One visible, category-specific native torrent workflow across the main app. */
object TorrentSearchUi {
    fun render(a:Activity,body:LinearLayout,area:TorrentArea,
               refresh:()->Unit){
        val ui=NocturneDesign
        val name=when(area){TorrentArea.GAMES->"GAMES";TorrentArea.BOOKS->"BOOKS";TorrentArea.ADULT->"ADULT VIDEOS & IMAGE GALLERIES"}
        val card=ui.card(a)
        card.addView(ui.text(a,"Find a release · "+name,17f,ui.white,true),ui.lp(a,3))
        card.addView(ui.text(a,"Search by title, then choose the actual files.",12f,ui.secondary),ui.lp(a,5))
        TorrentSafetyGate.assess(a).takeUnless{it.allowed}?.let{guard->
            card.addView(ui.text(a,
                "Transfers paused · "+guard.reason,
                12f,ui.danger),ui.lp(a,7))
            // Index search and cached metadata remain available; this only
            // prevents unsafe native peer/JNI work until conditions improve.
        }
        val pref=a.getSharedPreferences("asterion_torrent_search",0)
        val field=EditText(a).apply{
            hint="Name / title / keywords"
            setSingleLine(true)
            setText(pref.getString(area.name+"_query",""))
            setTextColor(ui.white);setHintTextColor(ui.secondary)
            textSize=15f
        }
        card.addView(field,ui.lp(a,7))
        val status=ui.text(a,"No torrent transfer started",12f,ui.secondary)
        var magnetOpen=pref.getBoolean(area.name+"_magnet_open",false)
        val importBody=LinearLayout(a).apply{
            orientation=LinearLayout.VERTICAL
            visibility=if(magnetOpen)android.view.View.VISIBLE else android.view.View.GONE
        }
        fun importLabel()=if(magnetOpen)"Hide magnet / .torrent import" else "Import a magnet / .torrent link"
        val importToggle=ui.action(a,importLabel(),false){}
        importToggle.setOnClickListener{
            magnetOpen=!magnetOpen
            pref.edit().putBoolean(area.name+"_magnet_open",magnetOpen).apply()
            importToggle.text=importLabel()
            importBody.visibility=if(magnetOpen)android.view.View.VISIBLE else android.view.View.GONE
        }
        card.addView(importToggle,ui.lp(a,7));card.addView(importBody,ui.lp(a,6))
        run{
            val magnet=EditText(a).apply{
                hint="Paste magnet or direct .torrent URL"
                setSingleLine(true);setTextColor(ui.white)
                setHintTextColor(ui.secondary);textSize=14f
            }
            importBody.addView(magnet,ui.lp(a,6))
            importBody.addView(ui.action(a,"SELECT FILES FROM LINK",false){
                val value=magnet.text.toString().trim()
                if(!value.startsWith("magnet:?xt=urn:",true) &&
                    !(SearchRanking.validUrl(value) &&
                        value.substringBefore('?').endsWith(".torrent",true))){
                    status.text="Enter a magnet or direct .torrent URL"
                    return@action
                }
                ResourceDownloads.inspectTorrent(a,value,when(area){
                    TorrentArea.GAMES->"Games"
                    TorrentArea.BOOKS->"Books"
                    TorrentArea.ADULT->"Videos"
                }){message->if(status.isAttachedToWindow)status.text=message}
            },ui.lp(a,6))
        }
        // Metadata-only direct import is useful when a public magnet cache
        // has no descriptor and peer metadata would enter the native torrent
        // engine's device-safety hold. This opens Android's own file picker;
        // it does not transfer any pieces until files are selected.
        card.addView(ui.action(a,"PREVIEW LOCAL .TORRENT FILE",false){
            a.getSharedPreferences("asterion_torrent_search",0).edit()
                .putString("local_torrent_target_folder",when(area){
                    TorrentArea.GAMES->"Games"
                    TorrentArea.BOOKS->"Books"
                    TorrentArea.ADULT->"Videos"
                }).apply()
            a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
                type="*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_MIME_TYPES,arrayOf(
                    "application/x-bittorrent","application/octet-stream"))
            },5222)
        },ui.lp(a,7))
        val results=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        val records=ArrayList<CatalogHit>()
        val searchWork=LatestSuggestionWork()
        val metadataWork=LatestSuggestionWork()
        body.addOnAttachStateChangeListener(object:android.view.View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(view:android.view.View)=Unit
            override fun onViewDetachedFromWindow(view:android.view.View){searchWork.close();metadataWork.close()}
        })
        var visibleCount=40
        var galleriesOnly=area==TorrentArea.ADULT &&
            pref.getBoolean("photo_galleries_only",false)
        fun draw(){
            results.removeAllViews()
            val shown=if(galleriesOnly)records.filter{
                TorrentGalleryClassifier.likelyGallery(it.title,it.details)
            }else records.toList()
            if(galleriesOnly && shown.isEmpty() && records.isNotEmpty())
                results.addView(ui.text(a,
                    "No photo galleries identifiable in these indexed releases. "+
                        "Try a creator, album title or gallery-specific keywords.",
                    12f,ui.secondary),ui.lp(a,7))
            for(hit in shown.take(visibleCount)){
                val item=ui.card(a,11)
                val details=LinearLayout(a).apply{
                    orientation=LinearLayout.VERTICAL
                }
                details.addView(ui.text(a,hit.title,14f,ui.white,true).apply{
                    maxLines=Int.MAX_VALUE
                    ellipsize=null
                })
                details.addView(ui.text(a,hit.source+" · "+hit.details,
                    11f,ui.secondary),ui.lp(a,4))
                hit.coverUrl.takeIf{it.isNotBlank() &&
                    SearchRanking.validUrl(it)}?.let{cover->
                    val preview=android.widget.ImageView(a).apply{
                        scaleType=android.widget.ImageView.ScaleType.CENTER_INSIDE
                        setImageResource(R.drawable.ic_source_video)
                    }
                    preview.contentDescription=hit.title
                    item.addView(preview,LinearLayout.LayoutParams(-1,ui.px(a,132)))
                    val referer=runCatching{
                        java.net.URI(cover).let{
                            it.scheme+"://"+it.host+"/"
                        }
                    }.getOrDefault("https://www.asterion.local/")
                    RemoteImageLoader.load(a,preview,cover,referer)
                }
                item.addView(details,ui.lp(a,7))
                item.addView(ui.action(a,"CHECK FILES",false){
                    status.text="Resolving selected release"
                    ResourceDownloads.inspectTorrent(a,hit.url,when(area){
                        TorrentArea.GAMES->"Games"
                        TorrentArea.BOOKS->"Books"
                        TorrentArea.ADULT->"Videos"
                    }){message->if(status.isAttachedToWindow)status.text=message}
                },ui.lp(a,7))
                // Release identity and file-selection action must remain
                // legible even when the real source has no cover.
                results.addView(item,ui.lp(a,7))
            }
            if(shown.size>visibleCount){
                results.addView(ui.action(a,
                    "SHOW MORE MATCHES · "+(shown.size-visibleCount),false){
                    visibleCount=(visibleCount+40).coerceAtMost(shown.size)
                    draw()
                },ui.lp(a,7))
            }
        }
        if(area==TorrentArea.ADULT){
            card.addView(Switch(a).apply{
                text="Only photo / cosplay gallery torrents"
                textSize=13f
                setTextColor(ui.white)
                isChecked=galleriesOnly
                setOnCheckedChangeListener{_,enabled->
                    galleriesOnly=enabled
                    pref.edit().putBoolean("photo_galleries_only",enabled).apply()
                    visibleCount=40
                    draw()
                }
            },ui.lp(a,7))
        }
        card.addView(ui.action(a,"SEARCH "+name+" TORRENTS",true){
            val term=field.text.toString().trim()
            if(term.length<2){Toast.makeText(a,"Enter a title",Toast.LENGTH_LONG).show();return@action}
            pref.edit().putString(area.name+"_query",term).apply()
            status.text="Searching available torrent libraries…"
            records.clear();visibleCount=40;draw()
            searchWork.submit({MultiTorrentSearch.search(term,area)}){ticket,response->
                a.runOnUiThread{
                    if(a.isDestroyed || a.isFinishing ||
                        !searchWork.isCurrent(ticket) ||
                        !results.isAttachedToWindow)return@runOnUiThread
                    response.onSuccess{(hits,errors)->
                        records+=hits.filter{
                            SearchExactness.matches(term,it.title)
                        }
                        val galleries=records.count{
                            TorrentGalleryClassifier.likelyGallery(it.title,it.details)
                        }
                        status.text=records.size.toString()+" indexed releases"+
                            (if(area==TorrentArea.ADULT)
                                " · "+galleries+" identified photo galleries"
                            else "")+
                            (if(errors.isEmpty())"" else
                                "\nUnavailable: "+
                                    errors.take(2).joinToString(" | ").take(160))
                        draw()
                    }.onFailure{
                        status.text="Torrent search unavailable: "+
                            (it.message?:"Network error").take(180)
                    }
                }
            }
        },ui.lp(a,9))
        card.addView(status,ui.lp(a,8))
        card.addView(ui.action(a,"VIEW TRANSFERS",false){
            TorrentTransfers.showQueue(a)
        },ui.lp(a,7))
        body.addView(card,ui.lp(a,12))
        body.addView(results,ui.lp(a,8))
        val registered=TorrentFeedDb(a).use{it.status()}
        val shown=when(area){
            TorrentArea.GAMES->registered.filter{it.source=="NYAA_MIRROR"}
            TorrentArea.ADULT->registered.filter{it.source in setOf("ONEJAV","SUKEBEI","XXXCLUB")}
            TorrentArea.BOOKS->emptyList()
        }
        val settings=a.getSharedPreferences("asterion_torrent_source_ui",0)
        var sourcesOpen=settings.getBoolean("sources_"+area.name,false)
        val sourceContainer=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        lateinit var drawSources:()->Unit
        if(shown.isNotEmpty()){
            val issues=shown.count{!it.error.isNullOrBlank()}
            fun sourceLabel()=if(sourcesOpen)"Hide sources & backfill" else "Sources & backfill · "+shown.size+
                (if(issues>0)" · "+issues+" issues" else "")
            val sourceToggle=ui.action(a,sourceLabel(),false){}
            sourceToggle.setOnClickListener{
                sourcesOpen=!sourcesOpen
                settings.edit().putBoolean("sources_"+area.name,sourcesOpen).apply()
                sourceToggle.text=sourceLabel();drawSources()
            }
            body.addView(sourceToggle,ui.lp(a,8))
        }
        body.addView(sourceContainer,ui.lp(a,5))
        drawSources={
        sourceContainer.removeAllViews()
        if(sourcesOpen)for(feed in shown){
            val home=TorrentFeedParser.home(feed.source)
            val friendly=when(feed.source){
                "SUKEBEI"->"Sukebei"
                "ONEJAV"->"OneJAV"
                "XXXCLUB"->"XXXClub"
                else->"Nyaa"
            }
            val busy=TorrentSourceBackfill.isRunning(feed.source)
            val shell=ui.card(a,11)
            val heading=ui.row(a)
            val names=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
            names.addView(ui.text(a,friendly,15f,ui.white,true))
            names.addView(ui.text(a,
                feed.count.toString()+" indexed releases · "+
                    when{
                        busy->"Backfill running"
                        !feed.error.isNullOrBlank()->"Source error"
                        feed.lastCheck==0L->"Not checked"
                        feed.cursor!=null->"History available"
                        else->"History checked"
                    },11f,if(feed.error!=null)ui.danger else ui.secondary),
                ui.lp(a,3))
            heading.addView(names,LinearLayout.LayoutParams(0,-2,1f))
            heading.addView(Switch(a).apply{
                text="Sync"
                setTextColor(ui.white);textSize=12f
                isChecked=SiteControls.sync(a,home)
                setOnCheckedChangeListener{_,enabled->
                    SiteControls.setSync(a,home,enabled)
                    if(enabled)TorrentSourceBackfill.ensure(a.applicationContext)
                }
            })
            shell.addView(heading)
            val commands=ui.row(a)
            val backfill=ui.action(a,if(busy)"Stop" else "Backfill",!busy){}
            val updateBackfill=object:Runnable{
                override fun run(){
                    if(!backfill.isAttachedToWindow)return
                    val running=TorrentSourceBackfill.isRunning(feed.source)
                    backfill.text=if(running)"Stop" else "Backfill"
                    if(running)backfill.postDelayed(this,1500L)
                }
            }
            backfill.setOnClickListener{
                if(TorrentSourceBackfill.isRunning(feed.source)){
                    status.text=if(TorrentSourceBackfill.stopSite(feed.source))"Stopping after the current request" else "Source is already stopped"
                }else if(!AppPower.enabled(a)){
                    status.text="Resume downloads before starting backfill"
                    return@setOnClickListener
                }else{
                    status.text=if(TorrentSourceBackfill.startSite(a.applicationContext,feed.source))
                        "$friendly history check started" else "Source is already running or unavailable"
                }
                backfill.removeCallbacks(updateBackfill);backfill.post(updateBackfill)
            }
            backfill.addOnAttachStateChangeListener(object:android.view.View.OnAttachStateChangeListener{
                override fun onViewAttachedToWindow(view:android.view.View){backfill.post(updateBackfill)}
                override fun onViewDetachedFromWindow(view:android.view.View){backfill.removeCallbacks(updateBackfill)}
            })
            commands.addView(backfill,LinearLayout.LayoutParams(0,-2,1f))
            val expanded=settings.getBoolean("open_"+feed.source,false)
            commands.addView(ui.action(a,if(expanded)"HIDE RESULTS" else "RESULTS",false){
                settings.edit().putBoolean("open_"+feed.source,!expanded).apply()
                drawSources()
            },LinearLayout.LayoutParams(0,-2,1f).apply{
                leftMargin=ui.px(a,7)
            })
            shell.addView(commands,ui.lp(a,7))
            if(!feed.error.isNullOrBlank())
                shell.addView(ui.text(a,
                    "Last source error: "+feed.error.take(120),11f,ui.danger),
                    ui.lp(a,6))
            if(expanded){
                val indexed=TorrentFeedDb(a).use{it.discovered(feed.source,30)}
                if(indexed.isEmpty()){
                    shell.addView(ui.text(a,"No torrent releases indexed from this source yet.",
                        12f,ui.secondary),ui.lp(a,8))
                }
                for(item in indexed){
                    val result=ui.row(a).apply{
                        gravity=android.view.Gravity.CENTER_VERTICAL
                    }
                    val details=LinearLayout(a).apply{
                        orientation=LinearLayout.VERTICAL
                    }
                    details.addView(ui.text(a,item.title.take(100),12f,ui.white,true)
                        .apply{maxLines=2})
                    details.addView(ui.text(a,
                        "Indexed only · select files to download",
                        10f,ui.secondary),ui.lp(a,3))
                    result.addView(details,LinearLayout.LayoutParams(0,-2,1f))
                    result.addView(ui.action(a,"FILES",false){
                        status.text="Resolving torrent file metadata"
                        metadataWork.submit({
                            item.download?:TorrentSourceBackfill.resolve(a.applicationContext,item.page)
                        }){ticket,target->
                            a.runOnUiThread{
                                if(a.isDestroyed||a.isFinishing||!metadataWork.isCurrent(ticket)||!result.isAttachedToWindow)return@runOnUiThread
                                target.onSuccess{link->
                                    if(link.isNullOrBlank())
                                        status.text="No accessible torrent file in this release"
                                    else ResourceDownloads.inspectTorrent(a,link,
                                        if(area==TorrentArea.ADULT)"Videos" else "Games"){message->
                                            if(status.isAttachedToWindow)status.text=message
                                        }
                                }.onFailure{status.text="Torrent unavailable: "+it.message}
                            }
                        }
                    },LinearLayout.LayoutParams(-2,-2).apply{leftMargin=ui.px(a,5)})
                    shell.addView(result,ui.lp(a,7))
                }
            }
            sourceContainer.addView(shell,ui.lp(a,8))
        }
        }
        drawSources()
    }
}
