package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog as NativeAlertDialog
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlin.math.roundToInt
import androidx.compose.foundation.lazy.items
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runInterruptible
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import com.ailm.android.runtime.FusionSmartCollections
import com.ailm.android.runtime.FusionCollectionOrder
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

private val collectionReads = CollectionReadGate()

private suspend fun <T> collectionQuery(read: () -> T): T =
    retryCollectionRead({ it is SQLiteDatabaseLockedException }) {
        collectionReads.query { runInterruptible(Dispatchers.IO) { read() } }
    }

private fun collectionReadMessage(error: Exception): String = when (error) {
    is SQLiteDatabaseLockedException -> "Collections are busy. Try again shortly."
    is SQLiteException -> "Could not read collections. Please try again."
    else -> "Collections could not be loaded. Please refresh."
}

private data class CollectionMedia(val key:String,val uri:Uri,val title:String,val mime:String,
                                   val sha:String?=null,val imageId:Int?=null,
                                   val continuation:NexusRegistry.Continuation?=null,val bytes:Long=-1,val modified:Long=0,val tie:String=key,
                                   val locationId:Long?=null,val coreEntry:FusionSmartCollections.Entry?=null,
                                   val registryEntry:NexusRegistry.Item?=null,val addedAt:Long=0L)
private data class CollectionCursor(val core:Int?,val local:Long?,val token:String="")
private typealias CollectionChunk=NexusCollectionWindow.Page<CollectionCursor,CollectionMedia>
private data class CollectionPageResult(val pages:List<CollectionChunk>,val coreStamp:String,val localStamp:String)

/** One source-bound read. Never advance a sorted stream past its unrendered
 * tail, keep whole catalogues in composition, or make duplicate suppression
 * depend on whether a matching entry happens to be in the current window. */
private class CollectionPages(
    private val ctx:android.content.Context,
    private val collection:FusionSmartCollections.Collection,
    private val view:FusionCollectionOrder.View
){
    private val manual=collection.kind=="manual"
    private val rule=if(manual)"manual" to collection.id else registryKind(collection.rule)
    private val continued=rule?.first in setOf("continue_reading","continue_watching")
    private val definitions=if(collection in builtins)null else StandaloneRuntime.nexusSmartCollections(ctx)
    private val store=if(manual||collection.rule?.coreRule==true)definitions?:StandaloneRuntime.nexusSmartCollections(ctx)else null
    private val registry=if(rule==null)null else NexusRegistry(ctx)
    private val initial=CollectionCursor(if(store!=null)0 else null,
        if(registry==null)null else if(continued)Long.MAX_VALUE else 0L)

    fun read(start:CollectionCursor?=null,expectedCore:String?=null,expectedLocal:String?=null,
             depth:Int=1,limit:Int=60):CollectionPageResult{
        require(depth in 1..3&&limit in 1..99)
        val core=(definitions?:store)?.viewStamp()?:"none"
        val local=registry?.collectionViewStamp()?:"none"
        check(definitions?.isCurrent(collection)!=false){"Collection definition changed. Choose the collection again."}
        check((expectedCore==null||expectedCore==core)&&(expectedLocal==null||expectedLocal==local)){
            "Collection changed. Refresh the view."
        }
        val pages=mutableListOf<CollectionChunk>()
        var cursor=start?:initial
        for(i in 0 until depth){
            val page=if(continued)continuations(cursor,limit) else members(cursor,limit)
            if(page.rows.isEmpty()&&pages.isNotEmpty()&&page.next==null){
                pages[pages.lastIndex]=pages.last().copy(next=null)
                break
            }
            pages.add(page)
            cursor=page.next?:break
        }
        requireCollectionView(ctx,core,local,continued)
        return CollectionPageResult(pages,core,local)
    }

    /** Never expand all members into a Kotlin list just to count a tile.
     * Compare the rare overlapping canonical links in bounded intersections.
     * Continuations instead require live per-document grant and revision
     * checks; their visible prefix stays labelled as a lower bound. */
    suspend fun total(core:String,local:String):Long? {
        if(continued)return null
        val (artwork,registered)=collectionQuery{
            requireCollectionView(ctx,core,local,false)
            check(definitions?.isCurrent(collection)!=false){"Collection definition changed."}
            val artists=store?.visibleCount(collection,view)?:0L
            val items=if(rule==null)0L else checkNotNull(registry).collectionCount(rule.first,rule.second,view,null)
            artists to items
        }
        var overlap=0L
        if(manual&&artwork>0&&registered>0){
            val prefix="content://"+ctx.packageName+".library/original/"
            var after=""
            while(true){
                val (links,shared)=collectionQuery{
                    requireCollectionView(ctx,core,local,false)
                    val keys=checkNotNull(store).manualOriginalLinks(collection.id,prefix,after,view,96)
                    keys to checkNotNull(registry).collectionCount("manual",collection.id,view,keys)
                }
                overlap=Math.addExact(overlap,shared)
                check(overlap<=minOf(artwork,registered)){"Collection changed while counting."}
                if(links.size<96)break
                check(links.last()>after)
                after=links.last()
            }
        }
        collectionQuery{requireCollectionView(ctx,core,local,false)}
        return Math.addExact(artwork,registered-overlap)
    }

    /** Resolve references through the normal unfiltered population, never
     * through an owner preference alone. Automatic fallback is bounded by
     * stores and candidates, not the position of the first visual member. */
    fun covers(core:String,local:String,choice:NexusCollectionCover?):List<CollectionMedia>{
        if(continued||(!manual&&choice!=null))return emptyList()
        requireCollectionView(ctx,core,local,false)
        check(definitions?.isCurrent(collection)!=false)
        val artwork=when{
            !manual||choice?.artwork==false->emptyList()
            choice==null->checkNotNull(store).page(collection.id,limit=4).entries
            else->listOfNotNull(checkNotNull(store).manualCover(collection.id,choice.id.toInt()))
        }
        val localRows=if(rule==null||choice?.artwork==true)emptyList() else
            checkNotNull(registry).collectionCovers(rule.first,rule.second,choice?.id?:0L).map{localMedia(ctx,it)}
        val links=localRows.filter{it.registryEntry?.boundMembership==false}.map{it.uri.toString()}
        val hidden=if(manual&&links.isNotEmpty())checkNotNull(store).manualVisibleUris(collection.id,links,view)else emptySet()
        requireCollectionView(ctx,core,local,false)
        return artwork.map(::coreMedia)+localRows.filterNot{it.registryEntry?.boundMembership==false&&it.uri.toString() in hidden}
    }

    private fun continuations(cursor:CollectionCursor,limit:Int):CollectionChunk{
        val history=checkNotNull(registry)
        val watching=rule?.first=="continue_watching"
        if(view.order!="Collection order"||view.name.isNotEmpty()||view.minimum!=null||view.maximum!=null){
            val page=history.continuationViewPage(watching,view,cursor.token,limit)
            val next=if(page.hasMore())CollectionCursor(null,Long.MAX_VALUE,page.nextCursor())else null
            return CollectionChunk(cursor,page.items().map(::continuationMedia),next)
        }
        val page=history.continuationPage(watching,checkNotNull(cursor.local),cursor.token,limit)
        val next=if(page.hasMore())CollectionCursor(null,page.nextUpdatedAt(),page.nextKey())else null
        return CollectionChunk(cursor,page.items().map(::continuationMedia),next)
    }

    private fun members(start:CollectionCursor,limit:Int):CollectionChunk{
        val rows=ArrayList<CollectionMedia>(limit)
        var cursor:CollectionCursor?=start
        while(rows.size<limit){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Collection read stopped")
            val current=cursor?:break
            val page=current.core?.let{after->
                val core=checkNotNull(store)
                if(collection.id=="virtual-rated")core.previewRule(checkNotNull(collection.rule),after,limit,view)
                else core.page(collection.id,after,limit,view)
            }
            val core=page?.entries.orEmpty().map(::coreMedia)
            val registered=current.local?.let{after->
                val filter=checkNotNull(rule)
                checkNotNull(registry).collectionPage(filter.first,filter.second,after,limit+1,view)
            }.orEmpty()
            val local=registered.take(limit).map{localMedia(ctx,it)}
            val moreCore=page?.next!=null
            val moreLocal=registered.size>limit
            val slice=collectionPrefix(view.order,core,local,moreCore,moreLocal,limit)
            val uris=slice.rows.filter{it.registryEntry?.boundMembership==false}.map{it.uri.toString()}
            val hidden=if(manual&&uris.isNotEmpty())checkNotNull(store).manualVisibleUris(collection.id,uris,view)else emptySet()
            var consumedCore=0;var consumedLocal=0
            for(row in slice.rows){
                if(row.registryEntry!=null){
                    consumedLocal++
                    if(!row.registryEntry.boundMembership&&row.uri.toString() in hidden)continue
                }else consumedCore++
                rows.add(row)
                if(rows.size==limit)break
            }
            val afterCore=if(consumedCore==core.size&&!moreCore)null
                else core.getOrNull(consumedCore-1)?.imageId?:current.core
            val afterLocal=if(consumedLocal==local.size&&!moreLocal)null
                else local.getOrNull(consumedLocal-1)?.locationId?:current.local
            cursor=if(afterCore==null&&afterLocal==null)null else CollectionCursor(afterCore,afterLocal)
            check(cursor!=current){"Collection cursor changed. Refresh the view."}
        }
        return CollectionChunk(start,rows,cursor)
    }
}
private fun collectionPrefix(order:String,core:List<CollectionMedia>,local:List<CollectionMedia>,
                             moreCore:Boolean,moreLocal:Boolean,limit:Int)=
    NexusCollectionMerge.prefix(core,local,moreCore,moreLocal,limit){a,b->
        if(order=="Collection order")a.addedAt.compareTo(b.addedAt)
        else NexusSearchOrder.compare(order,NexusSearchOrder.Value(a.title,a.bytes,a.modified,false,a.tie),
            NexusSearchOrder.Value(b.title,b.bytes,b.modified,false,b.tie))
    }
