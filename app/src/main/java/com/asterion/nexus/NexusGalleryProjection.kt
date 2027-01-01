package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.ailm.android.runtime.PersonalRating
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

internal enum class NexusGalleryCondition { AND, OR, NOT }
internal data class NexusGalleryTerm(val kind:String,val id:String,val title:String,val condition:NexusGalleryCondition)
internal data class NexusGalleryFilter(val terms:List<NexusGalleryTerm> = emptyList(),val sameSubject:Boolean=false) {
    val active get()=terms.isNotEmpty()
    fun encode()=JSONObject().put("sameSubject",sameSubject).put("terms",JSONArray(terms.map{
        JSONArray().put(it.kind).put(it.id).put(it.title).put(it.condition.name)
    })).toString()
    fun accepts(facts:StandaloneRuntime.GalleryFacts?):Boolean {
        if(!active)return true
        // Unknown canonical metadata cannot prove either positive or negative membership.
        if(facts==null)return false
        val inferredAttributes=facts.inferredSubjectTags.values.flatten().toSet()
        val allSubjectAttributes=facts.subjectAttributeTags+inferredAttributes
        fun test(t:NexusGalleryTerm,subject:Set<String>?=null)=when(t.kind){
            "series"->t.id in facts.series
            "character"->t.id in facts.characters
            "tag"->t.id in (if(subject!=null&&t.id in allSubjectAttributes)subject else facts.tags+facts.inferredImageTags+inferredAttributes)
            else->false
        }
        fun accepts(subject:Set<String>?):Boolean {
            val alternatives=terms.filter{it.condition==NexusGalleryCondition.OR}
            return terms.filter{it.condition==NexusGalleryCondition.AND}.all{test(it,subject)}&&
                terms.filter{it.condition==NexusGalleryCondition.NOT}.none{test(it,subject)}&&
                (alternatives.isEmpty()||alternatives.any{test(it,subject)})
        }
        if(!sameSubject||terms.none{it.kind=="tag"&&it.id in allSubjectAttributes})return accepts(null)
        // Multiple character requirements remain whole-image requirements.
        // If a specific character was selected, however, the same-subject
        // trait conjunction has to be witnessed on a selected character.
        val requested=terms.filter{it.kind=="character"&&it.condition!=NexusGalleryCondition.NOT}.map{it.id}.toSet()
        return facts.subjectTags.withIndex().any{(i,tags)->
            (requested.isEmpty()||facts.subjectCharacters.getOrNull(i)?.let(requested::contains)==true)&&accepts(tags+facts.inferredSubjectTags[i].orEmpty())
        }
    }
    companion object {
        fun decode(raw:String)=runCatching{
            val o=JSONObject(raw);val t=o.getJSONArray("terms")
            NexusGalleryFilter(List(t.length()){i->t.getJSONArray(i).let{NexusGalleryTerm(it.getString(0),it.getString(1),it.getString(2),NexusGalleryCondition.valueOf(it.getString(3)))}}.distinctBy{it.kind to it.id},o.optBoolean("sameSubject"))
        }.getOrElse{NexusGalleryFilter()}
    }
}

