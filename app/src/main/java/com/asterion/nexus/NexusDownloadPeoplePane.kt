package com.asterion.nexus

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*

private data class PeopleRevision(val change:Long=0,val ready:Boolean=false,val error:String?=null)
@Composable private fun rememberPeopleRevision():PeopleRevision{
    val app=LocalContext.current.applicationContext
    val current by produceState(PeopleRevision(),app){
        var change=0L
        var indexedOnce=false
        var lastDelivery=0L
        while(true){
            try{
                var batch:NexusDownloadPeopleIndex.Advance
                var changed=false
                do{
                    batch=runInterruptible(Dispatchers.IO){NexusDownloadPeopleIndex.advance(app)}
                    changed=changed||batch.processed>0
                    val now=android.os.SystemClock.elapsedRealtime()
                    if(changed&&batch.more&&now-lastDelivery>=700L){
                        // Publish usable partial indexing without declaring a
                        // missing retained anchor absent from an unfinished inventory.
                        change++;value=PeopleRevision(change,indexedOnce);lastDelivery=now;changed=false
                    }
                    yield()
                }while(batch.more)
                if(changed)change++
                indexedOnce=true;value=PeopleRevision(change,true);lastDelivery=android.os.SystemClock.elapsedRealtime()
            }catch(e:CancellationException){throw e}
             catch(e:Exception){value=PeopleRevision(change,false,e.message?:"Directory unavailable")}
            delay(3000)
        }
    }
    return current
}

private typealias PersonWork=NexusDownloadV11Contract.Work
private data class PeopleRoster(val source:NexusDownloadV11Contract.Source,val snapshot:NexusDownloadV11Artworks.ArtistDirectorySnapshot)
private class PeopleRows{
    var rows by mutableStateOf(emptyList<NexusDownloadPerson>())
    var busy by mutableStateOf(false)
    var more by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var offset=0
    var rosterDone=false
    var cursor:NexusDownloadPeopleIndex.PersonCursor?=null
}
private class PersonWorks{
    var rows by mutableStateOf(emptyList<PersonWork>())
    var more by mutableStateOf(true)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var cursor:Long?=null
}
@Composable private fun rememberPersonWorks(person:NexusDownloadPerson,website:String?,revision:PeopleRevision):Pair<PersonWorks,()->Unit>{
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val pages=remember(person.key,website){PersonWorks()}
    val load:()->Unit={
        if(pages.more&&!pages.busy){
            pages.busy=true
            scope.launch{
                try{
                    val next=runInterruptible(Dispatchers.IO){NexusDownloadPeopleIndex.works(app,person,website,pages.cursor)}
                    pages.rows=(pages.rows+next.rows).distinctBy{it.id}
                    pages.cursor=next.next
                    pages.more=next.next!=null
                    pages.error=null
                }catch(e:CancellationException){throw e}catch(e:Exception){pages.error=e.message?:"Catalogue unavailable"}
                finally{pages.busy=false}
            }
        }
    }
    LaunchedEffect(pages,revision.change,revision.ready){
        if(!revision.ready&&revision.change==0L){if(pages.rows.isEmpty())load();return@LaunchedEffect}
        while(pages.busy)delay(20)
        pages.busy=true
        try{
            // The currently loaded prefix is replaced atomically only
            // after real identity/catalogue mutation, not progress ticks.
            // Lazy stable keys retain the visible work through insertions.
            val keep=pages.rows.size.coerceAtLeast(1)
            val fresh=mutableListOf<PersonWork>()
            var cursor:Long?=null
            do{
                val next=runInterruptible(Dispatchers.IO){NexusDownloadPeopleIndex.works(app,person,website,cursor)}
                fresh+=next.rows
                cursor=next.next
            }while(cursor!=null&&fresh.size<keep)
            pages.rows=fresh.distinctBy{it.id}
            pages.cursor=cursor;pages.more=cursor!=null;pages.error=null
        }catch(e:CancellationException){throw e}catch(e:Exception){pages.error=e.message?:"Catalogue unavailable"}
        finally{pages.busy=false}
    }
    return pages to load
}
@Composable private fun PageFailure(error:String?,retry:()->Unit){
    if(error!=null)Text("Retry",Modifier.clickable(onClick=retry).padding(10.dp),color=NexusVisual.accent)
}

