package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.Toast
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine

/** The acquisition workflows shared by the Nexus workspace and donor entry points. */
internal class AsterionAcquisitionPanels(
    private val activity: Activity,
    private val body: LinearLayout,
    private val state: State,
    private val refresh: () -> Unit,
    private val reviewVolume: ((Long) -> Unit)? = null,
    private val openFile: (Uri, String, String) -> Unit
) {
    class State(
        var bookMode: String = "EPUB",
        var torrentMode: TorrentArea = TorrentArea.GAMES,
        var seriesBoundary: Long = 0L,
        var seriesQuery: String = "",
        var expandedSeries: Long = 0L
    ) {
        fun save() = bookMode + "|" + torrentMode.name + "|" + seriesBoundary + "|" + expandedSeries + "|" + seriesQuery

        companion object {
            fun restore(saved: String): State {
                val fields = saved.split('|', limit = 5)
                if (fields.size !in setOf(2,5) || fields[0] !in setOf("EPUB", "COMICS")) return State()
                val area = TorrentArea.entries.firstOrNull { it.name == fields[1] } ?: return State()
                if (fields.size == 2) return State(fields[0], area)
                val boundary = fields[2].toLongOrNull()?.takeIf { it != Long.MIN_VALUE } ?: return State()
                val expanded = fields[3].toLongOrNull()?.takeIf { it >= 0L } ?: return State()
                val search = fields[4].takeIf { it.length <= 180 && it.none(Char::isISOControl) } ?: return State()
                return State(fields[0], area, boundary, search, expanded)
            }
        }
    }

    private val design = NocturneDesign
    private fun dp(value: Int) = design.px(activity, value)
    private fun text(value: String, size: Float, tint: Int, bold: Boolean = false) =
        design.text(activity, value, size, tint, bold)
    private fun button(label: String, action: () -> Unit) = design.action(activity, label, false, action)
    private fun edit(placeholder: String) = EditText(activity).apply {
        hint = placeholder
        setSingleLine(true)
        setTextColor(design.white)
        setHintTextColor(design.subdued)
        background = design.shape(activity, design.raised, 12)
        setPadding(dp(12), dp(9), dp(12), dp(9))
    }
    private fun card() = design.card(activity)
    private fun put(parent: LinearLayout, view: View, margin: Int = 9) {
        parent.addView(view, design.lp(activity, margin))
    }
    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()

    fun books(): Unit = with(activity) {
        val switches=design.row(this)
        val modes=listOf("Novels" to "EPUB","Comics" to "COMICS")
        for((label,mode) in modes){
            switches.addView(design.chip(this,label,state.bookMode==mode){
                state.bookMode=mode;refresh()
            },LinearLayout.LayoutParams(0,-2,1f).apply{
                rightMargin=dp(5)
            })
        }
        put(body,switches,10)
        val bookUi=getSharedPreferences("asterion_books_compact_ui",Context.MODE_PRIVATE)
        val discovery=bookUi.getBoolean("sources",false)
        val views=design.row(this)
        for((name,catalogue) in listOf("Discover" to true,"Links & queue" to false)){
            views.addView(design.chip(this,name,discovery==catalogue){
                if(discovery!=catalogue){
                    bookUi.edit().putBoolean("sources",catalogue).apply()
                    refresh()
                }
            },LinearLayout.LayoutParams(0,-2,1f).apply{rightMargin=dp(5)})
        }
        put(body,views,6)
        if(discovery){
            val novels=state.bookMode=="EPUB"
            SourceIndexPanel.render(this,body,listOf(if(novels)"BOOKS" else "COMICS"),
                if(novels)"Novels" else "Comics")
            return@with
        }
        when(state.bookMode){
            "EPUB"->{
                val archive=card()
                put(archive,text("Download a novel · EPUB",16f,design.white,true),0)
                put(archive,text("All verified chapters in reading order; partial books remain queued.",12f,design.secondary),5)
                val link=edit("Paste a complete novel series URL")
                put(archive,link,8)
                put(archive,button("QUEUE COMPLETE EPUB"){
                    val raw=link.text.toString().trim()
                    if(!NovelEpubParser.supportedSeries(raw)){
                        toast("Enter a supported novel series page; forum and individual chapter links are not complete books")
                        return@button
                    }
                    val title=Uri.parse(raw).path.orEmpty().trim('/')
                        .substringAfterLast('/').replace('-',' ').ifBlank{"Novel"}
                    val added=NovelEpubService.enqueue(this,raw,title)
                    toast(if(added)"Novel EPUB queued" else
                        "Already in Downloads · Sync is optional")
                    refresh()
                },9)
                val snapshot=NovelEpubQueue(this).use{it.snapshot()}
                put(archive,text(snapshot.complete.toString()+" EPUBs saved · "+
                    snapshot.active+" collecting · "+snapshot.pending+" queued",
                    12f,if(snapshot.active>0)android.graphics.Color.rgb(105,212,162)
                        else design.secondary),9)
                if(snapshot.pending>0)put(archive,button("RESUME EPUB DOWNLOADS"){
                    NovelEpubService.schedule(this)
                    toast("EPUB queue requested; see Downloads for verified file status")
                },5)
                val recent=NovelEpubQueue(this).use{it.list(12)}
                if(recent.isNotEmpty())
                    put(archive,text("YOUR EPUB DOWNLOADS · "+recent.size,12f,
                        design.secondary,true),13)
                val showAll=bookUi.getBoolean("all_recent",false)
                for(item in recent.take(if(showAll)12 else 3)){
                    val phase=when{
                        item.state=="DONE"->"Saved EPUB"
                        item.pending!=null->if(item.state=="PAUSED")"Saving paused" else "Waiting for TeraBox verification"
                        item.state=="WAIT_ROUTE"->"Download route needed"
                        else->item.state
                    }
                    val cached=if(item.pending!=null||item.state=="DONE")0 else
                        NovelEpubService.cachedCount(this,item.url,item.selection)
                    val publisherCooling=item.state=="RETRY" &&
                        item.error.orEmpty().contains("HTTP 429") &&
                        item.retryAfter>System.currentTimeMillis()
                    val key="expanded:"+item.url.hashCode()
                    val expanded=bookUi.getBoolean(key,
                        item.state in setOf("WAIT_LOGIN","WORKING") ||
                            !item.error.isNullOrBlank())
                    val stateColor=when(item.state){
                        "DONE"->android.graphics.Color.rgb(105,212,162)
                        "WAIT_LOGIN","WAIT_ROUTE"->design.danger
                        "WORKING"->design.white
                        else->design.secondary
                    }
                    put(archive,design.action(this,
                        (if(expanded)"▾ " else "▸ ")+item.title+
                        " · "+phase+if(cached>0)" · $cached chapters cached" else "",false){
                        bookUi.edit().putBoolean(key,!expanded).apply()
                        refresh()
                    },7)
                    if(!expanded)continue
                    put(archive,text(phase,12f,
                        stateColor,true),4)
                    val control=design.row(this)
                    val sync=Switch(this).apply{
                        text="Sync new chapters"
                        textSize=12f
                        setTextColor(design.white)
                        isChecked=item.syncEnabled
                        setOnCheckedChangeListener{_,enabled->
                            NovelEpubQueue(activity).use{
                                it.setSync(item.url,enabled)
                            }
                            if(enabled)NovelEpubService.schedule(activity)
                        }
                    }
                    control.addView(sync,LinearLayout.LayoutParams(0,-2,1f))
                    control.addView(button("CHECK NEW"){
                        if(publisherCooling){
                            toast("Novel publisher asked for a cooldown; "+
                                "saved chapters resume automatically after "+
                                java.text.DateFormat.getDateTimeInstance()
                                    .format(java.util.Date(item.retryAfter)))
                        }else{
                            val requested=NovelEpubQueue(this).use{
                                it.requestedRefresh(item.url)
                            }
                            if(requested)NovelEpubService.schedule(this)
                            else if(item.state=="WAIT_LOGIN")
                                toast("Reconnect the website account")
                            else toast("Novel already queued or running")
                        }
                    })
                    put(archive,control,4)
                    if(item.lastCheck>0L)
                        put(archive,text("Last successful chapter check: "+
                            java.text.DateFormat.getDateTimeInstance()
                                .format(java.util.Date(item.lastCheck)),
                            11f,design.secondary),3)
                    if(publisherCooling)
                        put(archive,text("Publisher cooldown until "+
                            java.text.DateFormat.getDateTimeInstance()
                                .format(java.util.Date(item.retryAfter))+
                            " · $cached original chapters cached",
                            11f,design.secondary),3)
                    else if(!item.error.isNullOrBlank())
                        put(archive,text(item.error.take(160),11f,design.danger),3)
                    if(item.state=="WAIT_LOGIN")
                        put(archive,button("CONNECT ACCOUNT & RESUME"){
                            startActivity(Intent(this,
                                com.azrael.galleryflow.SiteLoginActivity::class.java)
                                .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,item.url))
                        },5)
                    if(item.state=="WAIT_ROUTE")
                        put(archive,button("NETWORK ROUTE"){
                            com.asterion.nexus.NexusNetworkRouteDialog.show(activity,item.url)
                        },5)
                    if(item.state=="DONE" && item.savedUri!=null)
                        put(archive,button("OPEN EPUB"){
                            NovelPublication.open(activity,item)
                        },5)
                }
                if(recent.size>3)put(archive,button(
                    if(showAll)"SHOW FEWER DOWNLOADS" else
                        "VIEW ALL "+recent.size+" EPUB DOWNLOADS"){
                    bookUi.edit().putBoolean("all_recent",!showAll).apply()
                    refresh()
                },8)
                put(body,archive,12)
                val lightNovelOpen=bookUi.getBoolean("light_novels",false)
                put(body,button(if(lightNovelOpen)"HIDE LIGHT NOVEL LIBRARY"
                    else "LIGHT NOVEL LIBRARY · MP4DIRECTS"){
                    bookUi.edit().putBoolean("light_novels",!lightNovelOpen).apply()
                    refresh()
                },4)
                if(lightNovelOpen)Mp4SeriesPanel.render(this,body,state,reviewVolume)
            }
            else->{
                AsterionComicFollowing.render(this,body){refresh()}
                DoujinGalleryPanel.render(this,body){refresh()}
            }
        }

    }

    fun torrents(): Unit = with(activity) {
        val choices=listOf("Games" to TorrentArea.GAMES,
            "Porn" to TorrentArea.ADULT,"Books" to TorrentArea.BOOKS)
        val line=design.row(this)
        for((label,area) in choices){
            line.addView(design.chip(this,label,state.torrentMode==area){
                state.torrentMode=area;refresh()
            },LinearLayout.LayoutParams(0,-2,1f).apply{rightMargin=dp(6)})
        }
        put(body,line,9)
        TorrentSearchUi.render(this,body,state.torrentMode){refresh()}
        val showingMods=getSharedPreferences("asterion_extra_categories",Context.MODE_PRIVATE)
            .getBoolean("mods",false)
        put(body,button(if(showingMods)"HIDE GAME MODS"
            else "GAME MODS & PATCHES"){
            getSharedPreferences("asterion_extra_categories",Context.MODE_PRIVATE)
                .edit().putBoolean("mods",!showingMods).apply()
            refresh()
        },8)
        if(showingMods)ContentVerticalsPanel.render(
            this,body,ContentVerticalsPanel.Group.GAMES){refresh()}
    }

    fun sources(): Unit = with(activity) {
        put(body,button("SCAN X PHOTOS"){XPhotoEngine.start(this)})
        // The original VideoFlow watch DB and scheduler now live here.
        UnifiedVideoFlowFeatures.sources(this,body){refresh()}
        NameWatchDb(this).use{db->
            for(w in db.list()){
                val c=card()
                put(c,text("NAME · ${w.name}",14f,design.white,true),0)
                put(c,text(if(w.source.isBlank())"Internet Archive public search"
                    else w.source,11f,design.secondary))
                if(w.lastError!=null)put(c,text(w.lastError,11f,design.danger))
                put(c,button(if(w.enabled)"PAUSE SEARCH" else "ENABLE SEARCH"){
                    NameWatchDb(activity).use { it.setEnabled(w.id, !w.enabled) }; refresh()
                })
                put(body,c,9)
            }
        }
        val discoveries=SearchResultsDb(this).use{it.list(60)}
        if(discoveries.isNotEmpty()){
            put(body,text("SEARCH RESULTS",17f,design.white,true),21)
            put(body,text("Candidates include original source URLs. A result is not a completed download.",12f,design.secondary))
            for(hit in discoveries){
                val c=card()
                put(c,text(hit.title,14f,design.white,true),0)
                put(c,text("${hit.source} · ${hit.query} · relevance ${hit.score}",
                    11f,design.secondary))
                put(c,text(hit.url,11f,design.subdued))
                if(!hit.queued)put(c,button("QUEUE THIS VIDEO"){
                    val added=VideoDb(this).use{it.addVideo(hit.url,hit.title)}
                    if(added){
                        SearchResultsDb(this).use{it.markQueued(hit.query,hit.url)}
                        VideoEngine.launch(this,false)
                    }
                    toast(if(added)"Video queued" else "Already in video download history")
                    refresh()
                })
                put(body,c,9)
            }
        }
    }

}