@Composable internal fun NexusGalleryFilterDialog(current:NexusGalleryFilter,onClose:()->Unit,
    currentOrder:String="Folder order",onOrder:(String)->Unit={},onShuffle:()->Unit={},onSeries:((NexusGalleryFilter)->Unit)?=null,
    onApply:(NexusGalleryFilter)->Unit){
    val context=androidx.compose.ui.platform.LocalContext.current
    var draft by remember{mutableStateOf(current)}
    var order by remember{mutableStateOf(currentOrder)}
    var tab by remember{mutableStateOf(false)}
    var refreshShuffle by remember{mutableStateOf(false)}
    var kind by remember{mutableStateOf("series")}
    var query by remember{mutableStateOf("")}
    var edge by remember(kind,query){mutableStateOf<NexusGalleryTaxonomy.Option?>(null)}
    var page by remember(kind,query){mutableStateOf<NexusGalleryTaxonomy.OptionPage?>(null)}
    var backwards by remember{mutableStateOf(false)}
    var mediaTags by remember(kind){mutableStateOf(false)}
    var error by remember{mutableStateOf(false)}
    LaunchedEffect(kind,query,edge,backwards,mediaTags){
        error=false
        try{page=kotlinx.coroutines.runInterruptible(Dispatchers.IO){if(kind=="tag"&&mediaTags)NexusGalleryProjection.mediaTagOptions(context,query,edge,backwards)
                else NexusGalleryTaxonomy.options(context,kind,query,edge,backwards)}}
        catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
        catch(_:Exception){error=true}
    }
    val neutralColor=Color(0xff9AA2AA)
    fun color(mode:NexusGalleryCondition?)=when(mode){
        NexusGalleryCondition.AND->Color(0xffA8C6B3)
        NexusGalleryCondition.OR->Color(0xffD2B689)
        NexusGalleryCondition.NOT->Color(0xffCF9FA3)
        null->neutralColor
    }
    fun cycle(k:String,id:String,title:String){
        val prior=draft.terms.firstOrNull{it.kind==k&&it.id==id}
        val next=when(prior?.condition){null->NexusGalleryCondition.AND;NexusGalleryCondition.AND->NexusGalleryCondition.OR;NexusGalleryCondition.OR->NexusGalleryCondition.NOT;NexusGalleryCondition.NOT->null}
        draft=draft.copy(terms=draft.terms.filterNot{it.kind==k&&it.id==id}+listOfNotNull(next?.let{NexusGalleryTerm(k,id,title,it)}))
    }
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color.Transparent,Color(0xff0E1013).copy(alpha=.72f),Color(0xff0E1013),Color(0xff0E1013))))){
            TextButton(onClick=onClose,modifier=Modifier.align(Alignment.TopEnd).padding(10.dp)){Text("×",fontSize=24.sp,color=NexusVisual.text)}
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(24.dp).padding(bottom=18.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    TextButton(onClick={tab=false}){Text("Order",color=if(!tab)NexusVisual.text else NexusVisual.muted)}
                    TextButton(onClick={tab=true}){Text("Filter",color=if(tab)NexusVisual.text else NexusVisual.muted)}
                }
                if(!tab){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        TextButton(onClick={order="Folder order"}){Text("Folder order"+if(order=="Folder order")" ✓" else "",color=NexusVisual.text)}
                        TextButton(onClick={if(order=="Random")refreshShuffle=true;order="Random"}){Text("Shuffle"+if(order=="Random")" ✓" else "",color=NexusVisual.text)}
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        TextButton(onClick={order=if(order=="Name A–Z")"Name Z–A" else "Name A–Z"}){Text("Name "+when(order){"Name A–Z"->"↑ ✓";"Name Z–A"->"↓ ✓";else->""},color=NexusVisual.text)}
                        TextButton(onClick={order=if(order=="Rating low–high")"Rating high–low" else "Rating low–high"}){Text("Rating "+when(order){"Rating low–high"->"↑ ✓";"Rating high–low"->"↓ ✓";else->""},color=NexusVisual.text)}
                    }
                    if(onSeries!=null)TextButton(onClick={onApply(draft);onClose();onSeries(draft)}){Text("Series & characters",color=NexusVisual.text)}
                }else {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                        listOf("series" to "Series","character" to "Characters","tag" to "Tags").forEach{(k,title)->
                            TextButton(onClick={kind=k;query="";edge=null;backwards=false},contentPadding=PaddingValues(3.dp)){Text(title,color=if(kind==k)NexusVisual.text else NexusVisual.muted,fontSize=12.sp)}
                        }
                    }
                    BasicTextField(query,{query=it;edge=null;backwards=false},Modifier.fillMaxWidth().padding(vertical=10.dp),
                        singleLine=true,textStyle=MaterialTheme.typography.bodyMedium.copy(color=NexusVisual.text),
                        decorationBox={inner->Row{Text("⌕  ",color=NexusVisual.muted);Box{if(query.isEmpty())Text("Find terms",color=NexusVisual.muted);inner()}}})
                    if(kind=="tag")TextButton(onClick={mediaTags=!mediaTags;edge=null;backwards=false}){
                        Text(if(mediaTags)"Media terms · canonical tags" else "Canonical tags · media terms",color=NexusVisual.muted,fontSize=11.sp)
                    }
                    LazyColumn(Modifier.heightIn(max=310.dp)){
                        val active=draft.terms.filter{it.kind==kind}
                        val choices=page?.rows.orEmpty().filter{row->active.none{it.id==row.id}&&row.title.trim().lowercase()!="text"}
                        items(active,key={it.kind+":"+it.id}){term->
                            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{cycle(term.kind,term.id,term.title)},
                                verticalAlignment=Alignment.CenterVertically){
                                Text(term.title,Modifier.weight(1f),color=NexusVisual.text)
                                Text(term.condition.name+"  •",color=color(term.condition),fontSize=12.sp)
                            }
                        }
                        items(choices,key={"choice:$kind:${it.id}"}){row->
                            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{cycle(kind,row.id,row.title)},
                                verticalAlignment=Alignment.CenterVertically){
                                Text(row.title,Modifier.weight(1f),color=NexusVisual.text)
                                Text("OFF  •",color=color(null),fontSize=12.sp)
                            }
                        }
                        if(error)item{Text("Terms unavailable. Change the search to retry.",color=NexusVisual.muted)}
                    }
                    Row{
                        TextButton(enabled=page?.previous==true,onClick={backwards=true;edge=page?.rows?.firstOrNull()}){Text("Previous")}
                        TextButton(enabled=page?.next==true,onClick={backwards=false;edge=page?.rows?.lastOrNull()}){Text("More")}
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    TextButton(onClick={if(tab)draft=NexusGalleryFilter() else {order="Folder order";refreshShuffle=false}}){Text("Reset",color=NexusVisual.muted)}
                    TextButton(onClick={if(refreshShuffle)onShuffle();onOrder(order);onApply(draft);onClose()}){Text("Apply",color=Color(0xffC2DFEF))}
                }
            }
        }
    }
}