@Composable
internal fun NexusDownloadPeoplePane(module:String,website:String?,platform:String,query:String,refresh:Int,
    modifier:Modifier=Modifier,onPerson:(NexusDownloadPerson)->Unit,onWork:(String)->Unit,
    onFollow:(NexusDownloadPerson,Boolean)->Unit,onVerified:(String)->Unit=onWork,topInset:Dp=0.dp){
    val app=LocalContext.current.applicationContext
    val revision=rememberPeopleRevision()
    val roster by produceState<PeopleRoster?>(null,module,website,platform){
        if(module!="Artworks")return@produceState
        while(true){
            try{
                value=runInterruptible(Dispatchers.IO){
                    NexusDownloadPeopleIndex.artSource(app,website,platform)?.let{source->
                        NexusDownloadV11Artworks.artistSnapshot(app,source)?.let{PeopleRoster(source,it)}
                    }
                }
            }catch(e:CancellationException){throw e}catch(_:Exception){}
            delay(3000)
        }
    }
    val pages=remember(module,website,platform,query){PeopleRows()}
    val scope=rememberCoroutineScope()
    suspend fun readNext(target:PeopleRows,retained:PeopleRoster?){
        if(!target.rosterDone&&retained!=null){
            val source=retained.source
            val offset=target.offset
            val batch=runInterruptible(Dispatchers.IO){
                NexusDownloadV11Artworks.artists(app,source,offset,41,query.ifBlank{null},retained.snapshot)
            }
            val artists=batch.take(40).mapNotNull{NexusDownloadPeopleIndex.rosterPerson(source,platform,it)}
            target.rows=(target.rows+artists).distinctBy{it.key}
            target.offset+=minOf(batch.size,40)
            target.rosterDone=batch.size<=40
        }else{
            target.rosterDone=true
            val cursor=target.cursor
            val batch=runInterruptible(Dispatchers.IO){
                NexusDownloadPeopleIndex.page(app,module,website,platform,query,cursor)
            }
            target.rows=(target.rows+batch.rows).distinctBy{it.key}
            target.cursor=batch.next;target.more=batch.next!=null
        }
        target.error=null
    }
    val load:()->Unit={
        if(!pages.busy&&pages.more){
            pages.busy=true
            val retained=roster
            scope.launch{
                try{readNext(pages,retained)}
                catch(e:CancellationException){throw e}catch(e:Exception){pages.error=e.message?:"Directory unavailable"}
                finally{pages.busy=false}
            }
        }
    }
    LaunchedEffect(pages,roster?.snapshot,revision.change,revision.ready){
        if(!revision.ready&&revision.change==0L&&roster==null){if(pages.rows.isEmpty())load();return@LaunchedEffect}
        while(pages.busy)delay(20)
        pages.busy=true
        try{
            val keep=pages.rows.size.coerceAtLeast(1)
            val fresh=PeopleRows()
            do{readNext(fresh,roster)}while(fresh.more&&fresh.rows.size<keep)
            pages.rows=fresh.rows;pages.offset=fresh.offset;pages.cursor=fresh.cursor
            pages.rosterDone=fresh.rosterDone;pages.more=fresh.more;pages.error=null
        }catch(e:CancellationException){throw e}catch(e:Exception){pages.error=e.message?:"Directory unavailable"}
        finally{pages.busy=false}
    }
    val list=rememberLazyListState()
    val ids=pages.rows.map{it.key}
    val restoreScope="gallery-persistent:download-people:"+listOf(module,website,platform,query).joinToString("|")
    NexusRestoreListAnchor(list,ids,restoreScope,revision.ready&&!pages.more,pages.more&&!pages.busy,load)
    val last=list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1
    LaunchedEffect(pages,ids.size,last,pages.more,pages.busy){
        if(pages.more&&!pages.busy&&pages.error==null&&last>=ids.size-4)load()
    }
    LazyColumn(modifier,state=list,contentPadding=PaddingValues(start=12.dp,top=topInset,end=12.dp,bottom=70.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp)){
        items(pages.rows,key={it.key}){person->
            PersonDirectoryRow(person,website,revision,refresh,onPerson,onWork,onFollow,onVerified)
        }
        if(pages.error!=null)item("error"){PageFailure(pages.error,load)}
        if(revision.error!=null)item("index-error"){Text("Preparing the directory · "+revision.error,color=NexusVisual.muted,fontSize=12.sp)}
        if(module=="Audio"&&revision.ready&&!pages.more)item("unbound-audio"){
            UnboundMusicRows(website,revision,refresh,onWork,onVerified)
        }
    }
}

