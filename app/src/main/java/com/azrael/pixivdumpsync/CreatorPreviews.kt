package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.util.Size
import android.widget.ImageView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.GalleryDetailActivity
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine
import java.net.URI

/** Keep the display setting separate from import, sync, and original
 * retrieval. A non-social card must not be classified by a URL substring. */
internal object CreatorCardPrivacy {
    private val origins=setOf("pixiv.net","pximg.net","x.com","twitter.com","twimg.com","fxtwitter.com")
    fun applies(area:String,source:String,vararg links:String?):Boolean {
        if(area.equals("X",true)||area.equals("PIXIV",true)||
            source.equals("X",true)||source.equals("Pixiv",true))return true
        return links.any{link->
            val host=link?.let{runCatching{URI(it).host?.lowercase(java.util.Locale.ROOT)}.getOrNull()}
            host!=null && origins.any{host==it||host.endsWith("."+it)}
        }
    }
}

/** Visual creator-following previews shared by X and Kyora, matching Pixiv's archive hierarchy. */
object CreatorPreviews {
    private val ui=NocturneDesign
    private val images=PreviewLoadExecutor.create(3).apply{
        rejectedExecutionHandler=java.util.concurrent.ThreadPoolExecutor.AbortPolicy()
    }
    private fun <T> request(view:ImageView,key:String,work:()->T,render:(ImageView,T)->Unit){
        val target=java.lang.ref.WeakReference(view)
        val token=key to Any()
        ViewPreviewRequests.clear(view)
        view.tag=token
        view.setImageDrawable(null)
        val generation=java.util.concurrent.atomic.AtomicInteger()
        var job:java.util.concurrent.Future<*>?=null
        val main=android.os.Handler(android.os.Looper.getMainLooper())
        fun submit(ticket:Int,attempt:Int){
            val current=target.get()
            if(current==null||!current.isAttachedToWindow||current.tag!==token||ticket!=generation.get())return
            try{job=images.submit{
                if(target.get()?.tag!==token||ticket!=generation.get())return@submit
                val outcome=runCatching{work()}
                main.post{
                    val attached=target.get()
                    if(attached!=null&&attached.isAttachedToWindow&&attached.tag===token&&ticket==generation.get()){
                        outcome.onSuccess{render(attached,it)}
                            .onFailure{attached.contentDescription="Preview unavailable"}
                    }
                }
            }}catch(_:java.util.concurrent.RejectedExecutionException){
                if(attempt<3)main.postDelayed({submit(ticket,attempt+1)},250L*(attempt+1))
                else current.contentDescription="Preview unavailable · queue busy"
            }
        }
        fun start(){
            val ticket=generation.incrementAndGet()
            job?.cancel(true);images.purge()
            submit(ticket,0)
        }
        view.addOnAttachStateChangeListener(object:android.view.View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(v:android.view.View){
                if(v.tag===token)start()else v.removeOnAttachStateChangeListener(this)
            }
            override fun onViewDetachedFromWindow(v:android.view.View){
                generation.incrementAndGet();job?.cancel(true);images.purge()
                if(v.tag!==token)v.removeOnAttachStateChangeListener(this)
            }
        })
        if(view.isAttachedToWindow)start()
    }
    private fun tile(a:Activity,parent:LinearLayout,title:String,source:String,click:()->Unit,
                     render:(ImageView)->Unit){
        val c=ui.card(a)
        val preview=ImageView(a).apply{
            scaleType=ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(ui.raised)
        }
        c.addView(preview,LinearLayout.LayoutParams(ui.px(a,140),ui.px(a,125)))
        c.addView(ui.text(a,title.take(27),12f,ui.white,true),ui.lp(a,6))
        c.addView(ui.text(a,source.take(24),11f,ui.secondary),ui.lp(a,3))
        c.setOnClickListener{click()}
        c.contentDescription=title+" · "+source
        parent.addView(c,LinearLayout.LayoutParams(ui.px(a,164),-2).apply{
            rightMargin=ui.px(a,9)
        })
        render(preview)
    }
    private fun strip(a:Activity,p:LinearLayout,label:String,description:String,
                      build:(LinearLayout)->Unit){
        p.addView(ui.text(a,label,18f,ui.white,true),ui.lp(a,17))
        p.addView(ui.text(a,description,12f,ui.secondary),ui.lp(a,5))
        val row=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
        build(row)
        if(row.childCount>0){
            p.addView(HorizontalScrollView(a).apply{
                isHorizontalScrollBarEnabled=false
                addView(row)
            },ui.lp(a,10))
        }else p.addView(ui.text(a,"No discovered artwork yet. Sync creators to populate thumbnails.",
            12f,ui.secondary),ui.lp(a,7))
    }
    fun galleryThumbnail(a:Activity,view:ImageView,uriValue:String?,remoteUrl:String?){
        val app=a.applicationContext
        val local=uriValue?.takeIf{it.isNotBlank()}
        val remote=remoteUrl?.takeIf{it.startsWith("https://")||it.startsWith("http://")}
        if(local!=null){
            request(view,"gallery:$local:$remote",{
                runCatching{com.asterion.nexus.NexusMediaPreviews.load(app,Uri.parse(local))}.getOrNull()
                    ?:runCatching{app.contentResolver.loadThumbnail(Uri.parse(local),Size(720,720),null)}.getOrNull()
            }){target,bitmap->
                if(bitmap!=null)target.setImageBitmap(bitmap)
                else if(remote!=null)RemoteImageLoader.load(app,target,remote,remote)
            }
        }else if(remote!=null)RemoteImageLoader.load(app,view,remote,remote)
        else view.setImageDrawable(null)
    }
    fun x(a:Activity,p:LinearLayout){
        if(!ui.showPreviews(a)){
            p.addView(ui.text(a,"Previews hidden",12f,ui.secondary),ui.lp(a,6))
            return
        }
        val previews=XPhotoQueue(a).use{db->
            val followed=db.allSources().filter{it.enabled}.map{it.url}.toSet()
            val lists=a.getSharedPreferences("asterion_x_lists",0)
                .getStringSet("urls",emptySet()).orEmpty()
            db.recent(500).filter{it.source in followed || it.source in lists || it.source=="https://x.com/home"}
        }.distinctBy{it.photo}.take(18)
        strip(a,p,"X · LATEST FOLLOWED ARTWORKS",
            "Thumbnails from saved and newly discovered X photos. Tap an artist to see their media."){
            row->
            for(photo in previews){
                val handle=runCatching{URI(photo.source).path.trim('/').substringBefore('/')}
                    .getOrDefault("")
                val list=XMediaCaptureActivity.normalizeList(photo.source)
                val isFeed=photo.source=="https://x.com/home"
                tile(a,row,if(isFeed)"Following feed" else if(list!=null)"X list"
                    else "@"+handle,photo.state,{
                    if(isFeed || list!=null ||
                        handle.matches(Regex("[A-Za-z0-9_]{1,15}")))
                        a.startActivity(Intent(a,XMediaCaptureActivity::class.java).apply{
                            if(isFeed)putExtra(XMediaCaptureActivity.EXTRA_FEED,true)
                            else if(list!=null)putExtra(XMediaCaptureActivity.EXTRA_LIST_URL,list)
                            else putExtra(XMediaCaptureActivity.EXTRA_HANDLE,handle)
                        })
                }){view->RemoteImageLoader.load(a,view,photo.photo,"https://x.com/")}
            }
        }
    }
    fun kyora(a:Activity,p:LinearLayout){
        val cards=GalleryDb(a).use{it.latestSelectedGalleries(40)}
            .filter{!it.second.firstUri.isNullOrBlank() || !it.second.firstUrl.isNullOrBlank()}.take(30)
        strip(a,p,"KYORA · LATEST FOLLOWED GALLERIES",
            "Recent galleries with locally saved thumbnail covers. Tap a gallery to browse originals."){
            row->
            for((creator,card) in cards){
                tile(a,row,card.title,creator,{
                    a.startActivity(Intent(a,GalleryDetailActivity::class.java).apply{
                        putExtra(GalleryDetailActivity.EXTRA_GALLERY_ID,card.galleryId)
                        putExtra(GalleryDetailActivity.EXTRA_SOURCE,card.source.wireName)
                        putExtra(GalleryDetailActivity.EXTRA_TITLE,card.title)
                    })
                }){view->
                    galleryThumbnail(a,view,card.firstUri,card.firstUrl)
                }
            }
        }
    }
    fun sourceThumbnail(a:Activity,view:ImageView,sourceUrl:String){
        if(!SearchRanking.validUrl(sourceUrl))return
        val app=a.applicationContext
        request(view,"source:$sourceUrl",{
            val page=org.jsoup.Jsoup.connect(sourceUrl).userAgent("Mozilla/5.0 Android")
                .timeout(12000).maxBodySize(500000).get()
            val result=page.selectFirst("meta[property=og:image]")?.attr("content")
                ?:page.selectFirst("meta[name=twitter:image]")?.attr("content")
                ?:page.selectFirst("article img[src]")?.absUrl("src")
            val url=java.net.URI(page.location()).resolve(result.orEmpty()).toString()
            url.takeIf{SearchRanking.validUrl(it)}
        }){target,preview->if(preview!=null)RemoteImageLoader.load(app,target,preview,sourceUrl)}
    }
    fun syncKyoraVideos(a:Activity):Int{
        val sites=GalleryDb(a).use{it.listEntities().filter{row->row.selected}}
        var count=0
        VideoDb(a).use{videos->
            sites.forEach{entity->
                if(videos.addWatch(entity.canonicalUrl,entity.displayName+" · cosplay videos"))
                    count++
            }
        }
        VideoEngine.launch(a,true)
        return count
    }
}