private fun continuationMedia(row:NexusRegistry.Continuation):CollectionMedia{
    val uri=row.uri()
    val sha=uri.lastPathSegment?.takeIf{uri.pathSegments.firstOrNull()=="original"&&it.matches(Regex("[0-9a-f]{64}"))}
    return CollectionMedia("continuation:"+uri,uri,row.name(),row.mime(),sha=sha,continuation=row,bytes=row.originalBytes(),modified=row.originalModified())
}
private fun registryKind(rule:FusionSmartCollections.Rule?):Pair<String,String>?=when(rule?.kind){
    "media_type"->"media_type" to rule.value
    "local_rating"->"local_rating" to rule.minRating.toString()
    "offline_pin","continue_reading","continue_watching","related_output"->rule.kind to ""
    else->null
}
private val builtins=listOf(
    FusionSmartCollections.Collection("virtual-watching","Continue watching","smart",FusionSmartCollections.Rule("continue_watching",""),true),
    FusionSmartCollections.Collection("virtual-reading","Continue reading","smart",FusionSmartCollections.Rule("continue_reading",""),true),
    FusionSmartCollections.Collection("virtual-pins","Offline pins","smart",FusionSmartCollections.Rule("offline_pin",""),true),
    FusionSmartCollections.Collection("virtual-editions","Related editions and outputs","smart",FusionSmartCollections.Rule("related_output",""),true),
    FusionSmartCollections.Collection("virtual-rated","Highly rated artwork","smart",FusionSmartCollections.Rule("manual_rating","",80),true)
)
private fun localMedia(ctx:android.content.Context,item:NexusRegistry.Item)=CollectionMedia("sha:"+item.sha256,NexusLibraryProvider.uriFor(ctx,item.sha256),item.displayName,item.mime,item.sha256,
    bytes=item.length,tie="registry:"+item.locationId.toString().padStart(19,'0'),locationId=item.locationId,registryEntry=item,addedAt=item.membershipAddedAt)
private fun coreMedia(item:FusionSmartCollections.Entry)=CollectionMedia("core:"+item.imageId,NexusMediaPreviews.source(item.uri)?:Uri.parse(item.uri),item.filename,item.mime,imageId=item.imageId,
    bytes=item.bytes,modified=item.modified,tie="core:"+item.imageId.toString().padStart(19,'0'),coreEntry=item,addedAt=item.addedAt)

/** Keep the stable Core URI for membership only. A preview, tap or File
 * actions handoff must carry the revision on the actual collection card. */
private fun currentArtworkUri(ctx:android.content.Context,uri:Uri,entry:FusionSmartCollections.Entry):Uri {
    val store=StandaloneRuntime.nexusSmartCollections(ctx)
    check(store.stillVisible(entry)){"Collection item or access changed. Refresh the collection."}
    if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY){
        check(entry.cloud==null){"Collection source changed."}
        if(uri.scheme=="content"&&uri.authority!=ctx.packageName+".library"&&
            android.provider.DocumentsContract.isDocumentUri(ctx,uri)){
            val now=checkNotNull(NexusDeviceRevision.observe(ctx,uri)){"Folder access changed. Reopen the folder."}
            check((entry.bytes<0||now.size()==null||now.size()==entry.bytes)&&
                (entry.modified<=0||now.modified()==null||now.modified()==entry.modified)){"Collection source changed."}
        }
        return uri
    }
    val binding=checkNotNull(entry.cloud){"Refresh the TeraBox catalogue."}
    val file=FgTeraboxDocumentsProvider.scopedFile(uri)
    check(file.scope==binding.account&&file.path==binding.path&&file.size==entry.bytes&&entry.bytes>0&&
        binding.objectId>0&&binding.md5.matches(Regex("[0-9a-f]{32}"))){"Collection source changed."}
    val client=FgTeraboxClient.forScope(ctx,file.scope)
    client.requireScope(file.scope)
    val requested=FgTeraboxDocumentsProvider.revisionForUri(uri)
    val revision=if(entry.modified>0){
        FgCloudRevision.Selection(file.path,binding.objectId,entry.bytes,entry.modified,binding.md5)
    }else{
        // A missing date is not a reason to downgrade the object or digest.
        val bound=NexusViewerOriginalPin().bind(file.scope,file.path,file.size,requested,client.selectedFileDetails(file.path))
        bound.requireRetained(file.scope,file.path,binding.objectId,entry.bytes,binding.md5)
        client.requireScope(file.scope)
        check(store.stillVisible(entry)){"Collection changed. Reopen the collection."}
        bound.deferredRevision()
    }
    check(requested==null||(requested.path==revision.path&&requested.objectId==revision.objectId&&
        requested.size==revision.size&&requested.modified==revision.modified&&requested.matchesChecksum(binding.md5))){
        "Collection revision changed."
    }
    return FgTeraboxDocumentsProvider.uriForAccountSelection(file.scope,revision)
}
/** The content-addressed URI remains the membership key. Resolve the selected
 * location separately, including before serving a cached thumbnail. */
private fun requireCurrentCollectionItem(ctx:android.content.Context,item:CollectionMedia):Uri {
    item.coreEntry?.let{return currentArtworkUri(ctx,item.uri,it)}
    item.continuation?.let{checkPlaybackSource(ctx,it)}
    val entry=item.registryEntry?:return item.uri
    val registry=NexusRegistry(ctx)
    val current=registry.findLocation(entry.locationId,entry.sha256)
    check(current!=null&&current.length==entry.length&&current.mime==entry.mime&&current.displayName==entry.displayName&&
        current.sourceKind==entry.sourceKind&&current.accountKey==entry.accountKey){"Collection location changed."}
    val local=registry.localPresent(current)
    if(current.sourceKind=="cloud-verified"){
        val exact=checkNotNull(registry.exactVerifiedCloudLocation(current)){"Collection proof changed."}
        // A retained offline pin is a local copy of the registered content.
        // A location-qualified cloud URI intentionally requires the remote.
        if(local&&exact.pinned)return NexusLibraryProvider.uriForCollection(ctx,current.sha256,current.locationId,true)
        com.openlocal.office.core.FgTeraboxClient.forScope(ctx,exact.account).requireScope(exact.account)
    }else if(!local){
        val connected=com.openlocal.office.core.FgTeraboxClient.accounts(ctx).map{it.scope}.toSet()
        val remote=listOfNotNull(registry.evictedLocation(current))+registry.verifiedCloudLocations(current.sha256)
        check(remote.any{it.account in connected&&it.length==current.length}){"Collection source unavailable."}
    }
    return NexusLibraryProvider.uriForItem(ctx,current)
}
private fun requireCollectionView(ctx:android.content.Context,core:String,local:String,continued:Boolean){
    if(core!="none")check(core==StandaloneRuntime.nexusSmartCollections(ctx).viewStamp()){"Collection changed."}
    if(local!="none"){
        val registry=NexusRegistry(ctx)
        check(local==(if(continued)registry.historyViewStamp() else registry.collectionViewStamp())){"Collection changed."}
    }
}
private fun coverPreferences(ctx:android.content.Context)=
    ctx.getSharedPreferences("nexus_collection_covers_v1",android.content.Context.MODE_PRIVATE)

/** A weak, unversioned location may be opened normally but cannot be
 * retained as the owner's permanent choice. Check both sides of decode. */