@Composable private fun PersonHeader(person:NexusDownloadPerson,website:String?,revision:PeopleRevision,refresh:Int,
    onPerson:(NexusDownloadPerson)->Unit,onFollow:(NexusDownloadPerson,Boolean)->Unit){
    val app=LocalContext.current.applicationContext
    val current by produceState(person,person.key,person.followed,website,refresh,revision.change){
        value=try{runInterruptible(Dispatchers.IO){NexusDownloadPeopleIndex.current(app,person,website)}}
        catch(e:CancellationException){throw e}catch(_:Exception){person}
    }
    val counts by produceState<NexusDownloadPeopleIndex.Counts?>(null,current.key,website,refresh,revision.change){
        if(current.module in setOf("Cosplays","Porn"))
            value=try{runInterruptible(Dispatchers.IO){NexusDownloadPeopleIndex.counts(app,current,website)}}
            catch(e:CancellationException){throw e}catch(_:Exception){null}
    }
    var actions by remember(current.key){mutableStateOf(false)}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        if(current.avatar!=null){
            val referer=if(current.platform=="Pixiv")"https://www.pixiv.net/"else "https://x.com/"
            NexusDownloadPreview(current.avatar,referer,Modifier.size(38.dp).clickable{onPerson(current)})
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f).clickable{onPerson(current)}){
            Text(current.name,color=NexusVisual.text,fontSize=16.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(current.handle.isNotBlank())Text(if(current.platform=="X")"@"+current.handle.removePrefix("@")else current.handle,
                color=NexusVisual.muted,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            counts?.let{Text("${it.owned} / ${it.complete} works in Gallery",color=NexusVisual.muted,fontSize=11.sp)}
        }
        Box{
            Text("Actions",Modifier.clickable{actions=true}.padding(8.dp),color=NexusVisual.accent,fontSize=13.sp)
            DropdownMenu(expanded=actions,onDismissRequest={actions=false}){
                DropdownMenuItem(text={Text(if(current.followed)"Unfollow"else "Follow")},enabled=current.platform!="X"||current.handle!=current.artistId,
                    onClick={actions=false;onFollow(current,!current.followed)})
            }
        }
    }
}
@Composable private fun PersonDirectoryRow(person:NexusDownloadPerson,website:String?,revision:PeopleRevision,refresh:Int,
    onPerson:(NexusDownloadPerson)->Unit,onWork:(String)->Unit,onFollow:(NexusDownloadPerson,Boolean)->Unit,onVerified:(String)->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        PersonHeader(person,website,revision,refresh,onPerson,onFollow)
        val (pages,load)=rememberPersonWorks(person,website,revision)
        if(person.module=="Audio"){
            // This is a compact preview of the artist's recordings, not an
            // acquisition limit. The artist opens the complete paged list.
            pages.rows.take(3).forEach{work->
                key(work.id){MusicPersonTrack(work,refresh,onWork,onVerified)}
            }
            if(pages.error!=null)PageFailure(pages.error,load)
        }else{
            val list=rememberLazyListState()
            val ids=pages.rows.map{it.id}
            NexusRestoreListAnchor(list,ids,"gallery-persistent:download-strip:"+website.orEmpty()+":"+person.key,
                revision.ready&&!pages.more,pages.more&&!pages.busy,load)
            val last=list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1
            LaunchedEffect(pages,ids.size,last,pages.more,pages.busy){
                if(pages.more&&!pages.busy&&pages.error==null&&last>=ids.size-4)load()
            }
            BoxWithConstraints(Modifier.fillMaxWidth()){
                val tile=(maxWidth-16.dp)/3.3f
                LazyRow(state=list,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    items(pages.rows,key={it.id}){work->
                        PersonMediaTile(work,Modifier.width(tile),refresh,onWork,onVerified,person.module=="Audio")
                    }
                    if(pages.error!=null)item("error"){PageFailure(pages.error,load)}
                }
            }
        }
    }
}
@Composable private fun PersonMediaTile(work:PersonWork,modifier:Modifier,refresh:Int,onWork:(String)->Unit,onVerified:(String)->Unit,music:Boolean){
    val app=LocalContext.current.applicationContext
    val status by produceState<NexusDownloadV11Store.Status?>(null,work.id,refresh){
        value=try{runInterruptible(Dispatchers.IO){NexusDownloadV11Store(app).use{it.status(work.id)}}}
        catch(e:CancellationException){throw e}catch(_:Exception){null}
    }
    Column(modifier){
        Box(Modifier.fillMaxWidth().aspectRatio(if(work.module=="Porn")16f/9f else 1f)){
            NexusDownloadPreview(work,Modifier.fillMaxSize().clickable{onWork(work.id)})
            if(status?.let{it.state=="complete"&&it.verified>0&&it.verified==it.total}==true)
                Text("✓",Modifier.align(Alignment.TopEnd).background(NexusVisual.canvas.copy(alpha=.65f))
                    .clickable{onVerified(work.id)}.padding(5.dp),color=NexusVisual.accent,fontSize=16.sp)
            if(music)NexusDownloadTrackPlay(work,Modifier.align(Alignment.BottomStart).size(40.dp).background(NexusVisual.canvas.copy(alpha=.72f)))
        }
        if(music||work.module=="Porn")Text(work.title,Modifier.clickable{onWork(work.id)}.padding(top=3.dp),
            color=NexusVisual.text,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}
@Composable internal fun NexusDownloadPersonWorksPane(person:NexusDownloadPerson,website:String?,refresh:Int,
    modifier:Modifier=Modifier,onWork:(String)->Unit,onFollow:(NexusDownloadPerson,Boolean)->Unit,onBack:()->Unit,onVerified:(String)->Unit=onWork){
    val revision=rememberPeopleRevision()
    val(pages,load)=rememberPersonWorks(person,website,revision)
    val ids=pages.rows.map{it.id}
    val scope="gallery-persistent:download-person:"+website.orEmpty()+":"+person.key
    Column(modifier.padding(horizontal=12.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            NexusFloatingAction("Back","Back to artist directory",onBack)
            Box(Modifier.weight(1f)){PersonHeader(person,website,revision,refresh,{},onFollow)}
        }
        if(person.module=="Audio"){
            val list=rememberLazyListState()
            NexusRestoreListAnchor(list,ids,scope,revision.ready&&!pages.more,pages.more&&!pages.busy,load)
            val last=list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1
            LaunchedEffect(pages,ids.size,last,pages.more,pages.busy){if(pages.more&&!pages.busy&&pages.error==null&&last>=ids.size-4)load()}
            LazyColumn(state=list,modifier=Modifier.weight(1f),contentPadding=PaddingValues(bottom=70.dp)){
                items(pages.rows,key={it.id}){work->MusicPersonTrack(work,refresh,onWork,onVerified)}
                if(pages.error!=null)item("error"){PageFailure(pages.error,load)}
            }
        }else{
            val grid=rememberLazyGridState()
            NexusRestoreGridAnchor(grid,ids,scope,revision.ready&&!pages.more,pages.more&&!pages.busy,load)
            val last=grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1
            LaunchedEffect(pages,ids.size,last,pages.more,pages.busy){if(pages.more&&!pages.busy&&pages.error==null&&last>=ids.size-6)load()}
            LazyVerticalGrid(GridCells.Fixed(2),modifier=Modifier.weight(1f),state=grid,
                contentPadding=PaddingValues(top=8.dp,bottom=70.dp),horizontalArrangement=Arrangement.spacedBy(7.dp),
                verticalArrangement=Arrangement.spacedBy(7.dp)){
                items(pages.rows,key={it.id}){work->PersonMediaTile(work,Modifier.fillMaxWidth(),refresh,onWork,onVerified,false)}
                if(pages.error!=null)item("error"){PageFailure(pages.error,load)}
            }
        }
    }
}

@Composable private fun MusicPersonTrack(work:PersonWork,refresh:Int,onWork:(String)->Unit,onVerified:(String)->Unit){
    val app=LocalContext.current.applicationContext
    val status by produceState<NexusDownloadV11Store.Status?>(null,work.id,refresh){
        value=try{runInterruptible(Dispatchers.IO){NexusDownloadV11Store(app).use{it.status(work.id)}}}
        catch(e:CancellationException){throw e}catch(_:Exception){null}
    }
    val owned=status?.let{it.state=="complete"&&it.verified>0&&it.verified==it.total}==true
    val duration=remember(work.id,work.metadata){NexusDownloadCataloguePresentation.duration(work)}
    Column(Modifier.fillMaxWidth().padding(vertical=2.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            NexusDownloadTrackPlay(work,Modifier.size(38.dp))
            Text(work.title,Modifier.weight(1f).clickable{onWork(work.id)}.padding(horizontal=5.dp),
                fontSize=14.sp,maxLines=2,overflow=TextOverflow.Ellipsis,color=NexusVisual.text)
            duration?.let{Text(it,color=NexusVisual.muted,fontSize=12.sp,modifier=Modifier.padding(horizontal=5.dp))}
            if(owned)Text("✓",Modifier.clickable{onVerified(work.id)}.padding(6.dp),color=NexusVisual.accent)
            else when(status?.state){
                "in-progress"->Text("↓",Modifier.padding(6.dp),color=NexusVisual.accent,fontSize=16.sp)
                "partial"->Text("${status?.verified}/${status?.total}",Modifier.padding(6.dp),color=NexusVisual.muted,fontSize=12.sp)
                else->Unit
            }
        }
        NexusDownloadTrackProgress(work,Modifier.fillMaxWidth().padding(start=38.dp))
    }
}
@Composable private fun UnboundMusicRows(website:String?,revision:PeopleRevision,refresh:Int,onWork:(String)->Unit,onVerified:(String)->Unit){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val pages=remember(website){PersonWorks()}
    val load:()->Unit={
        if(!pages.busy&&pages.more){
            pages.busy=true
            scope.launch{
                try{
                    val batch=runInterruptible(Dispatchers.IO){NexusDownloadPeopleIndex.unboundMusic(app,website,pages.cursor)}
                    pages.rows=(pages.rows+batch.rows).distinctBy{it.id}
                    pages.more=batch.next!=null;pages.cursor=batch.next;pages.error=null
                }catch(e:CancellationException){throw e}catch(e:Exception){pages.error=e.message?:"Tracks unavailable"}
                finally{pages.busy=false}
            }
        }
    }
    LaunchedEffect(pages,revision.change,revision.ready){
        if(!revision.ready)return@LaunchedEffect
        while(pages.busy)delay(20)
        pages.busy=true
        try{
            val keep=pages.rows.size.coerceAtLeast(1)
            val fresh=mutableListOf<PersonWork>()
            var cursor:Long?=null
            do{
                val next=runInterruptible(Dispatchers.IO){NexusDownloadPeopleIndex.unboundMusic(app,website,cursor)}
                fresh+=next.rows;cursor=next.next
            }while(cursor!=null&&fresh.size<keep)
            pages.rows=fresh.distinctBy{it.id};pages.cursor=cursor;pages.more=cursor!=null;pages.error=null
        }catch(e:CancellationException){throw e}catch(e:Exception){pages.error=e.message?:"Tracks unavailable"}
        finally{pages.busy=false}
    }
    if(pages.rows.isNotEmpty()){
        Text("Individual tracks",color=NexusVisual.muted,fontSize=14.sp)
        val list=rememberLazyListState()
        val keys=pages.rows.map{it.id}
        NexusRestoreListAnchor(list,keys,"gallery-persistent:download-unbound-music:"+website.orEmpty(),!pages.more,pages.more&&!pages.busy,load)
        val last=list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1
        LaunchedEffect(pages,keys.size,last,pages.more,pages.busy){if(pages.more&&!pages.busy&&pages.error==null&&last>=keys.size-4)load()}
        // A bounded viewport keeps unbound recordings independently scrollable
        // without materializing the full track inventory in one composition.
        LazyColumn(state=list,modifier=Modifier.fillMaxWidth().height(300.dp)){
            items(pages.rows,key={it.id}){MusicPersonTrack(it,refresh,onWork,onVerified)}
            if(pages.error!=null)item("error"){PageFailure(pages.error,load)}
        }
    }
}
