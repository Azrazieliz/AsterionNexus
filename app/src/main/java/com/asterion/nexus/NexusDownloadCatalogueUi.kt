package com.asterion.nexus

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collect
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/** Catalogue presentation derives from exact retained publication facts.
 * No acquisition decisions, guessed identity or fabricated progress live here. */
internal object NexusDownloadCataloguePresentation {
    fun meta(work:NexusDownloadV11Contract.Work)=runCatching{JSONObject(work.metadata)}.getOrDefault(JSONObject())
    private fun fact(meta:JSONObject,key:String)=meta.optString(key).trim().takeIf{it.isNotBlank()&&it!="null"}
    data class Series(val key:String,val label:String,val episode:Long?)

    /** Without independently established shared identity, a same display name
     * on two websites does not prove a common series. Keep source scope. */
    fun series(work:NexusDownloadV11Contract.Work):Series? {
        if(work.module!="Hentai")return null
        val m=meta(work)
        val suppliedLabel=fact(m,"series")?:fact(m,"seriesTitle")?:fact(m,"seriesName")
        val facts=JSONObject(m.toString()).apply{
            if(!has("series")&&suppliedLabel!=null)put("series",suppliedLabel)
            if(!has("episode")&&has("episodeNumber"))put("episode",get("episodeNumber"))
        }
        val episode=NexusAcquiredNaming.episode(facts,work.title)
        val label=episode?.first?:suppliedLabel?:return null
        // Explicit conflicting episode facts are not a safe series witness.
        if(episode==null&&(m.has("episode")||m.has("episodeNumber")))return null
        val explicit=fact(m,"seriesId")
        val key=JSONObject().put("source",work.sourceId).apply{
            if(explicit!=null)put("id",explicit)
            else put("label",Normalizer.normalize(label,Normalizer.Form.NFC).lowercase(Locale.ROOT))
        }.toString()
        return Series(key,label,episode?.second)
    }
    fun seriesKey(work:NexusDownloadV11Contract.Work):String?=series(work)?.key
    data class Person(val key:String,val name:String)
    fun people(work:NexusDownloadV11Contract.Work):List<Person> =
        if(work.module in setOf("Cosplays","Porn"))
            NexusDownloadPeopleIdentity.identities(work.module,work.sourceId,work.metadata).map{Person(it.key,it.name)}
        else emptyList()
    fun duration(work:NexusDownloadV11Contract.Work,m:JSONObject=meta(work)):String? {
        val member=work.members.singleOrNull()?.let{runCatching{JSONObject(it.metadata)}.getOrNull()}
        val seconds=m.optDouble("durationSeconds",Double.NaN).takeIf{it.isFinite()&&it>0}
            ?:m.optLong("durationMs",-1).takeIf{it>0}?.div(1000.0)
            ?:member?.optDouble("durationSeconds",Double.NaN)?.takeIf{it.isFinite()&&it>0}
            ?:member?.optLong("durationMs",-1)?.takeIf{it>0}?.div(1000.0)
            ?:return null
        val s=seconds.toLong()
        return if(s>=3600)String.format(Locale.ROOT,"%d:%02d:%02d",s/3600,s/60%60,s%60)
            else String.format(Locale.ROOT,"%d:%02d",s/60,s%60)
    }
    fun subtitle(work:NexusDownloadV11Contract.Work,m:JSONObject=meta(work),total:Int=work.members.size):String{
        val fields=when(work.module){
            "Artworks"->listOfNotNull(fact(m,"artist")?:fact(m,"creator"),
                total.takeIf{it>1}?.let{"$it attachments"},duration(work,m))
            "Cosplays"->listOfNotNull((NexusAcquiredNaming.performer(m)?:fact(m,"creator"))?.takeIf{people(work).isEmpty()},
                NexusAcquiredNaming.character(m)?:fact(m,"characterName"),
                m.optInt("photoCount",-1).takeIf{it>=0}?.let{"$it photos"},
                m.optInt("videoCount",-1).takeIf{it>0}?.let{"$it videos"})
            "Porn"->listOfNotNull(NexusAcquiredNaming.actresses(m)?.joinToString(" · ")?.takeIf{it.isNotBlank()},duration(work,m))
            "Hentai"->listOfNotNull(series(work)?.label,duration(work,m))
            "Books"->listOfNotNull(fact(m,"bookKind"),fact(m,"language"))
            "Games"->listOfNotNull(fact(m,"platform"),fact(m,"gameType"))
            "Audio"->listOfNotNull(fact(m,"artist")?:fact(m,"creator"),duration(work,m))
            "3D Assets"->listOfNotNull(fact(m,"assetKind"),fact(m,"format"))
            else->listOfNotNull(fact(m,"creator"),fact(m,"language"))
        }
        return fields.distinct().joinToString(" · ")
    }
    /** Exact outer list keys, shared with the lazy renderer. A persisted
     * anchor can ask for more pages until the same row actually exists. */
    fun verticalKeys(rows:List<DownloadWorkCard>,module:String?,scopeKey:String,selectedSeriesKey:String?,
        more:Boolean,loading:Boolean):List<String>{
        if(module=="Books"&&selectedSeriesKey==null)return listOf("book-shelf:$scopeKey")
        val episodeRows=selectedEpisodeRows(rows,selectedSeriesKey)
        val tiles=catalogueTiles(episodeRows,module,selectedSeriesKey)
        return buildList{
            if(selectedSeriesKey!=null){
                episodeRows.firstOrNull()?.let{series(it.work)}?.let{add("series-heading:"+it.key)}
                addAll(tiles.map{it.key})
            }else if(module in setOf("Games","Audio","Torrents"))addAll(tiles.map{it.key})
            else for(i in tiles.indices step 2)add("catalogue-row:"+tiles[i].key)
            if(more)add("catalogue-frontier:$scopeKey")
            else if(loading&&rows.isEmpty())add("catalogue-loading:$scopeKey")
        }
    }
    data class Status(val owned:Boolean,val message:String?,val fraction:Float?)
    fun status(row:DownloadWorkCard):Status {
        val state=row.state.lowercase(Locale.ROOT)
        if(state=="removed")return Status(false,"Removed from Library",null)
        val receipt=row.verified>0
        if(state=="complete")return Status(receipt,if(receipt)null else "Awaiting verification",null)
        if(row.selectionComplete&&row.selectedVerified>0&&receipt)return Status(true,"Selected files verified",null)
        val running=state in setOf("running","retrieving","downloading","in-progress","publishing","partial")
        if(running) {
            val torrent=row.torrentProgress.maxByOrNull{it.optLong("updated")}
            val wanted=torrent?.optLong("wantedBytes",0)?:0
            val fraction=when {
                wanted>0 -> (torrent!!.optLong("verifiedBytes",0).toDouble()/wanted).coerceIn(0.0,1.0).toFloat()
                row.total>0 -> (row.verified.toFloat()/row.total).coerceIn(0f,1f)
                else -> null
            }
            return Status(false,if(state=="publishing")"Saving to Library" else if(state=="partial")"Partially verified" else "Acquiring",fraction)
        }
        val message=when {
            row.error!=null||state in setOf("retry","failed","blocked","retry-wait")->"Waiting to recover"
            state in setOf("queued","selected")||row.selectedTotal>0->"Selected"
            else->null
        }
        return Status(false,message,null)
    }
}