/** A bounded, disk-backed view of one indexed inventory revision. No originals
 * or personal observations are created. Pages bind a unique frozen sequence,
 * shared by the grid and viewer continuation. */
internal object NexusGalleryProjection {
    val orders=listOf("Folder order","Name A–Z","Name Z–A","Rating high–low","Rating low–high","Random")
    private val descriptorKeys=setOf("tag","genre","attribute","theme","material","style","composition","situation","relationship","form","arrangement","narrativeperspective","language","classification","vocal","instrumental")
    private fun mediaTag(f:NexusPersonalUnderstanding.Facet):String? {
        val key=f.key.trim().lowercase(java.util.Locale.ROOT)
        if(f.role.lowercase(java.util.Locale.ROOT)!="observed"||key !in descriptorKeys)return null
        val value=f.value.trim().lowercase(java.util.Locale.ROOT)
        return "media:"+JSONArray(listOf("observed",key,value)).toString()
    }
    fun mediaTagOptions(c:Context,query:String,anchor:NexusGalleryTaxonomy.Option?,backwards:Boolean):NexusGalleryTaxonomy.OptionPage {
        val boundary=anchor?.id?.removePrefix("media:")
        val direction=if(backwards)"DESC"else "ASC"
        val compare=if(backwards)"<"else ">"
        // Only exact descriptor terms, not learned family or prediction keys.
        val prefixes=descriptorKeys.sorted().map{JSONArray(listOf("observed",it)).toString().dropLast(1)+","}
        val range=prefixes.joinToString(" OR "){"(term>=? AND term<?)"}
        val args=prefixes.flatMap{listOf(it,it.dropLast(1)+"-")}.toMutableList()
        args+=query.trim().lowercase(java.util.Locale.ROOT)
        if(boundary!=null)args+=boundary
        val rows=NexusRegistry(c).retainedResultIndex().use{h->h.readableDatabase.rawQuery("""SELECT DISTINCT term FROM preference_library_terms
            WHERE domain IN (SELECT DISTINCT domain FROM preference_library_terms) AND ($range) AND instr(term,?)>0
            ${if(boundary!=null)"AND term $compare ?"else ""} ORDER BY term $direction LIMIT 51""",args.toTypedArray()).use{r->
            buildList{while(r.moveToNext()){
                val raw=r.getString(0);val term=JSONArray(raw)
                if(term.length()==3)add(NexusGalleryTaxonomy.Option("media:$raw",term.getString(2)+" · "+term.getString(1)))
            }}}}
        val page=rows.take(50)
        return if(backwards)NexusGalleryTaxonomy.OptionPage(page.reversed(),rows.size>50,anchor!=null)
            else NexusGalleryTaxonomy.OptionPage(page,anchor!=null,rows.size>50)
    }
    private val tokenPattern=Regex("[a-f0-9-]{36}")
    private val snapshots=java.util.concurrent.ConcurrentHashMap<String,String>()
    private val cacheLock=Any()
    private var lastPrune=0L
    private fun prune(c:Context){synchronized(cacheLock){
        val now=System.currentTimeMillis();if(now-lastPrune<60*60*1000L)return
        lastPrune=now
        val dir=File(c.cacheDir,"gallery-views")
        dir.listFiles()?.filter{it.name.endsWith(".sqlite")&&now-it.lastModified()>7*24*60*60*1000L}?.forEach{old->
            snapshots.entries.removeAll{it.value==old.name.removeSuffix(".sqlite")}
            SQLiteDatabase.deleteDatabase(old)
        }
    }}
    fun isCursor(cursor:String)=runCatching{JSONObject(cursor).optString("galleryView").matches(tokenPattern)}.getOrDefault(false)
    private fun file(c:Context,id:String):File {
        require(id.matches(tokenPattern));return File(File(c.cacheDir,"gallery-views").apply{mkdirs()},"$id.sqlite")
    }
    /** Numeric runs sort by significant length then digits; original name and
     * path are stable tie-breakers. No integer overflow for long chapter numbers. */
    internal fun naturalKey(name:String):String=buildString{
        val normalized=java.text.Normalizer.normalize(name,java.text.Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT)
        var cursor=0
        while(cursor<normalized.length){
            val ch=normalized[cursor]
            if(ch in '0'..'9'){
                val start=cursor;while(cursor<normalized.length&&normalized[cursor] in '0'..'9')cursor++
                val digits=normalized.substring(start,cursor).trimStart('0').ifEmpty{"0"}
                append('\u0001');append(digits.length.toString().padStart(10,'0'));append(digits);append('\u0001')
            }else{append(ch);cursor++}
        }
    }
    internal fun shuffle(seed:Long,path:String)=MessageDigest.getInstance("SHA-256").digest("$seed\n$path".toByteArray()).joinToString(""){"%02x".format(it.toInt()and 255)}
    private fun rating(c:Context,row:FgTeraboxSearchIndex.HomeMedia,bound:com.ailm.android.runtime.NexusArtworkCatalogStore.StoredSelection?):Int? {
        val md5=row.checksum?.takeIf{it.matches(Regex("[a-f0-9]{32}"))}.orEmpty()
        val id=row.objectId.toLongOrNull()?.takeIf{it>0&&row.size>0}?:return null
        val remote=NexusCloudOperations.Remote(row.scope,id,row.path,row.size,md5)
        val sha=if(md5.isNotEmpty())NexusCloudIdentity.knownForSelected(c,row.uri(),remote,allowLocalRead=false)else null
        val decisions=NexusRegistry(c).galleryRatingDecisions(sha,row.scope,id,row.size,com.openlocal.office.core.FgCloudRevision.canonicalMillis(row.modified),md5).map{it.score to it.observedAt}+
            listOfNotNull(bound?.decision?.let{it.score to it.observedAt},sha?.let{NexusGalleryEditionFacts.retained(c,it)?.decision}?.let{it.score to it.observedAt})
        val latest=decisions.maxOfOrNull{it.second}
        val active=decisions.filter{it.second==latest}.map{it.first}.distinct()
        if(active.size>1)return null
        active.singleOrNull()?.takeIf(PersonalRating::isScore)?.let{return it}
        // Sorting is not an owner judgement, nor a displayed prediction receipt.
        val retained=bound?.let{StandaloneRuntime.nexusRetainedRatingAssessment(c,it.imageId,it.uri,display=false)?.score}
        if(bound!=null){
            val current=NexusCloudIdentity.boundArtwork(c,row.uri(),remote)
            check(current==bound){"The selected rating original changed"}
        }
        // Same exact-work fallback as the opened-file rating control. An
        // unready Core fingerprint cannot suppress genuine shared knowledge.
        return retained?:sha?.let{NexusPreferenceEvidence.verifiedLibraryDescriptor(c,it,requireCurrent=true)}?.let{work->
            NexusLibraryPreferenceProjection.estimate(c,work)?.let{NexusPreferenceEvidence.qualified(c,work,it)?.estimate?.rating}
        }
    }
    private fun bound(c:Context,row:FgTeraboxSearchIndex.HomeMedia):com.ailm.android.runtime.NexusArtworkCatalogStore.StoredSelection? {
        if(row.kind!="image")return null
        val md5=row.checksum?.takeIf{it.matches(Regex("[a-f0-9]{32}"))}?:return null
        val id=row.objectId.toLongOrNull()?.takeIf{it>0&&row.size>0}?:return null
        return NexusCloudIdentity.boundArtwork(c,row.uri(),NexusCloudOperations.Remote(row.scope,id,row.path,row.size,md5))
    }
    fun page(c:Context,index:FgTeraboxSearchIndex,scope:String,path:String,after:String,generation:Int,limit:Int,
             order:String,filter:NexusGalleryFilter,seed:Long):FgTeraboxSearchIndex.RetainedDirectoryPage? {
        if(after.isNotEmpty())return read(c,scope,path,after,limit)
        val id=build(c,index,scope,path,generation,order,filter,seed,series=false,filename="")
            ?:return null
        return read(c,scope,path,JSONObject().put("galleryView",id).put("offset",0).toString(),limit)
    }
    data class SeriesSnapshot(val id:String,val complete:Boolean,val inventoryRevision:Long,val knowledgeRevision:String)
    data class SeriesGroup(val id:String,val name:String)
    data class SeriesPage<T>(val rows:List<T>,val hasMore:Boolean)
    fun buildSeries(c:Context,index:FgTeraboxSearchIndex,scope:String,path:String,
                    filter:NexusGalleryFilter,filename:String):SeriesSnapshot? {
        if(!NexusFolderPolicy.seriesEligible(path,false))return null
        val id=build(c,index,scope,path,0,"Folder order",filter,0L,series=true,filename=filename)?:return null
        return resumeSeries(c,id,scope,path,filter,filename)
    }
    fun resumeSeries(c:Context,id:String,scope:String,path:String,filter:NexusGalleryFilter,filename:String):SeriesSnapshot? {
        if(!NexusFolderPolicy.seriesEligible(path,false))return null
        val target=file(c,id);if(!target.isFile)return null
        if(!FgTeraboxClient.retainedScopeActive(c,scope))return null
        return SQLiteDatabase.openDatabase(target.path,null,SQLiteDatabase.OPEN_READONLY).use{db->
            db.rawQuery("SELECT complete,revision,knowledge FROM binding WHERE scope=? AND folder=? AND view_filter=? AND filename_query=?",
                arrayOf(scope,path,filter.encode(),filename)).use{r->
                if(!r.moveToFirst()||!r.getString(2).startsWith("illustration-context-v2:"))null else SeriesSnapshot(id,r.getInt(0)==1,r.getLong(1),r.getString(2).removePrefix("illustration-context-v2:")).also{target.setLastModified(System.currentTimeMillis())}
            }
        }
    }
    private fun build(c:Context,index:FgTeraboxSearchIndex,scope:String,path:String,generation:Int,
                     order:String,filter:NexusGalleryFilter,seed:Long,series:Boolean,filename:String):String? {
        require(order in orders)
        val baseline=index.retainedDirectoryPage(path,"",1,generation)?:return null
        val frontier=index.previewFrontier()
        val knowledgeRevision=if(series)"illustration-context-v2:"+StandaloneRuntime.nexusGallerySeriesRevision(c) else ""
        check(frontier.generation==baseline.generation)
        prune(c)
        val coreRevision=if(filter.active||order.startsWith("Rating"))StandaloneRuntime.nexusSmartCollections(c).viewStamp() else ""
        val preferenceRevision=if(order.startsWith("Rating"))NexusPersonalUnderstanding.revision(c) else 0L
        val signature=JSONArray(listOf("provider-listing-rank-v2",scope,path,frontier.generation,frontier.revision,order,filter.encode(),seed,coreRevision,if(filter.active)StandaloneRuntime.nexusGalleryInferredRevision(c) else 0L,preferenceRevision,if(order.startsWith("Rating"))NexusPreferencePredictionJournal.currentStamp(c) else "",if(order.startsWith("Rating"))NexusFileDetails.ratingRevision.intValue else 0)).toString()
        if(!series)snapshots[signature]?.let{cached->if(file(c,cached).isFile)return cached}
        val id=UUID.randomUUID().toString();val target=file(c,id)
        try{
            SQLiteDatabase.openOrCreateDatabase(target,null).use{db->
                db.execSQL("CREATE TABLE rows(path TEXT PRIMARY KEY, name TEXT, kind TEXT, bytes INTEGER, modified INTEGER, object_id TEXT, parent TEXT, page INTEGER, checksum TEXT, folder INTEGER, sort TEXT, rating INTEGER)")
                db.execSQL("CREATE TABLE binding(scope TEXT,folder TEXT,generation INTEGER,revision INTEGER,ordering TEXT,complete INTEGER,knowledge TEXT,view_filter TEXT,filename_query TEXT)")
                db.execSQL("INSERT INTO binding VALUES(?,?,?,?,?,?,?,?,?)",arrayOf(scope,path,frontier.generation,frontier.revision,order,if(frontier.complete)1 else 0,knowledgeRevision,filter.encode(),filename))
                if(series)db.execSQL("CREATE TABLE membership(path TEXT NOT NULL,series TEXT NOT NULL,series_name TEXT NOT NULL,character TEXT NOT NULL,character_name TEXT NOT NULL,series_fold TEXT NOT NULL,character_fold TEXT NOT NULL,PRIMARY KEY(path,series,character))")
                val filenameQuery=NexusCloudFilenameQuery(filename)
                val ancestorOrder=android.util.LruCache<String,String>(512)
                if(filter.sameSubject)StandaloneRuntime.nexusPrepareGallerySubjectFacts(c)
                var edge=""
                do{
                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Gallery view cancelled")
                    val source=index.retainedGalleryRows(path,edge,256,frontier.generation,frontier.revision,filter.active||series)
                    db.beginTransaction()
                    try{
                        for(row in source.rows){
                            val folder=row.kind=="folder"
                            if(series&&(folder||row.kind!="image"||!NexusFolderPolicy.seriesEligible(row.parent,false)||!filenameQuery.matches(row.name)))continue
                            val artwork=if(!folder&&(series||filter.active||order.startsWith("Rating")))bound(c,row)else null
                            val currentFacts=artwork?.let{StandaloneRuntime.nexusGalleryFacts(c,it.imageId,it.uri,includeTags=filter.active)}
                            val facts=if(!folder&&row.kind=="image"&&(series||filter.active)&&
                                (currentFacts==null||!currentFacts.currentlyAnalysed&&currentFacts.memberships.isEmpty()&&currentFacts.tags.isEmpty()&&currentFacts.inferredImageTags.isEmpty())){
                                val md5=row.checksum;val objectId=row.objectId.toLongOrNull()
                                if(md5!=null&&objectId!=null&&objectId>0&&row.size>0)NexusCloudIdentity.knownForSelected(c,row.uri(),
                                    NexusCloudOperations.Remote(row.scope,objectId,row.path,row.size,md5),allowLocalRead=false)
                                    ?.let{NexusGalleryEditionFacts.retained(c,it)?.facts}?:currentFacts else currentFacts
                            }else currentFacts
                            val contextual=if(!folder&&filter.terms.any{it.id.startsWith("media:")}){
                                val md5=row.checksum;val remoteId=row.objectId.toLongOrNull()
                                val work=if(md5!=null&&remoteId!=null&&remoteId>0&&row.size>0)
                                    NexusCloudIdentity.knownForSelected(c,row.uri(),NexusCloudOperations.Remote(row.scope,remoteId,row.path,row.size,md5),allowLocalRead=false)
                                        ?.let{NexusPreferenceEvidence.verifiedLibraryDescriptor(c,it,requireCurrent=true)} else null
                                val tags=work?.facets.orEmpty().mapNotNull(::mediaTag).toSet()
                                if(tags.isNotEmpty())(facts?:StandaloneRuntime.GalleryFacts(emptySet(),emptySet(),emptySet(),emptyList())).let{it.copy(tags=it.tags+tags)} else facts
                            }else facts
                            if(!folder&&!filter.accepts(contextual))continue
                            if(series){
                                val memberships=facts?.memberships.orEmpty()
                                if(memberships.isEmpty())db.execSQL("INSERT INTO membership VALUES(?,?,?,?,?,?,?)",
                                    arrayOf(row.path,"~unassigned","Unassigned illustrations","~unidentified","Unidentified / original subjects","unassigned illustrations","unidentified / original subjects"))
                                else for(m in memberships){
                                    val seriesId=m.seriesId?:"~unassigned"
                                    val seriesName=m.seriesName?:m.seriesId?:"Unassigned illustrations"
                                    val charId=m.characterId?:"~unidentified"
                                    val charName=m.characterName?:m.characterId?:"Unidentified / original subjects"
                                    db.execSQL("INSERT OR REPLACE INTO membership VALUES(?,?,?,?,?,?,?)",
                                        arrayOf(row.path,seriesId,seriesName,charId,charName,foldSeries(seriesName),foldSeries(charName)))
                                }
                            }
                            val score=if(!folder&&order.startsWith("Rating"))rating(c,row,artwork)else null
                            val sort=when(order){
                                "Random"->shuffle(seed,row.objectId.takeIf{it.toLongOrNull()?.let{n->n>0L}==true}?:row.path)
                                "Name A–Z","Name Z–A"->naturalKey(row.name)
                                "Folder order"->(ancestorOrder.get(row.parent)?:index.galleryAncestorOrder(path,row.parent,frontier.generation,frontier.revision).also{ancestorOrder.put(row.parent,it)})+
                                    FgTeraboxSearchIndex.listingOrderComponent(row.listingRank,row.name)
                                else->row.path
                            }
                            db.execSQL("INSERT INTO rows VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",arrayOf(row.path,row.name,row.kind,row.size,row.modified,row.objectId,row.parent,row.page,row.checksum,if(folder)1 else 0,sort,score))
                        }
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                    edge=source.nextAfter.orEmpty()
                }while(edge.isNotEmpty())
                // Immutable contiguous ordinal index, calculated once by SQLite's disk-backed sort.
                val orderBy=when(order){
                    "Folder order"->"sort ASC,path"
                    "Name Z–A"->"folder DESC,sort DESC,name DESC,path"
                    "Rating high–low"->"folder DESC,rating IS NULL,rating DESC,path"
                    "Rating low–high"->"folder DESC,rating IS NULL,rating ASC,path"
                    else->"folder DESC,sort ASC,name ASC,path"
                }
                db.execSQL("CREATE TABLE sequence(position INTEGER PRIMARY KEY,path TEXT NOT NULL UNIQUE)")
                db.execSQL("INSERT INTO sequence(path) SELECT path FROM rows ORDER BY $orderBy")
                if(series){
                    db.execSQL("CREATE INDEX series_members ON membership(series,character,path)")
                    db.execSQL("CREATE INDEX series_paths ON membership(series,path)")
                    check("illustration-context-v2:"+StandaloneRuntime.nexusGallerySeriesRevision(c)==knowledgeRevision){"Series knowledge changed; retry"}
                }
            }
            if(!series)snapshots[signature]=id
            return id
        }catch(failure:Throwable){SQLiteDatabase.deleteDatabase(target);throw failure}
    }
    private fun foldSeries(value:String)=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT)
    fun seriesGroups(c:Context,snapshot:SeriesSnapshot,scope:String,path:String,series:String?,
                     query:String,after:SeriesGroup?,limit:Int):SeriesPage<SeriesGroup> {
        require(limit in 1..256)
        return withSeries(c,snapshot,scope,path){db->
            val id=if(series==null)"series" else "character"
            val name=if(series==null)"series_name" else "character_name"
            val fold=if(series==null)"series_fold" else "character_fold"
            val where=if(series==null)"" else "WHERE series=? AND character<>'~unidentified'"
            val args=mutableListOf<String>()
            series?.let{args+=it}
            val cursor=if(after==null)"" else " AND (name COLLATE NOCASE>? OR (name COLLATE NOCASE=? AND id>?))"
            args+=foldSeries(query.trim())
            after?.let{args+=listOf(it.name,it.name,it.id)}
            args+=(limit+1).toString()
            val rows=db.rawQuery("SELECT id,name FROM (SELECT $id AS id,MAX($name) AS name,MAX($fold) AS folded FROM membership $where GROUP BY $id) "+
                "WHERE instr(folded,?)>0"+cursor+" ORDER BY name COLLATE NOCASE,id LIMIT ?",args.toTypedArray()).use{r->
                buildList{while(r.moveToNext())add(SeriesGroup(r.getString(0),r.getString(1)))}
            }
            SeriesPage(rows.take(limit),rows.size>limit)
        }
    }
    fun seriesDirectOriginals(c:Context,snapshot:SeriesSnapshot,scope:String,path:String,series:String,after:String,
                              limit:Int):SeriesPage<FgTeraboxSearchIndex.HomeMedia>{
        require(limit in 1..256)
        return withSeries(c,snapshot,scope,path){db->
            val rows=db.rawQuery("SELECT r.path,r.name,r.kind,r.bytes,r.modified,r.object_id,r.parent,r.page,r.checksum "+
                "FROM membership m JOIN rows r ON r.path=m.path WHERE m.series=? AND m.character='~unidentified' AND m.path>? "+
                "AND NOT EXISTS(SELECT 1 FROM membership actual WHERE actual.path=m.path AND actual.series=m.series AND actual.character<>'~unidentified') "+
                "ORDER BY m.path LIMIT ?",arrayOf(series,after,(limit+1).toString())).use{r->
                buildList{while(r.moveToNext())add(FgTeraboxSearchIndex.HomeMedia(scope,r.getString(0),r.getString(1),r.getString(2),
                    r.getLong(3),r.getLong(4),r.getString(5),r.getString(6),r.getInt(7),r.getString(8)))}
            }
            SeriesPage(rows.take(limit),rows.size>limit)
        }
    }
    fun seriesRepresentative(c:Context,snapshot:SeriesSnapshot,scope:String,path:String,series:String?,group:String,
                             after:String="",limit:Int=32,exactPath:String?=null):SeriesPage<FgTeraboxSearchIndex.HomeMedia>{
        require(limit in 1..256)
        val prepared=c.getDatabasePath("nexus-preview-preparation-v1.db")
        if(!prepared.isFile)return SeriesPage(emptyList(),false)
        return withSeries(c,snapshot,scope,path){db->
            // Join just local verified-readiness metadata by exact path.
            // No original fetch; the caller checks the candidate's actual
            // revision and durable derivative before displaying pixels.
            db.execSQL("ATTACH DATABASE ? AS prepared",arrayOf(prepared.absolutePath))
            val condition=if(series==null)"m.series=?" else "m.series=? AND m.character=?"
            val args=(if(series==null)listOf(group)else listOf(series,group))+listOf(exactPath?:after,scope,scope,(limit+1).toString())
            val rows=db.rawQuery("SELECT DISTINCT r.path,r.name,r.kind,r.bytes,r.modified,r.object_id,r.parent,r.page,r.checksum "+
                "FROM membership m JOIN rows r ON r.path=m.path WHERE $condition AND m.path"+(if(exactPath==null)">?" else "=?")+" "+
                "AND (EXISTS(SELECT 1 FROM prepared.preview_results p WHERE p.scope=? AND p.path=m.path AND p.ready=1) "+
                "OR EXISTS(SELECT 1 FROM prepared.banner_adoptions p WHERE p.scope=? AND p.path=m.path)) "+
                "ORDER BY m.path LIMIT ?",args.toTypedArray()).use{r->
                buildList{while(r.moveToNext())add(FgTeraboxSearchIndex.HomeMedia(scope,r.getString(0),r.getString(1),r.getString(2),
                    r.getLong(3),r.getLong(4),r.getString(5),r.getString(6),r.getInt(7),r.getString(8)))}
            }
            SeriesPage(rows.take(limit),rows.size>limit)
        }
    }
    fun seriesOriginals(c:Context,snapshot:SeriesSnapshot,scope:String,path:String,series:String,character:String,after:String,
                        limit:Int):SeriesPage<FgTeraboxSearchIndex.HomeMedia> {
        require(limit in 1..256)
        return withSeries(c,snapshot,scope,path){db->
            val rows=db.rawQuery("SELECT r.path,r.name,r.kind,r.bytes,r.modified,r.object_id,r.parent,r.page,r.checksum "+
                "FROM membership m JOIN rows r ON r.path=m.path WHERE m.series=? AND m.character=? AND m.path>? "+
                "ORDER BY m.path LIMIT ?",arrayOf(series,character,after,(limit+1).toString())).use{r->
                buildList{while(r.moveToNext())add(FgTeraboxSearchIndex.HomeMedia(scope,r.getString(0),r.getString(1),r.getString(2),
                    r.getLong(3),r.getLong(4),r.getString(5),r.getString(6),r.getInt(7),r.getString(8)))}
            }
            SeriesPage(rows.take(limit),rows.size>limit)
        }
    }
    private fun <T> withSeries(c:Context,snapshot:SeriesSnapshot,scope:String,path:String,read:(SQLiteDatabase)->T):T {
        val target=file(c,snapshot.id)
        if(!target.isFile)throw IOException("Series view expired; reopen folder")
        target.setLastModified(System.currentTimeMillis())
        return SQLiteDatabase.openDatabase(target.path,null,SQLiteDatabase.OPEN_READONLY).use{db->
            check(db.rawQuery("SELECT 1 FROM binding WHERE scope=? AND folder=? AND revision=?",arrayOf(scope,path,snapshot.inventoryRevision.toString())).use{it.moveToFirst()})
            read(db)
        }
    }
    fun closeSeries(c:Context,snapshot:SeriesSnapshot){SQLiteDatabase.deleteDatabase(file(c,snapshot.id))}
    fun read(c:Context,scope:String,path:String,encoded:String,limit:Int):FgTeraboxSearchIndex.RetainedDirectoryPage {
        val cursor=JSONObject(encoded);val id=cursor.getString("galleryView");val offset=cursor.getLong("offset")
        require(offset>=0&&limit in 1..256)
        val target=file(c,id);if(!target.isFile)throw IOException("Gallery view expired; reopen folder")
        target.setLastModified(System.currentTimeMillis())
        SQLiteDatabase.openDatabase(target.path,null,SQLiteDatabase.OPEN_READONLY).use{db->
            val binding=db.rawQuery("SELECT generation,revision FROM binding WHERE scope=? AND folder=?",arrayOf(scope,path)).use{r->
                if(!r.moveToFirst())throw IOException("Gallery view identity changed");r.getInt(0) to r.getLong(1)}
            val rows=db.rawQuery("SELECT r.path,r.name,r.kind,r.bytes,r.modified,r.object_id,r.parent,r.page,r.checksum FROM sequence s JOIN rows r ON r.path=s.path WHERE s.position>? ORDER BY s.position LIMIT ?",arrayOf(offset.toString(),(limit+1).toString())).use{r->
                buildList{while(r.moveToNext())add(FgTeraboxSearchIndex.HomeMedia(scope,r.getString(0),r.getString(1),r.getString(2),r.getLong(3),r.getLong(4),r.getString(5),r.getString(6),r.getInt(7),r.getString(8)))}}
            val next=if(rows.size>limit)JSONObject().put("galleryView",id).put("offset",offset+limit).toString()else null
            return FgTeraboxSearchIndex.RetainedDirectoryPage(rows.take(limit),next,binding.first,binding.second,
                JSONObject().put("galleryView",id).put("offset",0).toString())
        }
    }
}
