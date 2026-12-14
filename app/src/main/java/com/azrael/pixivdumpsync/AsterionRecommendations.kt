package com.azrael.pixivdumpsync

import android.app.Activity
import android.net.Uri
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import android.view.View
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.lang.ref.WeakReference

/** Persistent opt-in creator suggestions using real creator index records and preview attachments. */
object AsterionRecommendations {
    private val ui by lazy { NocturneDesign }
    private val previews=ThreadPoolExecutor(2,2,0L,TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(60),ThreadPoolExecutor.DiscardPolicy())
    private data class MetadataSnapshot(val links:List<CrossPlatformProfile>,val names:List<String>,
        val unavailable:Boolean,val saved:Set<String>,val prior:List<ArchiveCreator>)
    private fun pref(a:Activity)=a.getSharedPreferences("asterion_recommendations",0)
    private fun words(value:String):Set<String> = CreatorNameTokens.words(value)
    private fun score(seed:List<String>,name:String):Int{
        val tokens=words(name)
        if(tokens.isEmpty())return 0
        return seed.maxOfOrNull{
            val known=words(it)
            val intersection=known.intersect(tokens).size
            if(intersection==0)0 else intersection*100/(known.union(tokens).size.coerceAtLeast(1))
        }?:0
    }
    internal fun rankCreators(queries:List<String>,savedUrls:Set<String>,items:List<ArchiveCreator>):List<ArchiveCreator> =
        items.distinctBy{it.url}.filter{it.url !in savedUrls}
            .sortedWith(compareByDescending<ArchiveCreator>{creator->
                queries.any{CreatorArchives.exactCreator(it,creator.name,creator.id)}
            }.thenByDescending{score(queries,it.name)}.thenBy{it.name.lowercase(Locale.ROOT)}).take(30)
    private fun save(a:Activity,results:List<ArchiveCreator>){
        val arr=JSONArray()
        for(creator in results.take(50))arr.put(JSONObject().apply{
            put("url",creator.url);put("name",creator.name)
        })
        pref(a).edit().putString("results",arr.toString()).apply()
    }
    private fun existing(a:Activity):List<ArchiveCreator> = runCatching{
        val arr=JSONArray(pref(a).getString("results","[]"))
        (0 until arr.length()).mapNotNull{i->
            val row=arr.optJSONObject(i)?:return@mapNotNull null
            CreatorArchives.parseCreatorUrl(row.optString("url"))
                ?.copy(name=row.optString("name"))
        }
    }.getOrDefault(emptyList())
    private fun preview(a:Activity,creator:ArchiveCreator,image:ImageView){
        image.setImageResource(R.drawable.ic_source_creator)
        image.tag=creator.url
        image.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(view:View){}
            override fun onViewDetachedFromWindow(view:View){view.tag=null}
        })
        val target=WeakReference(image)
        val activity=WeakReference(a)
        previews.execute{
            if(target.get()?.tag!=creator.url)return@execute
            val url=runCatching{
                CreatorArchives.posts(creator,0).asSequence().flatMap{it.files.asSequence()}
                    .map{it.url}.firstOrNull{
                        it.substringBefore('?').matches(Regex("(?i).*\\.(?:jpg|jpeg|png|webp)"))
                    }
            }.getOrNull()
            val owner=activity.get()
            if(url!=null && owner!=null && !owner.isFinishing && !owner.isDestroyed)
                owner.runOnUiThread{
                    val view=target.get()
                    if(view!=null && view.tag==creator.url && !owner.isFinishing && !owner.isDestroyed)
                        VideoSearchPreviews.display(owner,view,url)
                }
        }
    }
    fun render(a:Activity,p:LinearLayout,refresh:()->Unit){
        val metadataWork=LatestSuggestionWork()
        val creatorWork=LatestSuggestionWork()
        val discoveryWork=LatestSuggestionWork()
        p.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(view:View){}
            override fun onViewDetachedFromWindow(view:View){
                metadataWork.close();creatorWork.close();discoveryWork.close()
            }
        })
        var seeds=emptyList<String>()
        var creatorSearchStarted=false
        var followedUrls=emptySet<String>()
        p.addView(ui.text(a,"For You",23f,ui.white,true),ui.lp(a,14))
        AsterionContentSuggestions.render(a,p,refresh)
        val discovery=ui.card(a)
        discovery.addView(ui.text(a,"Cross-platform creator discovery",17f,ui.white,true))
        discovery.addView(ui.text(a,
            "Checks actual followed Pixiv, X, cosplay and creator-archive profiles. "+
            "Follows official social links and one-hop link hubs across Japanese, "+
            "Chinese, Korean and international platforms. Similar names alone "+
            "are never treated as one identity.",
            12f,ui.secondary),ui.lp(a,6))
        val discoveryState=ui.text(a,"",12f,ui.secondary)
        discovery.addView(ui.action(a,"CHECK FOLLOWED CREATORS & LINK HUBS",true){
            if(!AppPower.enabled(a)){
                discoveryState.text="Downloader is switched off"
                return@action
            }
            discoveryState.text="Checking linked creator profiles…"
            discoveryWork.submit({
                CreatorLinkDiscovery.scan(a.applicationContext,profilesPerRun=12,hubsPerRun=6)
            }){token,result->
                a.runOnUiThread {
                    if(!discoveryWork.isCurrent(token)||a.isDestroyed||a.isFinishing)return@runOnUiThread
                    discoveryState.text=result.fold(
                        {"Current discovery pass finished; unavailable profiles are retried."},
                        {"Discovery could not run: "+(it.message?:"unknown error")})
                    if(result.isSuccess)refresh()
                }
            }
        },ui.lp(a,7))
        discovery.addView(discoveryState,ui.lp(a,5))
        p.addView(discovery,ui.lp(a,10))
        val linksHolder=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        p.addView(linksHolder,ui.lp(a,10))
        fun drawLinks(crossPlatform:List<CrossPlatformProfile>){
        linksHolder.removeAllViews()
        if(crossPlatform.isNotEmpty()){
            val linked=ui.card(a)
            linked.addView(ui.text(a,"Linked creator profiles",17f,ui.white,true))
            linked.addView(ui.text(a,
                "Cross-site links found in creator profile headers and biographies. "+
                "Separate sites and partial/full posts remain separate originals; "+
                "profile relationships are suggestions, not proof of identical media.",
                12f,ui.secondary),ui.lp(a,5))
            for(candidate in crossPlatform.take(20)){
                val c=ui.card(a)
                val row=ui.row(a)
                val preview=ImageView(a).apply{
                    scaleType=ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(ui.raised)
                    contentDescription=candidate.platform+" linked creator preview"
                }
                row.addView(preview,LinearLayout.LayoutParams(ui.px(a,72),ui.px(a,72)))
                CreatorPreviews.sourceThumbnail(a,preview,candidate.url)
                val names=LinearLayout(a).apply{
                    orientation=LinearLayout.VERTICAL
                    setPadding(ui.px(a,10),0,0,0)
                }
                names.addView(ui.text(a,candidate.platform+" · "+
                    candidate.url.substringAfter("://").take(75),14f,ui.white,true))
                names.addView(ui.text(a,candidate.evidence.take(140),
                    11f,ui.secondary),ui.lp(a,4))
                row.addView(names,LinearLayout.LayoutParams(0,-2,1f))
                c.addView(row)
                c.addView(ui.action(a,"VIEW LINKED CREATOR",false){
                    a.startActivity(android.content.Intent(a,
                        com.azrael.galleryflow.ProviderWebActivity::class.java)
                        .putExtra(com.azrael.galleryflow.ProviderWebActivity.EXTRA_URL,
                            candidate.url))
                },ui.lp(a,6))
                c.addView(ui.action(a,"FOLLOW & BACKFILL PROFILE",true){
                    AsterionSmartAdd.followLinkedProfile(a,candidate.url){accepted,result->
                        if(accepted)CrossPlatformCreatorDb(a).use{
                            it.followed(candidate.source,candidate.url)
                        }
                        Toast.makeText(a,result,Toast.LENGTH_LONG).show()
                        refresh()
                    }
                },ui.lp(a,7))
                linked.addView(c,ui.lp(a,8))
            }
            linksHolder.addView(linked,ui.lp(a,10))
        }
        }
        val box=ui.card(a)
        box.addView(ui.text(a,"Interests & followed creators",17f,ui.white,true))
        val input=EditText(a).apply{
            hint="Artist or model names · one per line"
            minLines=3;maxLines=6;setSingleLine(false)
            setTextColor(ui.white);setHintTextColor(ui.secondary);textSize=15f
            setText(pref(a).getString("interests",""))
            background=ui.shape(a,ui.raised,12)
            setPadding(ui.px(a,12),ui.px(a,10),ui.px(a,12),ui.px(a,10))
        }
        box.addView(input,ui.lp(a,9))
        val seedInfo=ui.text(a,"Loading followed creators…",12f,ui.secondary)
        box.addView(seedInfo,ui.lp(a,6))
        val status=ui.text(a,"",12f,ui.secondary)
        val results=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        fun draw(items:List<ArchiveCreator>){
            results.removeAllViews()
            for(creator in items.take(30)){
                val c=ui.card(a)
                val row=ui.row(a)
                val image=ImageView(a).apply{
                    scaleType=ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(ui.raised)
                }
                row.addView(image,LinearLayout.LayoutParams(ui.px(a,88),ui.px(a,88)))
                preview(a,creator,image)
                val name=LinearLayout(a).apply{
                    orientation=LinearLayout.VERTICAL
                    setPadding(ui.px(a,11),0,0,0)
                }
                name.addView(ui.text(a,creator.name,15f,ui.white,true))
                name.addView(ui.text(a,creator.host.title+" · "+creator.service,12f,ui.secondary),
                    ui.lp(a,4))
                row.addView(name,LinearLayout.LayoutParams(0,-2,1f))
                c.addView(row)
                val isSaved=creator.url in followedUrls
                c.addView(ui.action(a,if(isSaved)"FOLLOWING" else "FOLLOW & BACKFILL",!isSaved){
                    status.text="Saving creator and requesting older originals…"
                    CreatorArchiveUi.edit(a,box,{app->
                        if(!CreatorArchiveStore.isSaved(app,creator)){
                            CreatorArchiveStore.set(app,creator,true)
                            check(CreatorArchiveScheduler.backfill(app,creator))
                        }
                    }){ok->
                        if(ok)refresh()else status.text="Could not confirm this request. Check Saved creators."
                    }
                },ui.lp(a,8))
                results.addView(c,ui.lp(a,8))
            }
        }
        box.addView(ui.action(a,"FIND CREATOR MATCHES",true){
            val typed=input.text.toString().split('\n',',',';').map{it.trim()}
                .filter{it.length>=2}.distinct().take(12)
            pref(a).edit().putString("interests",input.text.toString()).apply()
            val selected=if(typed.isNotEmpty())typed else seeds.take(6)
            if(selected.isEmpty()){
                status.text="Add artist or model names to discover related creators"
                return@action
            }
            status.text="Searching creator indexes…"
            creatorSearchStarted=true
            creatorWork.submit({
                val found=CreatorArchives.searchMany(selected.take(6))
                val saved=CreatorArchiveStore.list(a).map{it.url}.toSet()
                // A name match is precisely what this query asks for. Only
                // the already-followed provider account is excluded; another
                // account with the same name still needs separate evidence.
                val ranked=rankCreators(selected,saved,found.creators)
                ranked to found.errors
            }){token,result->
                a.runOnUiThread{
                    if(!creatorWork.isCurrent(token)||a.isFinishing||a.isDestroyed)return@runOnUiThread
                    result.onSuccess{(ranked,errors)->
                        save(a,ranked)
                        draw(ranked)
                        status.text=ranked.size.toString()+" creator matches"+
                            if(errors.isEmpty())"" else " · Some sources are unavailable"
                    }.onFailure{
                        status.text="Creator sources are unavailable. Try again."
                    }
                }
            }
        },ui.lp(a,9))
        box.addView(status,ui.lp(a,7))
        p.addView(box,ui.lp(a,8))
        p.addView(results,ui.lp(a,9))
        metadataWork.submit({
            var unavailable=false
            fun <T> read(block:()->List<T>):List<T> = try{block()}catch(error:Exception){unavailable=true;emptyList()}
            val linked=read{CrossPlatformCreatorDb(a).use{it.candidates(45)}}
            val followed=read{NameWatchDb(a).use{it.list().map{w->w.name}}}
            val sourceNames=read{com.azrael.galleryflow.GalleryDb(a).use{it.listEntities().map{e->e.displayName}}}
            val pixiv=read{AppDb(a).use{it.listArtists().mapNotNull{u->u.label}}}
            val saved=CreatorArchiveStore.list(a).map{it.url}.toSet()
            MetadataSnapshot(linked,(followed+sourceNames+pixiv).filter{it.isNotBlank()}.distinct(),unavailable,saved,existing(a))
        }){token,result->
            a.runOnUiThread{
                if(!metadataWork.isCurrent(token)||a.isFinishing||a.isDestroyed)return@runOnUiThread
                result.onSuccess{(links,names,unavailable,saved,prior)->
                    seeds=names;followedUrls=saved
                    drawLinks(links)
                    seedInfo.text=names.size.toString()+" followed creator names"+
                        if(unavailable)" · Some saved sources are unavailable" else ""
                    if(!creatorSearchStarted)draw(prior)
                }.onFailure{seedInfo.text="Saved creator sources are unavailable"}
            }
        }
    }
}