private fun ownerCoverBinding(ctx:android.content.Context,id:String,item:CollectionMedia):NexusCollectionCover {
    val uri=requireCurrentCollectionItem(ctx,item)
    item.registryEntry?.let{entry->
        return NexusCollectionCover.bind(id,false,entry.locationId,item.addedAt,entry.sha256,
            entry.length,entry.sourceKind,entry.accountKey,entry.boundMembership)
    }
    val artwork=checkNotNull(item.coreEntry)
    val source=checkNotNull(StandaloneRuntime.nexusRatingSource(artwork.imageId))
    check(source.uri==artwork.uri)
    val revision=when(uri.authority){
        ctx.packageName+".library"->{
            val actual=NexusLibraryProvider.selectedOriginal(ctx,uri)
            check(source.sha256==null||source.sha256==actual.sha256)
            actual.sha256
        }
        com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY->{
            val file=com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(uri)
            check(file.scope==source.account&&file.path==source.path&&file.size==source.bytes)
            com.openlocal.office.core.FgTeraboxClient.forScope(ctx,file.scope).requireScope(file.scope)
            check(StandaloneRuntime.nexusArtworkCatalogStore().matchesVerifiedBoundOriginal(
                artwork.imageId,source.uri,file.scope,file.path,checkNotNull(source.remoteId),file.size,
                checkNotNull(source.checksum)))
            source.checksum
        }
        else->{
            check(source.account==null)
            val actual=checkNotNull(NexusDeviceRevision.read(ctx,uri))
            check(source.bytes==null||source.bytes==actual.size())
            check((source.modified?:0)<=0||source.modified==actual.modified())
            actual.identity()
        }
    }
    return NexusCollectionCover.bind(id,true,artwork.imageId.toLong(),item.addedAt,
        source.uri,revision,source.account,source.path,source.remoteId)
}

private fun chosenCover(ctx:android.content.Context,id:String,item:CollectionMedia,
                        expected:NexusCollectionCover):Bitmap?{
    if(ownerCoverBinding(ctx,id,item)!=expected)return null
    val bitmap=collectionCover(ctx,item)?:return null
    return bitmap.takeIf{ownerCoverBinding(ctx,id,item)==expected}
}

private fun collectionCover(ctx:android.content.Context,item:CollectionMedia):Bitmap?{
    val exact=requireCurrentCollectionItem(ctx,item)
    val cover=decodeCollectionCover(ctx,item,exact)
    check(requireCurrentCollectionItem(ctx,item)==exact){"Collection source changed."}
    return cover
}
private fun decodeCollectionCover(ctx:android.content.Context,item:CollectionMedia,exact:Uri):Bitmap?{
    return runCatching{
    if(item.sha!=null){
        val original=item.registryEntry?:NexusLibraryProvider.selectedOriginal(ctx,exact)
        return NexusContentThumbnail.loadChecked(ctx,original,retainedPin=NexusLibraryProvider.retainedPin(ctx,exact))
    }
    if(item.mime.startsWith("video/")&&exact.authority!=FgTeraboxDocumentsProvider.AUTHORITY){
        val file=if(exact.scheme=="file")exact.path?.let{java.io.File(it)} else null
        return com.openlocal.office.core.FgRounderVideoPreviews.local(ctx,exact,file?.length()?:-1L,file?.lastModified()?:0L)
            .use{com.openlocal.office.core.FgRounderOriginalPreviews.decodePreview(it)}
    }
    val version=if(exact.authority==FgTeraboxDocumentsProvider.AUTHORITY)FgTeraboxDocumentsProvider.revisionForUri(exact)else null
    val objectId=version?.objectId?.toString().orEmpty()
    val length=version?.size?:item.bytes
    val modified=version?.modified?:item.modified
    if(item.mime.startsWith("image/")||item.mime.startsWith("video/")){
        return NexusMediaPreviews.load(ctx,exact,size=length,modified=modified,objectId=objectId)
    }
    NexusBookCovers.load(ctx,exact,item.title,length,modified,objectId)
    }.getOrNull()
}