private data class DownloadCatalogueTile(val row:DownloadWorkCard,val series:NexusDownloadCataloguePresentation.Series?=null,
    val indexedEpisodes:Int=0) {
    val key:String get()=series?.let{"series:"+it.key}?:"work:"+row.work.id
}

private fun selectedEpisodeRows(rows:List<DownloadWorkCard>,selectedSeriesKey:String?):List<DownloadWorkCard> =
    if(selectedSeriesKey==null)rows else rows.filter{
        NexusDownloadCataloguePresentation.seriesKey(it.work)==selectedSeriesKey
    }.sortedWith(compareBy<DownloadWorkCard>{
        NexusDownloadCataloguePresentation.series(it.work)?.episode?:Long.MAX_VALUE
    }.thenBy{it.work.title}.thenBy{it.work.id})

private fun catalogueTiles(rows:List<DownloadWorkCard>,module:String?,selectedSeriesKey:String?):List<DownloadCatalogueTile>{
    if(module!="Hentai"||selectedSeriesKey!=null)return rows.map{DownloadCatalogueTile(it)}
    val groups=linkedMapOf<String,DownloadCatalogueTile>()
    for(row in rows){
        val series=NexusDownloadCataloguePresentation.series(row.work)
        val tile=DownloadCatalogueTile(row,series,if(series==null)0 else 1)
        val old=groups[tile.key]
        groups[tile.key]=if(old==null)tile else {
            val a=NexusDownloadCataloguePresentation.meta(old.row.work)
            val b=NexusDownloadCataloguePresentation.meta(row.work)
            val candidate=if(a.optString("cover").ifBlank{a.optString("preview")}.isBlank()&&
                b.optString("cover").ifBlank{b.optString("preview")}.isNotBlank())tile else old
            candidate.copy(indexedEpisodes=old.indexedEpisodes+1)
        }
    }
    return groups.values.toList()
}

/** One continuous lazy catalogue inside the module's existing scroll owner.
 * The horizontal book shelf owns its own exact stable work anchor. */
internal fun LazyListScope.nexusDownloadCatalogue(
    rows:List<DownloadWorkCard>,module:String?,view:String,scopeKey:String,
    more:Boolean,loading:Boolean,onMore:()->Unit,
    onOpen:(String)->Unit,onVerified:(String)->Unit,onSeries:(String,String)->Unit,
    onPerson:(String,String)->Unit={_,_->},
    onPreviewShown:(NexusDownloadV11Contract.Work)->Unit={},
    selectedSeriesKey:String?=null,
    onVisible:(String,Boolean)->Unit={_,_->},
    onPlayOwned:(Uri,String,String,Int)->Unit={_,_,_,_->}
) {
    val episodeRows=selectedEpisodeRows(rows,selectedSeriesKey)
    if(module=="Books"&&selectedSeriesKey==null) {
        item(key="book-shelf:$scopeKey"){
            NexusDownloadBookShelf(episodeRows,scopeKey,more,loading,onMore,onOpen,onVerified,onPreviewShown,onVisible)
        }
        return
    }

    val tiles=catalogueTiles(episodeRows,module,selectedSeriesKey)
    if(selectedSeriesKey!=null){
        val series=episodeRows.firstOrNull()?.let{NexusDownloadCataloguePresentation.series(it.work)}
        if(series!=null)item(key="series-heading:"+series.key){
            Column(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=8.dp)){
                NexusDownloadPreview(episodeRows.first().work,Modifier.fillMaxWidth().aspectRatio(16f/9f))
                Text(series.label,style=MaterialTheme.typography.titleLarge,color=NexusVisual.text)
                Text("${episodeRows.size} indexed episodes",style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
            }
        }
        items(tiles,key={it.key}){tile->
            NexusDownloadEpisode(tile.row,onOpen,onVerified,onPreviewShown,onVisible)
        }
    }else when(module){
        "Games"->items(tiles,key={it.key}){tile->
            NexusDownloadCatalogueCell(tile,Modifier.fillMaxWidth(),1.82f,onOpen,onVerified,onSeries,onPerson,onPreviewShown,onVisible)
        }
        "Audio"->items(tiles,key={it.key}){tile->
            NexusDownloadAudioRow(tile.row,onOpen,onVerified,onPreviewShown,onVisible,onPlayOwned)
        }
        "Torrents"->items(tiles,key={it.key}){tile->
            NexusDownloadEpisode(tile.row,onOpen,onVerified,onPreviewShown,onVisible,preview=false)
        }
        else->items((tiles.size+1)/2,key={i->"catalogue-row:"+tiles[i*2].key}){i->
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                for(index in i*2..i*2+1){
                    val tile=tiles.getOrNull(index)
                    if(tile==null)Spacer(Modifier.weight(1f))
                    else key(tile.key){
                        val ratio=when(tile.row.work.module){
                            "Artworks"->0.95f
                            "Cosplays"->0.90f
                            "3D Assets"->0.8f
                            "Porn","Hentai"->1.45f
                            else->1.12f
                        }
                        NexusDownloadCatalogueCell(tile,Modifier.weight(1f),ratio,onOpen,onVerified,onSeries,onPerson,onPreviewShown,onVisible)
                    }
                }
            }
        }
    }
    if(more)item(key="catalogue-frontier:$scopeKey"){
        LaunchedEffect(scopeKey,rows.size,loading){if(!loading)onMore()}
        Text("Loading more…",Modifier.fillMaxWidth().padding(12.dp),color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
    }
    else if(loading&&rows.isEmpty())item(key="catalogue-loading:$scopeKey"){
        Text("Loading catalogue…",Modifier.padding(12.dp),color=NexusVisual.muted)
    }
}