@Composable
internal fun NexusCollectionsPane(onOpen:(Uri,String,String,Int)->Unit,onCoreRoute:(String)->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var saved by remember{mutableStateOf<List<FusionSmartCollections.Collection>>(emptyList())}
    var selected by remember{mutableStateOf<FusionSmartCollections.Collection?>(null)}
    var create by remember{mutableStateOf(false)}
    var finding by remember{mutableStateOf("")}
    var definitionAnchor by remember{mutableStateOf<FusionSmartCollections.Collection?>(null)}
    var earlierDefinitions by remember{mutableStateOf(false)}
    var previousDefs by remember{mutableStateOf(false)}
    var readingDefinitions by remember{mutableStateOf(false)}
    var definitionsEpoch by remember{mutableIntStateOf(0)}
    val definitionsScroll=rememberLazyListState()
    var folders by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf("")}
    var retryRead by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var moreDefs by remember{mutableStateOf(false)}
    var previewEpoch by remember{mutableIntStateOf(0)}
    var entries by remember{mutableStateOf<List<CollectionMedia>>(emptyList())}
    val window=remember{NexusCollectionWindow<CollectionCursor,CollectionMedia>()}
    val pager=rememberPagerState(pageCount={entries.size})
    var viewGeneration by remember{mutableIntStateOf(0)}
    var moreBefore by remember{mutableStateOf(false)}
    var moreAfter by remember{mutableStateOf(false)}
    var firstPosition by remember{mutableLongStateOf(0L)}
    var coreStamp by remember{mutableStateOf("")}
    var localStamp by remember{mutableStateOf("")}
    val views=remember{ctx.getSharedPreferences("nexus_collection_views_v1",android.content.Context.MODE_PRIVATE)}
    var order by remember{mutableStateOf("Collection order")}
    var metadata by remember{mutableStateOf(NexusFolderMetadataFilter())}
    var orderMenu by remember{mutableStateOf(false)}
    var filterDialog by remember{mutableStateOf(false)}
    fun select(c:FusionSmartCollections.Collection){
        val saved=runCatching{org.json.JSONObject(views.getString(c.id,"{}").orEmpty())}.getOrDefault(org.json.JSONObject())
        order=saved.optString("order","Collection order").takeIf{it in FusionCollectionOrder.ORDERS}?:"Collection order"
        metadata=runCatching{NexusFolderMetadataFilter(saved.optString("name"),
            if(saved.isNull("minimum"))null else saved.getLong("minimum"),if(saved.isNull("maximum"))null else saved.getLong("maximum"))}.getOrDefault(NexusFolderMetadataFilter())
        selected=c;entries=emptyList();window.clear();moreBefore=false;moreAfter=false;firstPosition=0
        viewGeneration++;coreStamp="";localStamp="";status="";retryRead=false
    }
    fun refresh(anchor:FusionSmartCollections.Collection?=null,backwards:Boolean=false){
        definitionAnchor=anchor;earlierDefinitions=backwards;definitionsEpoch++
        saved=emptyList();previousDefs=false;moreDefs=false;retryRead=false;status=""
    }
    LaunchedEffect(definitionsEpoch,selected?.id,folders){
        if(selected!=null||folders)return@LaunchedEffect
        val term=finding;val anchor=definitionAnchor;val previous=earlierDefinitions
        val reposition=saved.isEmpty()
        readingDefinitions=true
        try{
            if(term.isNotBlank()&&anchor==null)kotlinx.coroutines.delay(180)
            val page=collectionQuery{
                StandaloneRuntime.nexusSmartCollections(ctx).definitionPage(term,anchor,previous)
            }
            if(page.rows.isEmpty()&&anchor!=null){refresh();return@LaunchedEffect}
            saved=page.rows;previousDefs=page.previous;moreDefs=page.next;status="";retryRead=false
            previewEpoch++
            if(reposition)definitionsScroll.requestScrollToItem(0)
        }catch(cancelled:CancellationException){throw cancelled}
        catch(e:Exception){
            saved=emptyList();previousDefs=false;moreDefs=false
            status=if(e is IllegalStateException&&e.message?.startsWith("Collection")==true)
                "The list changed. Refresh collections." else collectionReadMessage(e)
            retryRead=true
        }finally{readingDefinitions=false}
    }
    fun expireSelection(){
        viewGeneration++;entries=emptyList();window.clear()
        moreBefore=false;moreAfter=false;retryRead=true;previewEpoch++
        status="Collection or access changed. Refresh the collection."
    }
    fun showWindow(result:CollectionPageResult,reset:Boolean=false,previous:Boolean=false,replaced:Boolean=false){
        val before=pager.currentPage
        if(!reset&&!replaced&&(pager.isScrollInProgress||!window.retains(before,previous)))return
        val oldKey=if(reset)null else entries.getOrNull(before)?.key
        when{
            reset||replaced->window.replace(result.pages,replaced)
            previous->window.prepend(result.pages.single())
            else->window.append(result.pages.single())
        }
        firstPosition=window.offset;moreBefore=window.previous!=null;moreAfter=window.next!=null
        entries=window.rows
        if(entries.isNotEmpty()&&!pager.isScrollInProgress){
            val retained=entries.indexOfFirst{it.key==oldKey}
            val index=if(reset)0 else if(retained>=0)retained else before.coerceIn(0,entries.lastIndex)
            if(index!=before)pager.requestScrollToPage(index)
        }
        coreStamp=result.coreStamp;localStamp=result.localStamp;status="";retryRead=false
    }
    fun load(reset:Boolean=false,previous:Boolean=false){
        val c=selected?:return
        if(busy)return
        val start=when{
            reset->null
            previous->window.previous?:return
            else->window.next?:return
        }
        val capturedOrder=order;val capturedMetadata=metadata
        val view=FusionCollectionOrder.View(capturedOrder,capturedMetadata.name,capturedMetadata.minimum,capturedMetadata.maximum)
        val expectedCore=if(reset)null else coreStamp
        val expectedLocal=if(reset)null else localStamp
        val generation=viewGeneration
        busy=true;retryRead=false
        scope.launch{
            try{
                val result=collectionQuery{CollectionPages(ctx,c,view).read(start,expectedCore,expectedLocal)}
                if(selected?.id==c.id&&order==capturedOrder&&metadata==capturedMetadata&&viewGeneration==generation){
                    showWindow(result,reset,previous)
                    if(reset)views.edit().putString(c.id,org.json.JSONObject().put("order",order).put("name",metadata.name)
                        .put("minimum",metadata.minimum?:org.json.JSONObject.NULL).put("maximum",metadata.maximum?:org.json.JSONObject.NULL).toString()).apply()
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){
                if(selected?.id==c.id&&order==capturedOrder&&metadata==capturedMetadata&&viewGeneration==generation){
                    if(e is IllegalStateException&&e.message?.startsWith("Collection ")==true)expireSelection()
                    else {status=collectionReadMessage(e);retryRead=true}
                }
            }
            finally{busy=false}
        }
    }
    fun changeCover(c:FusionSmartCollections.Collection,item:CollectionMedia?){
        if(busy||c.kind!="manual")return
        val expectedCore=coreStamp;val expectedLocal=localStamp
        busy=true
        scope.launch{
            try{
                val choice=if(item==null)null else runInterruptible(Dispatchers.IO){
                    requireCollectionView(ctx,expectedCore,expectedLocal,false)
                    val pin=ownerCoverBinding(ctx,c.id,item)
                    checkNotNull(chosenCover(ctx,c.id,item,pin))
                    requireCollectionView(ctx,expectedCore,expectedLocal,false)
                    pin
                }
                if(selected!=c||item!=null&&item !in entries)return@launch
                runInterruptible(Dispatchers.IO){
                    val pref=coverPreferences(ctx)
                    synchronized(pref){
                        val old=pref.getString(c.id,null)
                        if(choice!=null)requireCollectionView(ctx,expectedCore,expectedLocal,false)
                        try{
                            check(pref.edit().putString(c.id,choice?.encoded()).commit())
                            if(choice!=null)requireCollectionView(ctx,expectedCore,expectedLocal,false)
                        }catch(failure:Exception){
                            pref.edit().putString(c.id,old).commit()
                            throw failure
                        }
                    }
                }
                previewEpoch++
                if(selected==c)android.widget.Toast.makeText(ctx,if(item==null)"Automatic cover" else "Collection cover saved",
                    android.widget.Toast.LENGTH_SHORT).show()
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){if(selected==c)status="Couldn’t save a cover. Try an accessible picture, video or book with a confirmed preview."}
            finally{busy=false}
        }
    }
    fun playCollectionVideo(item:CollectionMedia,rule:Pair<String,String>){
        val id=selected?.id?:return
        if(busy)return
        val expectedCore=coreStamp;val expectedLocal=localStamp
        val generation=viewGeneration
        val view=FusionCollectionOrder.View(order,metadata.name,metadata.minimum,metadata.maximum)
        fun current()=selected?.id==id&&generation==viewGeneration&&item in entries&&
            expectedCore==coreStamp&&expectedLocal==localStamp
        busy=true
        scope.launch{
            try{
                val (video,token,partial)=runInterruptible(Dispatchers.IO){
                    requireCollectionView(ctx,expectedCore,expectedLocal,false)
                    val uri=requireCurrentCollectionItem(ctx,item)
                    val original=NexusFileOpen.PlaybackItem(uri,item.mime,item.title,uri.toString())
                    var unavailable=false
                    val snapshot=try{
                        NexusRegistry(ctx).collectionVideoQueue(rule.first,rule.second,view,expectedLocal,original)
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(e:java.io.InterruptedIOException){throw e}
                    catch(e:java.io.IOException){unavailable=true;null}
                    requireCollectionView(ctx,expectedCore,expectedLocal,false)
                    check(requireCurrentCollectionItem(ctx,item)==uri)
                    Triple(original,snapshot,unavailable)
                }
                if(!current())return@launch
                if(partial)android.widget.Toast.makeText(ctx,
                    "Playlist storage unavailable. Playing only this video.",android.widget.Toast.LENGTH_LONG).show()
                if(token!=null)NexusFileOpen.openDeviceSnapshot(ctx as Activity,video,token,-1L)
                else NexusFileOpen.openPlaybackQueue(ctx as Activity,listOf(video),0,-1L,null){current()}
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){if(current())expireSelection()}
            finally{busy=false}
        }
    }
    fun resumeVideo(item:CollectionMedia,record:NexusRegistry.Continuation){
        val id=selected?.id?:return
        if(busy)return
        val expectedCore=coreStamp;val expectedLocal=localStamp
        val generation=viewGeneration
        val original=NexusFileOpen.PlaybackItem(record.uri(),record.mime(),record.name(),record.identity())
        fun current()=selected?.id==id&&generation==viewGeneration&&item in entries&&
            expectedCore==coreStamp&&expectedLocal==localStamp
        busy=true
        scope.launch{
            try{
                val saved=collectionQuery{
                    requireCollectionView(ctx,expectedCore,expectedLocal,true)
                    val binding=checkPlaybackSource(ctx,record)
                    val found=NexusPlaybackQueueStore.resume(ctx,original,binding)
                    requireCollectionView(ctx,expectedCore,expectedLocal,true)
                    found
                }
                if(!current())return@launch
                val queue=saved.snapshot()
                val index=queue?.index()?:0
                val items=queue?.items()?.toMutableList()
                items?.set(index,original)
                if(saved.previousQueueUnavailable())android.widget.Toast.makeText(ctx,
                    "Playing this original. Its earlier queue is unavailable.",android.widget.Toast.LENGTH_SHORT).show()
                NexusFileOpen.openPlaybackQueue(ctx as Activity,items?:listOf(original),index,
                    record.position(),queue?.continuation()){current()}
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){if(current())expireSelection()}
            finally{busy=false}
        }
    }
    fun withCurrent(item:CollectionMedia,action:(Uri)->Unit){
        val id=selected?.id?:return
        if(busy)return
        val expectedCore=coreStamp;val expectedLocal=localStamp
        val continued=item.continuation!=null
        busy=true
        scope.launch{
            try{
                val exact=collectionQuery{
                    requireCollectionView(ctx,expectedCore,expectedLocal,continued)
                    val uri=requireCurrentCollectionItem(ctx,item)
                    requireCollectionView(ctx,expectedCore,expectedLocal,continued)
                    uri
                }
                if(selected?.id==id&&item in entries&&expectedCore==coreStamp&&expectedLocal==localStamp)action(exact)
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){if(selected?.id==id)expireSelection()}
            finally{busy=false}
        }
    }
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME){
                previewEpoch++
                val id=selected?.id
                val expected=coreStamp;val expectedLocal=localStamp
                val continued=selected?.rule?.kind in setOf("continue_reading","continue_watching")
                if(id!=null&&expected.isNotBlank()&&expectedLocal.isNotBlank())scope.launch{
                    val current=try{collectionQuery{requireCollectionView(ctx,expected,expectedLocal,continued)};true}
                        catch(cancelled:CancellationException){throw cancelled}
                        catch(e:Exception){false}
                    if(selected?.id==id&&expected==coreStamp&&expectedLocal==localStamp&&!current)expireSelection()
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    BackHandler(enabled=selected!=null||folders){
        if(selected!=null){selected=null;entries=emptyList();status=""}else folders=false
    }
    if(folders){
        Box(Modifier.fillMaxSize()){
            com.ailm.android.ui.screens.NexusCorePane("Collections",onCoreRoute)
            NexusFloatingPill(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(6.dp)){
                NexusFloatingAction("Back","Back to collections"){folders=false}
            }
        }
        return
    }
    val chosen=selected
    var collectionOptions by remember{mutableStateOf(false)}
    Box(Modifier.fillMaxSize()){
    Column(Modifier.fillMaxSize()){
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(status.isNotEmpty()){
            Text(status,color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(8.dp))
            if(retryRead)TextButton(enabled=!busy,onClick={if(chosen==null)refresh() else load(true)}){Text("Refresh collections")}
        }
        if(chosen==null){
            val ready=!busy&&!readingDefinitions
            val defaults=if(previousDefs)emptyList()else builtins.filter{it.name.contains(finding.trim(),ignoreCase=true)}
            val showNavigation=previousDefs||moreDefs
            val navigation:@Composable ()->Unit={
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    TextButton(enabled=ready&&previousDefs&&saved.isNotEmpty(),onClick={refresh(saved.first(),true)}){Text("Previous")}
                    TextButton(enabled=ready&&moreDefs&&saved.isNotEmpty(),onClick={refresh(saved.last())}){Text("Next")}
                }
            }
            OutlinedTextField(finding,{text->
                if(text.length<=100&&text.none{it.isISOControl()}){finding=text;refresh()}
            },modifier=Modifier.fillMaxWidth().statusBarsPadding().padding(
                start=if(LocalNexusChromeVisible.current)72.dp else 8.dp,end=8.dp),
                singleLine=true,label={Text("Find collections")},trailingIcon={
                    if(finding.isNotEmpty())TextButton(onClick={finding="";refresh()}){Text("Clear")}
                })
            if(readingDefinitions)LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(state=definitionsScroll,contentPadding=PaddingValues(8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                if(showNavigation)item{navigation()}
                items(defaults,key={"preset:"+it.id}){c->
                    CollectionRow(c,enabled=ready,revision=previewEpoch){select(c)}
                }
                items(saved,key={"saved:"+it.id}){c->
                    CollectionRow(c,enabled=ready,revision=previewEpoch){select(c)}
                }
                if(ready&&status.isEmpty()&&saved.isEmpty()&&defaults.isEmpty())item{
                    Text("No matching collections",modifier=Modifier.padding(12.dp))
                }
                if(showNavigation)item{navigation()}
            }
        }else if(!chosen.supported){
            Text("This imported collection has an unsupported rule format. Existing records are preserved.",modifier=Modifier.padding(12.dp))
        }else{
            LaunchedEffect(chosen.id){load(true)}
            val collectionRule=if(chosen.kind=="manual")"manual" to chosen.id else registryKind(chosen.rule)
            val canAssemble=collectionRule!=null&&collectionRule.first!="continue_reading"&&
                (collectionRule.first!="media_type"||collectionRule.second=="video")
            var assembling by remember(chosen.id,order,metadata){mutableStateOf(false)}
            if(assembling&&collectionRule!=null){
                val assemblyView=remember(order,metadata){
                    FusionCollectionOrder.View(order,metadata.name,metadata.minimum,metadata.maximum)
                }
                NexusCollectionEpisodePicker(chosen.name,collectionRule,assemblyView){assembling=false}
            }

            val exactCount by key(chosen.id,order,metadata,coreStamp,localStamp){
                produceState<Long?>(null){
                    if(coreStamp.isNotBlank()&&localStamp.isNotBlank()&&moreAfter){
                        try{
                            val view=FusionCollectionOrder.View(order,metadata.name,metadata.minimum,metadata.maximum)
                            val reader=collectionQuery{CollectionPages(ctx,chosen,view)}
                            value=reader.total(coreStamp,localStamp)
                        }catch(cancelled:CancellationException){throw cancelled}
                        catch(_:Exception){value=null} // the page count remains explicitly a lower bound
                    }
                }
            }
            if(entries.isEmpty()&&!busy&&status.isEmpty()){
                if(moreBefore)TextButton(onClick={load(previous=true)}){Text("Previous items")}
                else if(moreAfter)TextButton(onClick={load()}){Text("Continue collection")}
                else Text("No matching indexed items",modifier=Modifier.padding(16.dp))
            }
            if(entries.isNotEmpty()){
                LaunchedEffect(pager.settledPage,pager.isScrollInProgress,entries.size,busy,filterDialog,orderMenu,moreBefore,moreAfter){
                    if(!busy&&!pager.isScrollInProgress&&status.isEmpty()&&!filterDialog&&!orderMenu){
                        if(moreBefore&&pager.settledPage<=3)load(previous=true)
                        else if(moreAfter&&pager.settledPage>=entries.lastIndex-3)load()
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()){
                HorizontalPager(state=pager,contentPadding=PaddingValues(0.dp),pageSpacing=2.dp,modifier=Modifier.fillMaxSize(),key={entries[it].key}){index->
                    val media=entries[index]
                    val preview by key(media.key,coreStamp,localStamp,previewEpoch){produceState<Bitmap?>(null,media.key,previewEpoch){
                        try{value=runInterruptible(Dispatchers.IO){collectionCover(ctx,media)}}
                        catch(cancelled:CancellationException){throw cancelled}
                        catch(_:java.io.IOException){value=null} // no thumbnail; a tap rechecks the same exact source
                        catch(e:Exception){if(selected?.id==chosen.id&&media in entries)expireSelection()}
                    }}
                    Box(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop).clickable(enabled=!busy){
                        val continuation=media.continuation
                        if(continuation!=null&&media.mime.startsWith("video/"))resumeVideo(media,continuation)
                        else if(collectionRule!=null&&media.registryEntry!=null&&media.mime.startsWith("video/"))
                            playCollectionVideo(media,collectionRule)
                        else withCurrent(media){uri->
                            if(continuation==null)onOpen(uri,media.mime,media.title,-1)
                            else NexusFileOpen.resumeReading(ctx as Activity,continuation)
                        }
                    },contentAlignment=Alignment.Center){
                        if(preview!=null)Image(preview!!.asImageBitmap(),media.title,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                        else Text(media.title,modifier=Modifier.padding(12.dp))
                    }
                }
                val current=entries.getOrNull(pager.currentPage)
                if(LocalNexusChromeVisible.current&&current!=null){
                    var mediaOptions by remember{mutableStateOf(false)}
                    NexusFloatingPill(Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(6.dp)){
                        Box{
                            NexusFloatingAction("More","Collection item actions"){mediaOptions=true}
                            DropdownMenu(expanded=mediaOptions,onDismissRequest={mediaOptions=false}){
                                DropdownMenuItem(text={Text(current.title,maxLines=2,overflow=TextOverflow.Ellipsis)},enabled=false,onClick={})
                                val total=exactCount?.toString()?:((firstPosition+entries.size).toString()+if(moreAfter)"+" else "")
                                DropdownMenuItem(text={Text((firstPosition+pager.currentPage+1).toString()+" / "+total)},enabled=false,onClick={})
                                DropdownMenuItem(text={Text("File actions")},onClick={mediaOptions=false;withCurrent(current){uri->NexusFileDetails.show(ctx as android.app.Activity,uri,current.mime,current.title)}})
                                if(canAssemble)DropdownMenuItem(text={Text("Assemble videos")},enabled=!busy,onClick={mediaOptions=false;assembling=true})
                                if(chosen.kind=="manual")DropdownMenuItem(text={Text("Use as collection cover")},enabled=!busy,onClick={
                                    mediaOptions=false;changeCover(chosen,current)
                                })
                                if(chosen.kind=="manual")DropdownMenuItem(text={Text("Remove from collection")},enabled=!busy,onClick={
                                    mediaOptions=false;busy=true
                                    val related=entries.filter{it.key==current.key}
                                    val start=window.first;val depth=window.depth;val generation=viewGeneration
                                    val view=FusionCollectionOrder.View(order,metadata.name,metadata.minimum,metadata.maximum)
                                    val imageIds=related.mapNotNull{it.imageId}.toMutableSet()
                                    val shas=related.mapNotNull{it.sha}.toMutableSet()
                                    if(current.uri.authority==ctx.packageName+".library"&&current.uri.encodedQuery==null&&current.uri.fragment==null&&
                                        current.uri.pathSegments.size==2&&current.uri.pathSegments[0]=="original")
                                        current.uri.lastPathSegment?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}?.let{shas.add(it)}
                                    val expectedCore=coreStamp;val expectedLocal=localStamp
                                    scope.launch{
                                        try{
                                            val rebased=withContext(Dispatchers.IO){
                                                requireCollectionView(ctx,expectedCore,expectedLocal,false)
                                                requireCurrentCollectionItem(ctx,current)
                                                val registry=NexusRegistry(ctx)
                                                val store=StandaloneRuntime.nexusSmartCollections(ctx)
                                                check(shas.size<=1){"Ambiguous collection member"}
                                                val uris=listOf(current.coreEntry?.uri?:current.uri.toString())
                                                // Same lock order as Add. Reject a changed stamp before
                                                // mutation, not merely when rebasing the next page. A
                                                // registry rejection also rolls back the Fusion deletion.
                                                val (nextCore,nextLocal)=store.withManual(chosen){
                                                    val before=store.viewStamp()
                                                    check(before==expectedCore)
                                                    val location=current.registryEntry?.takeIf{it.boundMembership}?.locationId?:0L
                                                    val exact=if(location>0)emptyList() else store.memberIdsForUris(chosen.id,uris)
                                                    check(exact.containsAll(imageIds))
                                                    imageIds.addAll(exact)
                                                    val removed=imageIds.sumOf{store.removeCount(chosen.id,it)}
                                                    val after=store.viewStamp()
                                                    check(removed==imageIds.size&&NexusCollectionEdit.canRebase(expectedCore,before,after,removed))
                                                    val membership=registry.removeCurrentCollectionMember(chosen.id,shas.singleOrNull(),
                                                        expectedLocal,related.any{it.registryEntry!=null}||removed==0,location)
                                                    after to membership
                                                }
                                                Triple(nextCore,nextLocal,nextCore==store.viewStamp()&&nextLocal==registry.collectionViewStamp())
                                            }
                                            if(selected?.id==chosen.id&&viewGeneration==generation){
                                                if(rebased.third&&start!=null&&depth>0){
                                                    // The removed row may have been a keyset tail. Re-read only
                                                    // the resident pages from their surviving *previous* key.
                                                    val refreshed=collectionQuery{
                                                        CollectionPages(ctx,chosen,view).read(start,rebased.first,rebased.second,depth)
                                                    }
                                                    if(selected?.id==chosen.id&&viewGeneration==generation)
                                                        showWindow(refreshed,replaced=true)
                                                }else {expireSelection();status="Membership removed. The collection also changed; refresh to load more."}
                                            }
                                        }catch(cancelled:CancellationException){throw cancelled}
                                        catch(e:Exception){
                                            // Separate databases: a process interruption can land between
                                            // commits. Never replay or report success from a stale card.
                                            if(selected?.id==chosen.id){
                                                expireSelection()
                                                status="Collection changed or removal was interrupted. Refresh to check membership."
                                            }
                                        }
                                        finally{busy=false}
                                    }
                                })
                            }
                        }
                    }
                }
                }
            }
        }
    }
    if(LocalNexusChromeVisible.current)NexusFloatingPill(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(6.dp)){
        Box{
            NexusFloatingAction("Folder","Collection navigation and options"){collectionOptions=true}
            DropdownMenu(expanded=collectionOptions,onDismissRequest={collectionOptions=false}){
                if(chosen!=null){
                    DropdownMenuItem(text={Text(chosen.name)},enabled=false,onClick={})
                    DropdownMenuItem(text={Text("All collections")},onClick={collectionOptions=false;selected=null;entries=emptyList();status=""})
                    if(chosen.kind=="manual"&&coverPreferences(ctx).contains(chosen.id))
                        DropdownMenuItem(text={Text("Restore automatic cover")},enabled=!busy,onClick={collectionOptions=false;changeCover(chosen,null)})
                    DropdownMenuItem(text={Text("Refresh")},enabled=!busy,onClick={collectionOptions=false;load(true)})
                    DropdownMenuItem(text={Text(if(order=="Collection order"&&chosen.rule?.kind in setOf("continue_reading","continue_watching"))"Last opened" else order)},enabled=!busy,onClick={collectionOptions=false;orderMenu=true})
                    DropdownMenuItem(text={Text(if(metadata.active)"Filters active" else "Filter collection")},enabled=!busy,onClick={collectionOptions=false;filterDialog=true})
                }else{
                    DropdownMenuItem(text={Text("Artwork collections")},onClick={collectionOptions=false;folders=true})
                    DropdownMenuItem(text={Text("New collection")},enabled=!busy,onClick={collectionOptions=false;create=true})
                    DropdownMenuItem(text={Text("Refresh")},enabled=!busy,onClick={collectionOptions=false;refresh()})
                }
            }
        }
    }
    }

    if(create)CreateCollectionDialog(onClose={create=false},onCreated={created->
        create=false;finding="";refresh();select(created)
    })
    if(orderMenu)AlertDialog(onDismissRequest={orderMenu=false},title={Text("Sort collection")},text={
        Column{FusionCollectionOrder.ORDERS.forEach{value->TextButton(enabled=!busy,onClick={orderMenu=false;order=value;entries=emptyList();load(true)}){
            Text(if(value=="Collection order"&&chosen?.rule?.kind in setOf("continue_reading","continue_watching"))"Last opened" else value)
        }}}
    },confirmButton={TextButton(onClick={orderMenu=false}){Text("Cancel")}})
    if(filterDialog)NexusFolderMetadataFilterDialog(metadata,{filterDialog=false},"Filter collection"){value->
        metadata=value;entries=emptyList();load(true)
    }
}
private data class CollectionSummary(
    val candidates:List<CollectionMedia> = emptyList(),
    val count:String = "Loading…",
    val cover:Bitmap? = null,
    val choiceUnavailable:Boolean = false,
    val failed:Boolean = false,
    val more:Boolean = false,
    val core:String = "none",val local:String = "none"
)

/** Sample the same complete set of stores as the collection viewer. A
 * truncated page is a lower bound, never a guessed total or an empty tile. */
private fun collectionSummary(ctx:android.content.Context,c:FusionSmartCollections.Collection):CollectionSummary{
    if(!c.supported)return CollectionSummary(count="Imported rule unavailable")
    val result=CollectionPages(ctx,c,FusionCollectionOrder.View()).read(limit=8)
    val page=result.pages.single()
    return CollectionSummary(page.rows,collectionCount(page.rows.size,page.next!=null),more=page.next!=null,
        core=result.coreStamp,local=result.localStamp)
}

private fun collectionContext(c:FusionSmartCollections.Collection):String=when(c.rule?.kind){
    "continue_watching","continue_reading"->"Last opened"
    "local_rating","manual_rating"->"Rated "+c.rule?.minRating+" or higher"
    "offline_pin"->"Pinned for offline use"
    "related_output"->"Linked originals"
    "media_type"->c.rule?.value.orEmpty()
    "character","series","tag","artist"->"By "+c.rule?.kind
    else->if(c.kind=="manual")"Manual" else "Imported"
}

@Composable
private fun CollectionRow(c:FusionSmartCollections.Collection,enabled:Boolean,revision:Int,onOpen:()->Unit){
    val ctx=LocalContext.current
    var retry by remember(c.id){mutableIntStateOf(0)}
    val summary by key(c,revision,retry){produceState(CollectionSummary(),c,revision,retry){
        try{
            val snapshot=collectionQuery{collectionSummary(ctx,c)}
            value=snapshot
            coroutineScope{
                if(snapshot.more)launch{
                    val reader=collectionQuery{CollectionPages(ctx,c,FusionCollectionOrder.View())}
                    val total=reader.total(snapshot.core,snapshot.local)
                    if(total!=null)value=value.copy(count=collectionCount(total,false))
                }
                // Never serialize a decode or provider access behind the read gate.
                val reader=collectionQuery{CollectionPages(ctx,c,FusionCollectionOrder.View())}
                val tried=mutableSetOf<String>()
                suspend fun attempt(items:List<CollectionMedia>,choice:NexusCollectionCover?=null):Boolean{
                    for(item in items){
                        if(!tried.add(item.key))continue
                        val bitmap=try{runInterruptible(Dispatchers.IO){
                            if(choice==null)collectionCover(ctx,item)else chosenCover(ctx,c.id,item,choice)
                        }}catch(cancelled:CancellationException){throw cancelled}
                        catch(_:Exception){null}
                        collectionQuery{requireCollectionView(ctx,snapshot.core,snapshot.local,
                            c.rule?.kind in setOf("continue_reading","continue_watching"))}
                        if(bitmap!=null){value=value.copy(cover=bitmap);return true}
                    }
                    return false
                }
                if(c.kind=="manual"){
                    val raw=withContext(Dispatchers.IO){coverPreferences(ctx).getString(c.id,null)}
                    if(raw!=null){
                        val chosen=NexusCollectionCover.decode(raw)
                        if(chosen!=null&&attempt(collectionQuery{reader.covers(snapshot.core,snapshot.local,chosen)},chosen))
                            return@coroutineScope
                        value=value.copy(choiceUnavailable=true)
                    }
                }
                if(!attempt(snapshot.candidates)&&snapshot.more)
                    attempt(collectionQuery{reader.covers(snapshot.core,snapshot.local,null)})
            }
        }catch(cancelled:CancellationException){throw cancelled}
        catch(error:Exception){value=CollectionSummary(count=collectionReadMessage(error),failed=true)}
    }}
    Surface(shape=androidx.compose.foundation.shape.RoundedCornerShape(12.dp),color=MaterialTheme.colorScheme.surfaceVariant){
        Row(Modifier.fillMaxWidth().clickable(enabled=enabled,onClick=onOpen).padding(12.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            summary.cover?.let{Image(it.asImageBitmap(),null,Modifier.size(64.dp),contentScale=ContentScale.Crop)}
            Column(Modifier.weight(1f)){
                Text(c.name,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleSmall)
                val titles=summary.candidates.take(2).joinToString(" · "){it.title.substringAfterLast('/')}
                if(titles.isNotBlank())Text(titles,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium)
                if(summary.choiceUnavailable)Text("Chosen cover unavailable",style=MaterialTheme.typography.bodySmall)
                Text(if(!c.supported||summary.failed)summary.count else summary.count+" · "+collectionContext(c),
                    style=MaterialTheme.typography.bodySmall,color=if(summary.failed)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if(summary.failed)TextButton(enabled=enabled,onClick={retry++}){Text("Retry")}
        }
    }
}
@Composable
private fun CreateCollectionDialog(onClose:()->Unit,onCreated:(FusionSmartCollections.Collection)->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var name by remember{mutableStateOf("")}
    var type by remember{mutableStateOf("manual")}
    var openType by remember{mutableStateOf(false)}
    var query by remember{mutableStateOf("")}
    var choice by remember{mutableStateOf<FusionSmartCollections.Option?>(null)}
    var anchor by remember(type,query){mutableStateOf<FusionSmartCollections.Option?>(null)}
    var backwards by remember(type,query){mutableStateOf(false)}
    var page by remember(type,query,anchor,backwards){mutableStateOf<FusionSmartCollections.OptionPage?>(null)}
    var rating by remember{mutableFloatStateOf(80f)}
    var requireRating by remember(type){mutableStateOf(false)}
    var media by remember{mutableStateOf("books")}
    var busy by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf("")}
    val canonical=type in setOf("character","series","tag","artist")
    val types=remember{linkedMapOf(
        "manual" to "I’ll choose the items","character" to "Character","series" to "Series",
        "tag" to "Artwork tag","artist" to "Artist","manual_rating" to "My artwork ratings",
        "local_rating" to "My file ratings","media_type" to "Type of file","offline_pin" to "Offline pins",
        "continue_reading" to "Continue reading","continue_watching" to "Continue watching","related_output" to "Related editions"
    )}
    val list=rememberLazyListState()
    LaunchedEffect(type,query,anchor,backwards){
        if(canonical){
            val kind=type;val term=query;val boundary=anchor;val previous=backwards
            try{
                if(boundary==null)kotlinx.coroutines.delay(200)
                page=collectionQuery{StandaloneRuntime.nexusSmartCollections(ctx).optionPage(kind,term,boundary,previous)}
                if(boundary!=null)list.scrollToItem(0)
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){status=if(e is IllegalStateException||e is IllegalArgumentException)
                e.message?:"Choices unavailable" else "Couldn’t load choices. Try another search."}
        }
    }
    AlertDialog(onDismissRequest={if(!busy)onClose()},title={Text("New collection")},text={
        LazyColumn(Modifier.heightIn(max=480.dp),state=list,verticalArrangement=Arrangement.spacedBy(6.dp)){
            item{OutlinedTextField(name,{name=it;status=""},enabled=!busy,label={Text("Name")},singleLine=true)}
            item{
                Box{
                    OutlinedButton(enabled=!busy,onClick={openType=true}){Text(types.getValue(type)+"  ▾")}
                    DropdownMenu(expanded=openType,onDismissRequest={openType=false}){
                        types.forEach{(id,title)->
                            DropdownMenuItem(text={Text(title)},onClick={
                                openType=false;type=id;query="";choice=null;status=""
                            })
                        }
                    }
                }
            }
            if(status.isNotEmpty())item{Text(status,color=MaterialTheme.colorScheme.error)}
            if(type=="manual")item{Text("Open an original and choose Add to collection.",style=MaterialTheme.typography.bodySmall)}
            if(canonical)item{
                Row(verticalAlignment=Alignment.CenterVertically){
                    Checkbox(checked=requireRating,onCheckedChange={requireRating=it},enabled=!busy)
                    Text("Also filter by my rating")
                }
            }
            if(type=="manual_rating"||type=="local_rating"||canonical&&requireRating)item{
                Text("My rating: "+rating.roundToInt()+" or higher")
                Slider(rating,{rating=it},valueRange=0f..100f,steps=99,enabled=!busy)
                Text("Unrated items stay out, even at 0.",style=MaterialTheme.typography.bodySmall)
            }
            if(type=="media_type")items(listOf("image","video","audio","books","assets")){m->
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(enabled=!busy){media=m},verticalAlignment=Alignment.CenterVertically){
                    RadioButton(selected=media==m,onClick=null,enabled=!busy)
                    Text(m.replaceFirstChar{it.uppercaseChar()})
                }
            }
            if(canonical){
                item{OutlinedTextField(query,{query=it;choice=null;status=""},enabled=!busy,label={Text("Name, alias or ID")},singleLine=true)}
                choice?.let{picked->item{Text("Selected: "+picked.title+" · "+picked.id)}}
                val options=page
                if(options==null&&status.isEmpty())item{LinearProgressIndicator(Modifier.fillMaxWidth())}
                if(options!=null){
                    val navigation:@Composable ()->Unit={
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            TextButton(enabled=options.previous&&!busy&&options.rows.isNotEmpty(),
                                onClick={status="";anchor=options.rows.first();backwards=true}){Text("Previous")}
                            TextButton(enabled=options.next&&!busy&&options.rows.isNotEmpty(),
                                onClick={status="";anchor=options.rows.last();backwards=false}){Text("Next")}
                        }
                    }
                    if(options.rows.isEmpty())item{Text("No matches. Try another name or ID.")}
                    if(options.previous||options.next)item{navigation()}
                    items(options.rows,key={"choice:"+it.id}){opt->
                        TextButton(enabled=!busy,onClick={choice=opt;status=""},modifier=Modifier.fillMaxWidth()){
                            Column(Modifier.fillMaxWidth()){
                                Text(opt.title)
                                Text(opt.id,style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if(options.previous||options.next)item{navigation()}
                }
            }
        }
    },confirmButton={TextButton(enabled=name.isNotBlank()&&!busy&&(!canonical||choice!=null),onClick={
        val selected=choice
        val title=name.trim()
        val rule=when{
            type=="manual"->null
            canonical->FusionSmartCollections.Rule(type,checkNotNull(selected).id,if(requireRating)rating.roundToInt() else -1)
            type=="manual_rating"||type=="local_rating"->FusionSmartCollections.Rule(type,"",rating.roundToInt())
            type=="media_type"->FusionSmartCollections.Rule(type,media)
            else->FusionSmartCollections.Rule(type,"")
        }
        busy=true
        scope.launch{
            try{
                val id=withContext(Dispatchers.IO){StandaloneRuntime.nexusSmartCollections(ctx).create(title,rule,selected)}
                onCreated(FusionSmartCollections.Collection(id,title,if(rule==null)"manual" else "smart",rule,true))
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){
                status=if(e is SQLiteException)"Save interrupted. Refresh before trying again."
                    else e.message?:"Collection not saved"
                list.scrollToItem(0)
            }finally{busy=false}
        }
    }){Text("Create")}},dismissButton={TextButton(enabled=!busy,onClick=onClose){Text("Cancel")}})
}

object NexusCollectionActions{
    private val worker=Executors.newSingleThreadExecutor()
    private data class Member(
        val core:FusionSmartCollections.Entry?=null,val sha:String?=null,val location:Long=0,
        val remote:NexusCloudOperations.Remote?=null,val device:NexusDeviceRevision.Observation?=null
    )
    private fun resolve(ctx:android.content.Context,uri:Uri,mime:String):Member{
        val images=mime.startsWith("image/")
        val store=StandaloneRuntime.nexusSmartCollections(ctx)
        if(uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
            val remote=NexusCloudIdentity.selected(ctx,uri)
            if(images){
                val stored=NexusCloudIdentity.boundArtwork(ctx,uri,remote)
                if(stored!=null){
                    val core=store.directEntry(stored.uri)
                    check(core!=null&&core.imageId==stored.imageId){"Artwork identity changed. Open it again."}
                    return Member(core=core,remote=remote)
                }
            }
            val selected=NexusCloudIdentity.verifiedRegistration(ctx,remote)
                ?:error("Verify this TeraBox original in File actions before adding it.")
            return Member(sha=selected.sha256,location=selected.locationId,remote=remote)
        }
        val registered=if(NexusArchiveOperation.available(ctx,uri))NexusLibraryProvider.selectedOriginal(ctx,uri)else null
        if(registered!=null)requireCurrentCollectionItem(ctx,localMedia(ctx,registered))
        if(images){
            val core=store.directEntry(uri.toString())?:if(uri.scheme=="file")uri.path?.let(store::directEntry)else null
            if(core!=null){
                val observed=NexusDeviceRevision.observe(ctx,uri)
                val bytes=observed?.size();val modified=observed?.modified()
                check((bytes==null||core.bytes<0||core.bytes==bytes)&&(modified==null||core.modified<=0||core.modified==modified)){
                    "The document changed. Refresh its folder before adding."
                }
                return Member(core=core,device=observed)
            }
        }
        check(registered!=null){"Open the registered original or add this folder to Library first."}
        return Member(sha=registered.sha256,location=if(uri.getQueryParameter("location")==null)0L else registered.locationId)
    }
    fun add(activity:Activity,uri:Uri,mime:String){
        val ctx=activity.applicationContext
        fun feedback(message:String){
            if(!activity.isFinishing&&!activity.isDestroyed)
                NativeAlertDialog.Builder(activity).setMessage(message).setPositiveButton("Close",null).show()
        }
        fun save(row:FusionSmartCollections.Collection,expected:Member){
            worker.execute{
                val added=runCatching{
                    check(resolve(ctx,uri,mime)==expected){"The original changed. Reopen it before adding."}
                    val store=StandaloneRuntime.nexusSmartCollections(ctx)
                    store.withManual(row){
                        val core=expected.core
                        if(core!=null){
                            check(store.stillVisible(core)){"Artwork or access changed. Open it again."}
                            expected.remote?.let{remote->
                                val canonical=com.openlocal.office.core.FgTeraboxDocumentsProvider.uriForAccount(remote.account,remote.path,remote.bytes)
                                val current=StandaloneRuntime.nexusStoredCloudArtwork(ctx,uri.toString(),canonical.toString(),remote.account,
                                    remote.path,remote.fsId,remote.bytes,remote.md5)
                                check(current!=null&&current.imageId==core.imageId&&current.uri==core.uri){"Cloud binding changed. Open it again."}
                            }
                            store.add(row.id,core.imageId)
                        }else NexusRegistry(ctx).addCollectionMember(row.id,checkNotNull(expected.sha),expected.location)
                    }
                }
                activity.runOnUiThread{
                    feedback(added.fold({"Added to "+row.name+"."},{
                        if(it is IllegalStateException)it.message?:"Membership not saved."
                        else "Check membership in "+row.name+" before retrying."
                    }))
                }
            }
        }
        chooseManual(activity,{resolve(ctx,uri,mime)},::save)
    }

    /** One explicit set of already registered device locations. The same
     * manual definition picker is used as for a single file's actions. */
    internal fun addRegistered(activity:Activity,items:List<NexusRegistry.Item>,completed:()->Unit){
        if(items.isEmpty())return
        val ctx=activity.applicationContext
        val selected=items.toList()
        chooseManual(activity,{
            check(selected.mapTo(HashSet()){it.sha256}.size==selected.size){
                "Two selected locations contain the same original. Choose one location for each original."
            }
            selected
        }){row,originals->
            NativeAlertDialog.Builder(activity).setTitle("Add "+originals.size+" selected originals?")
                .setMessage(NexusDeviceRootLabel.literal(row.name)+" · "+row.id.takeLast(8)+"\n\nThe collection links to the selected device files. No bytes are copied or moved. Existing memberships are kept.")
                .setNegativeButton("Cancel",null).setPositiveButton("Add"){_,_->
                    val stop=java.util.concurrent.atomic.AtomicBoolean(false)
                    val dialog=NativeAlertDialog.Builder(activity).setTitle("Adding to "+row.name)
                        .setMessage("Checking the selected originals…").setCancelable(false)
                        .setNegativeButton("Cancel",null).show()
                    dialog.getButton(NativeAlertDialog.BUTTON_NEGATIVE).setOnClickListener{button->
                        stop.set(true);button.isEnabled=false;dialog.setMessage("Stopping before commit…")
                    }
                    worker.execute{
                        val result=runCatching{
                            StandaloneRuntime.nexusSmartCollections(ctx).withManual(row){
                                NexusRegistry(ctx).addDeviceCollectionMembers(row.id,originals,
                                    {stop.get()||activity.isFinishing||activity.isDestroyed}){checked->
                                    if(checked%64==0)activity.runOnUiThread{
                                        if(!activity.isFinishing&&!activity.isDestroyed&&dialog.isShowing&&!stop.get())
                                            dialog.setMessage("$checked / "+originals.size+" checked")
                                    }
                                }
                            }
                        }
                        activity.runOnUiThread{
                            if(activity.isDestroyed||activity.isFinishing)return@runOnUiThread
                            dialog.dismiss()
                            val message=result.fold({inserted->
                                completed()
                                val previous=originals.size-inserted
                                "$inserted added to "+row.name+"."+(if(previous>0)" $previous already in this collection." else "")
                            },{failure->
                                when(failure){
                                    is java.util.concurrent.CancellationException->"Cancelled. No memberships added."
                                    is SQLiteException->"Check the collection before retrying. Your selection is kept."
                                    is IllegalStateException->failure.message?:"Membership not saved."
                                    else->"Check the collection before retrying. Your selection is kept."
                                }
                            })
                            NativeAlertDialog.Builder(activity).setMessage(message).setPositiveButton("Close",null).show()
                        }
                    }
                }.show()
        }
    }
    /** Creation is a separate, owner-requested definition change. The
     * following membership operation still performs every original check
     * and enters withManual using the returned ID, never a name lookup. */
    private fun newManual(activity:Activity,initial:String,back:()->Unit,
                          use:(FusionSmartCollections.Collection)->Unit){
        val name=android.widget.EditText(activity).apply{
            isSingleLine=true;hint="Collection name";setText(initial);setSelection(text.length)
        }
        val dialog=NativeAlertDialog.Builder(activity).setTitle("New manual collection")
            .setMessage("Create a new collection and continue adding your selection. If adding stops, the empty collection stays in Library.")
            .setView(name).setPositiveButton("Create and use",null)
            .setNegativeButton("Back"){_,_->back()}.setOnCancelListener{back()}.show()
        dialog.getButton(NativeAlertDialog.BUTTON_POSITIVE).setOnClickListener{button->
            val title=name.text.toString().trim()
            if(title.length !in 1..100||title.any{it.isISOControl()}){
                name.error="Use a name of 1 to 100 characters without control characters."
                return@setOnClickListener
            }
            button.isEnabled=false;name.isEnabled=false
            dialog.setCancelable(false)
            dialog.getButton(NativeAlertDialog.BUTTON_NEGATIVE).isEnabled=false
            dialog.setMessage("Creating the collection…")
            worker.execute{
                val result=runCatching{
                    val store=StandaloneRuntime.nexusSmartCollections(activity.applicationContext)
                    val id=store.create(title,null)
                    FusionSmartCollections.Collection(id,title,"manual",null,true).also{check(store.isCurrent(it))}
                }
                activity.runOnUiThread{
                    if(activity.isDestroyed||activity.isFinishing)return@runOnUiThread
                    dialog.dismiss()
                    result.onSuccess(use).onFailure{
                        NativeAlertDialog.Builder(activity).setMessage(
                            "Could not confirm creation. Refresh the list before trying again. No files were added.")
                            .setPositiveButton("Refresh"){_,_->back()}.setNegativeButton("Close",null).show()
                    }
                }
            }
        }
    }

    private fun <T:Any> chooseManual(activity:Activity,resolveSelection:()->T,save:(FusionSmartCollections.Collection,T)->Unit){
        val ctx=activity.applicationContext
        fun feedback(message:String)=NativeAlertDialog.Builder(activity).setMessage(message).setPositiveButton("Close",null).show()
        fun page(member:T?,anchor:FusionSmartCollections.Collection?=null,back:Boolean=false,term:String=""){
            if(activity.isDestroyed||activity.isFinishing)return
            val stopped=java.util.concurrent.atomic.AtomicBoolean(false)
            val reading=NativeAlertDialog.Builder(activity).setMessage("Opening manual collections…")
                .setNegativeButton("Cancel"){_,_->stopped.set(true)}
                .setOnCancelListener{stopped.set(true)}.show()
            worker.execute{
                if(stopped.get()||activity.isFinishing||activity.isDestroyed)return@execute
                val result=runCatching{
                    val selected=member?:resolveSelection()
                    selected to StandaloneRuntime.nexusSmartCollections(ctx).definitionPage(term,anchor,back,manualOnly=true)
                }
                activity.runOnUiThread{
                    if(stopped.get()||activity.isDestroyed||activity.isFinishing)return@runOnUiThread
                    reading.dismiss()
                    result.onFailure{feedback(if(it is SQLiteException)collectionReadMessage(it) else it.message?:"Collection unavailable")}
                    result.onSuccess{(selected,current)->
                        val rows=current.rows
                        fun create()=newManual(activity,term,{page(selected,term=term)}){save(it,selected)}
                        fun search(){
                            val name=android.widget.EditText(activity).apply{
                                isSingleLine=true;setText(term);hint="Collection name"
                            }
                            val search=NativeAlertDialog.Builder(activity).setTitle("Find a manual collection").setView(name)
                                .setNegativeButton("Cancel",null)
                                .setNeutralButton("Show all"){_,_->page(selected)}
                                .setPositiveButton("Search",null).show()
                            search.getButton(NativeAlertDialog.BUTTON_POSITIVE).setOnClickListener{
                                val query=name.text.toString().trim()
                                if(query.length>100||query.any{it.isISOControl()})name.error="Use up to 100 characters without control characters."
                                else{search.dismiss();page(selected,term=query)}
                            }
                        }
                        when{
                            rows.isEmpty()&&anchor!=null->page(selected,term=term)
                            rows.isEmpty()&&term.isBlank()->NativeAlertDialog.Builder(activity)
                                .setMessage("You have no manual collections yet.")
                                .setPositiveButton("New collection"){_,_->create()}.setNegativeButton("Cancel",null).show()
                            rows.isEmpty()->NativeAlertDialog.Builder(activity).setTitle("No manual collections matched")
                                .setItems(arrayOf("New manual collection…","Search again","Show all")){_,index->
                                    when(index){0->create();1->search();else->page(selected)}
                                }.setNegativeButton("Cancel",null).show()
                            else->{
                                // Same-name collections can straddle two
                                // pages. Never depend on neighbours for identity.
                                val labels=rows.map{row->NexusDeviceRootLabel.literal(row.name)+" · "+row.id.takeLast(8)}
                                val dialog=NativeAlertDialog.Builder(activity).setTitle(if(term.isBlank())"Add to collection" else "Matches for “"+NexusDeviceRootLabel.literal(term)+"”")
                                    .setItems((listOf("Find by name…","New manual collection…")+labels).toTypedArray()){_,index->
                                        when(index){0->search();1->create();else->save(rows[index-2],selected)}
                                    }.setNegativeButton("Cancel",null)
                                if(current.previous)dialog.setNeutralButton("Previous"){_,_->page(selected,rows.first(),true,term)}
                                if(current.next)dialog.setPositiveButton("Next"){_,_->page(selected,rows.last(),false,term)}
                                dialog.show()
                            }
                        }
                    }
                }
            }
        }
        page(null)
    }
}