@Composable
private fun NexusDownloadBookShelf(rows:List<DownloadWorkCard>,scopeKey:String,more:Boolean,loading:Boolean,
    onMore:()->Unit,onOpen:(String)->Unit,onVerified:(String)->Unit,onPreviewShown:(NexusDownloadV11Contract.Work)->Unit,
    onVisible:(String,Boolean)->Unit) {
    val state=rememberLazyListState()
    val keys=remember(rows){rows.map{it.work.id}}
    val linked=rememberNexusLinkedAnchor("download-book:$scopeKey")
    val restoring=NexusRestoreListAnchor(state,keys,"download-book:$scopeKey",keys.isNotEmpty()&&!more&&!loading,more&&!loading,onMore,linked,keys)
    val latestMore by rememberUpdatedState(onMore)
    LaunchedEffect(state,keys.size,loading,more,restoring){
        if(!more||loading||restoring)return@LaunchedEffect
        snapshotFlow{state.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}.collect{last->
            if(last>=keys.lastIndex-1)latestMore()
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val coverWidth=(maxWidth*0.81f).coerceAtMost(400.dp)
        LazyRow(state=state,contentPadding=PaddingValues(horizontal=10.dp),
            horizontalArrangement=Arrangement.spacedBy(12.dp)){
            items(rows,key={it.work.id}){row->
                val work=row.work
                val m=remember(work.metadata){NexusDownloadCataloguePresentation.meta(work)}
                NexusDownloadShown(work,onPreviewShown,onVisible)
                fun choose(action:(String)->Unit){
                    val offset=if(state.layoutInfo.visibleItemsInfo.firstOrNull()?.key==work.id)state.firstVisibleItemScrollOffset else 0
                    linked.choose(work.id,"download-book:$scopeKey",offset,work.id)
                    action(work.id)
                }
                Column(Modifier.width(coverWidth)){
                    NexusDownloadPreview(work,Modifier.fillMaxWidth().aspectRatio(.70f).clickable{choose(onOpen)},crop=false)
                    Row(Modifier.fillMaxWidth().padding(top=8.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f).clickable{choose(onOpen)}){
                            Text(work.title,color=NexusVisual.text,style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(NexusDownloadCataloguePresentation.subtitle(work,m),color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                        }
                        if(NexusDownloadCataloguePresentation.status(row).owned)NexusFloatingAction("Review","Open verified book"){choose(onVerified)}
                    }
                    NexusDownloadStatusLine(row)
                }
            }
            if(more)item(key="book-frontier"){
                Box(Modifier.width(48.dp).aspectRatio(.7f),contentAlignment=Alignment.Center){Text("…",color=NexusVisual.muted)}
            }
        }
        if(rows.isEmpty()&&loading)Text("Loading catalogue…",Modifier.padding(12.dp),color=NexusVisual.muted)
    }
}

@Composable
private fun NexusDownloadShown(work:NexusDownloadV11Contract.Work,callback:(NexusDownloadV11Contract.Work)->Unit,
    onVisible:(String,Boolean)->Unit){
    val visibility by rememberUpdatedState(onVisible)
    DisposableEffect(work.id){
        visibility(work.id,true)
        onDispose{visibility(work.id,false)}
    }
    val latest by rememberUpdatedState(callback)
    val fingerprint=remember(work.metadata){NexusDownloadCataloguePresentation.meta(work).optString("preferenceFingerprint")}
    LaunchedEffect(work.id,fingerprint){latest(work)}
}

@Composable
private fun NexusDownloadCatalogueCell(tile:DownloadCatalogueTile,modifier:Modifier,ratio:Float,
    onOpen:(String)->Unit,onVerified:(String)->Unit,onSeries:(String,String)->Unit,onPerson:(String,String)->Unit,
    onPreviewShown:(NexusDownloadV11Contract.Work)->Unit,onVisible:(String,Boolean)->Unit) {
    val row=tile.row
    val work=row.work
    val meta=remember(work.metadata){NexusDownloadCataloguePresentation.meta(work)}
    val series=tile.series
    val status=NexusDownloadCataloguePresentation.status(row)
    val open={if(series!=null)onSeries(series.key,series.label)else onOpen(work.id)}
    // A series representative is not an individual displayed prediction.
    if(series==null)NexusDownloadShown(work,onPreviewShown,onVisible)
    Column(modifier.padding(bottom=5.dp)){
        Box(Modifier.fillMaxWidth().aspectRatio(ratio).clickable(onClick=open)){
            NexusDownloadPreview(work,Modifier.fillMaxSize())
            val shade=Brush.verticalGradient(0f to Color.Transparent,.48f to Color.Transparent,1f to Color.Black.copy(alpha=.80f))
            Box(Modifier.fillMaxSize().background(shade))
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(7.dp)){
                Text(series?.label?:work.title,color=NexusVisual.text,style=MaterialTheme.typography.titleSmall,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                val subtitle=if(series!=null)"${tile.indexedEpisodes} indexed episodes" else NexusDownloadCataloguePresentation.subtitle(work,meta,row.total)
                if(subtitle.isNotBlank())Text(subtitle,color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            if(series==null&&status.owned)Box(Modifier.align(Alignment.TopEnd)){
                NexusFloatingAction("Review","Open verified original"){onVerified(work.id)}
            }
        }
        if(series==null) {
            val people=NexusDownloadCataloguePresentation.people(work)
            if(work.module=="Cosplays"||work.module=="Porn")people.forEach{person->
                Text(person.name,Modifier.fillMaxWidth().clickable{onPerson(person.key,person.name)}.padding(horizontal=7.dp,vertical=4.dp),
                    color=NexusVisual.accent,style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            NexusDownloadStatusLine(row)
        }
    }
}

@Composable
private fun NexusDownloadStatusLine(row:DownloadWorkCard){
    val status=NexusDownloadCataloguePresentation.status(row)
    if(status.message!=null||status.fraction!=null)Column(Modifier.fillMaxWidth().padding(horizontal=7.dp,vertical=3.dp)){
        status.fraction?.let{fraction->
            Box(Modifier.fillMaxWidth().height(1.dp).background(NexusVisual.border)){
                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(NexusVisual.accent))
            }
        }
        status.message?.let{message->
            val actual=if(status.fraction!=null&&row.total>0)" · ${row.verified}/${row.total} verified" else ""
            Text(message+actual,color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun NexusDownloadEpisode(row:DownloadWorkCard,onOpen:(String)->Unit,onVerified:(String)->Unit,
    onPreviewShown:(NexusDownloadV11Contract.Work)->Unit,onVisible:(String,Boolean)->Unit,preview:Boolean=true){
    val work=row.work
    val meta=remember(work.metadata){NexusDownloadCataloguePresentation.meta(work)}
    NexusDownloadShown(work,onPreviewShown,onVisible)
    Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
        if(preview)NexusDownloadPreview(work,Modifier.width(112.dp).aspectRatio(16f/9f).clickable{onOpen(work.id)})
        Column(Modifier.weight(1f).clickable{onOpen(work.id)}.padding(horizontal=10.dp)){
            val episode=NexusDownloadCataloguePresentation.series(work)?.episode
            Text(episode?.let{"Episode $it"}?:work.title,color=NexusVisual.text,style=MaterialTheme.typography.titleSmall,
                maxLines=2,overflow=TextOverflow.Ellipsis)
            val extra=NexusDownloadCataloguePresentation.duration(work,meta)
            if(extra!=null)Text(extra,color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
            NexusDownloadStatusLine(row)
        }
        if(NexusDownloadCataloguePresentation.status(row).owned)NexusFloatingAction("Review","Open verified original"){onVerified(work.id)}
    }
}

@Composable
private fun NexusDownloadAudioRow(row:DownloadWorkCard,onOpen:(String)->Unit,onVerified:(String)->Unit,
    onPreviewShown:(NexusDownloadV11Contract.Work)->Unit,onVisible:(String,Boolean)->Unit,
    onPlayOwned:(Uri,String,String,Int)->Unit){
    val work=row.work
    NexusDownloadShown(work,onPreviewShown,onVisible)
    Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
        NexusDownloadPreview(work,Modifier.size(64.dp).clickable{onOpen(work.id)})
        Column(Modifier.weight(1f).clickable{onOpen(work.id)}.padding(horizontal=10.dp)){
            Text(work.title,color=NexusVisual.text,style=MaterialTheme.typography.titleSmall,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text(NexusDownloadCataloguePresentation.subtitle(work),color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis)
            NexusDownloadStatusLine(row)
            NexusDownloadTrackProgress(work,Modifier.fillMaxWidth())
        }
        NexusDownloadTrackPlay(work,Modifier.size(48.dp),onOpen=onPlayOwned)
        if(NexusDownloadCataloguePresentation.status(row).owned)NexusFloatingAction("Review","Open verified recording"){onVerified(work.id)}
    }
}
