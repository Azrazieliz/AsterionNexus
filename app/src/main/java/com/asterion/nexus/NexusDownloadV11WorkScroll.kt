package com.asterion.nexus

import android.content.Context
import com.azrael.galleryflow.AdaptiveProviderEngine.Continuation
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import org.json.JSONObject
import org.jsoup.nodes.Document

/** Positive inventory for a selected work's own dynamically populated media
 * roster, not a catalogue of unrelated work cards. Only actual scoped
 * publisher viewports are observed; a quiet bottom is never a terminal proof. */
internal object NexusDownloadV11WorkScroll{
    data class Result(val rows:List<NexusDownloadV11Web.Candidate>,val continuation:Continuation,
                      val counts:Map<String,Long>,val contradictory:Boolean,val graphIncomplete:Boolean)
    private fun identity(c:NexusDownloadV11Web.Candidate)=if(c.browserBlob!=null)c.key else c.locator
    private fun quantity(rows:Collection<NexusDownloadV11Web.Candidate>,field:String):Long=when(field){
        "photoCount"->rows.count{it.mime.startsWith("image/")}.toLong()
        "videoCount"->rows.count{it.mime.startsWith("video/")||it.mime in setOf("application/vnd.apple.mpegurl","application/x-mpegurl","application/dash+xml")}.toLong()
        else->rows.size.toLong()
    }
    private fun sameExact(a:NexusDownloadV11Web.Candidate,b:NexusDownloadV11Web.Candidate):Boolean=
        a.key==b.key&&(a.browserBlob!=null&&a.browserBlob==b.browserBlob||
            a.sha!=null&&a.sha==b.sha&&a.bytes!=null&&a.bytes==b.bytes||
            a.resourceIdentity!=null&&a.resourceIdentity==b.resourceIdentity&&a.version!=null&&a.version==b.version)
    private fun compatible(a:NexusDownloadV11Web.Candidate,b:NexusDownloadV11Web.Candidate):Boolean{
        fun same(x:Any?,y:Any?)=x==null||y==null||x==y
        return a.mime==b.mime&&same(a.sha,b.sha)&&same(a.bytes,b.bytes)&&same(a.version,b.version)&&
            same(a.resourceIdentity,b.resourceIdentity)&&same(a.relativePath,b.relativePath)&&same(a.width,b.width)&&same(a.height,b.height)&&
            same(a.observedTag,b.observedTag)&&same(a.audioFacts,b.audioFacts)&&same(a.browserBlob,b.browserBlob)
    }
    private fun merge(a:NexusDownloadV11Web.Candidate,b:NexusDownloadV11Web.Candidate):NexusDownloadV11Web.Candidate{
        val conflict=a.languageConflict||b.languageConflict||a.languageAttested&&b.languageAttested&&a.language!=null&&b.language!=null&&
            !a.language.equals(b.language,true)
        return a.copy(bytes=a.bytes?:b.bytes,sha=a.sha?:b.sha,version=a.version?:b.version,resourceIdentity=a.resourceIdentity?:b.resourceIdentity,
            relativePath=a.relativePath?:b.relativePath,width=a.width?:b.width,height=a.height?:b.height,observedTag=a.observedTag?:b.observedTag,
            audioFacts=a.audioFacts?:b.audioFacts,language=if(conflict)null else if(a.languageAttested)a.language else b.language?:a.language,
            languageAttested=!conflict&&(a.languageAttested||b.languageAttested),languageConflict=conflict)
    }
    internal fun declaredCounts(doc:Document,selected:List<JSONObject>):Map<String,Set<Long>>{
        val root=doc.select("[data-nexus-member-scroll-root]").singleOrNull()
        return listOf("photoCount","videoCount","numberOfItems").associateWith{field->
            val attr="data-"+field.replace(Regex("[A-Z]")){"-"+it.value.lowercase(java.util.Locale.ROOT)}
            val all=selected.mapNotNull{row->row.opt(field)?.toString()?.toLongOrNull()?.takeIf{it>=0}}+
                listOfNotNull(root).flatMap{e->(listOf(e)+e.select("[data-infinite-scroll][$attr],[data-has-more][$attr]")).distinct().mapNotNull{node->
                    node.attr(attr).toLongOrNull()?.takeIf{it>=0}
                }}
            all.toSet()
        }
    }
    fun observe(c:Context,source:NexusDownloadV11Contract.Source,address:String,initial:List<NexusDownloadV11Web.Candidate>,
                frontier:NexusDownloadV11WorkPages?,initialGraph:NexusDownloadV11AttachmentGraph.Resolution,
                extract:(Document)->List<NexusDownloadV11Web.Candidate>,
                selected:(Document)->List<JSONObject>,graph:(Document)->NexusDownloadV11AttachmentGraph.Resolution,
                next:(Document)->Continuation,explicitNext:(Document)->Boolean,
                stop:()->Boolean):Result{
        val originals=linkedMapOf<String,NexusDownloadV11Web.Candidate>()
        val named=hashMapOf<String,MutableList<String>>()
        val seen=hashSetOf<String>()
        val counts=linkedMapOf<String,MutableSet<Long>>()
        var contradictory=initialGraph.contradictory;var unresolved=false
        val missingGraph=initialGraph.unresolved.toHashSet();val resolvedGraph=initialGraph.resolved.toHashSet()
        var continuation=Continuation(blocked=true)
        var root:String?=null;var cacheScope:String?=null;var cacheIndex=0L;var cached=false;var cacheWritable=true
        var previous:Pair<NexusDownloadV11Rendered.Viewport,Set<String>>?=null
        var repeated=0
        fun record(item:NexusDownloadV11Web.Candidate,actual:Boolean):Boolean{
            val id=identity(item)
            val byExact=named[item.key].orEmpty().firstOrNull{known->originals[known]?.let{sameExact(it,item)}==true}
            val canonical=if(originals.containsKey(id))id else byExact?:id
            val old=originals[canonical]
            if(actual)seen+=canonical
            if(old!=null){
                if(!compatible(old,item))contradictory=true
                else originals[canonical]=if(actual&&sameExact(old,item))merge(item,old)else merge(old,item)
                return false
            }
            // A different transient URL behind the same unversioned
            // publisher slot cannot be counted as a second confirmed leaf.
            if(!GalleryListing.retainable(item.locator)&&item.browserBlob==null&&
                named[item.key].orEmpty().isNotEmpty()&&!named[item.key].orEmpty().any{known->originals[known]?.let{sameExact(it,item)}==true})
                contradictory=true
            originals[canonical]=item;named.getOrPut(item.key){mutableListOf()}.add(canonical)
            return true
        }
        fun initialSeen():Boolean=initial.all{item->
            identity(item) in seen||named[item.key].orEmpty().any{known->known in seen&&originals[known]?.let{sameExact(it,item)}==true}
        }
        try{
            NexusDownloadV11Rendered.memberScrollPage(c,source.url,address,stop,ready={doc->
                doc.select("[data-nexus-member-scroll-root]").size==1&&
                    (extract(doc).isNotEmpty()||NexusDownloadV11Rendered.scrollEnd(doc))
            },observeViewport={doc,position->
                val marker=doc.select("[data-nexus-member-scroll-root]").singleOrNull()?.attr("data-nexus-member-scroll-root")
                if(position==null||marker!=position.root||root!=null&&root!=position.root){
                    continuation=Continuation(blocked=true);false
                }else{
                    val evidence=graph(doc)
                    contradictory=contradictory||evidence.contradictory
                    missingGraph+=evidence.unresolved;resolvedGraph+=evidence.resolved
                    val items=extract(doc)
                    if(root==null){
                        root=position.root
                        val first=NexusDownloadV11WorkPages.firstRows(items)
                        val scope=first?.let{NexusCorpusProtocol.digest(position.root+"\n"+it)}
                        if(scope!=null&&frontier?.qualifies(doc,selected(doc))==true){
                            cacheScope=scope
                            val retained=checkNotNull(frontier).readScroll(address,scope)
                            retained.rows.forEach{record(it,false)}
                            cacheIndex=retained.next;cached=retained.rows.isNotEmpty()
                        }
                    }
                    if(cached&&frontier?.qualifies(doc,selected(doc))!=true){
                        contradictory=true;continuation=Continuation(blocked=true);false
                    }else{
                        if(NexusDownloadV11BrowserBlob.unresolved(doc))unresolved=true
                        val new=items.filter{record(it,true)}
                        cacheScope?.let{scope->
                            if(cacheWritable&&!evidence.incomplete&&new.isNotEmpty()&&frontier?.writeScroll(doc,scope,cacheIndex,new,selected(doc))==true)
                                cacheIndex=Math.addExact(cacheIndex,1L)
                            else if(new.isNotEmpty())cacheWritable=false
                        }
                        val after=next(doc)
                        val visible=items.distinctBy(::identity)
                        val terminal=!position.explicitMore&&!NexusDownloadV11Rendered.explicitMore(doc)&&
                            (position.end||after.explicitEnd)
                        for((field,values) in declaredCounts(doc,selected(doc))){
                            if(values.size>1)contradictory=true
                            val retained=counts.getOrPut(field){linkedSetOf()}
                            val visibleCount=quantity(visible,field)
                            val cumulative=quantity(originals.values,field)
                            retained+=values.filter{it>visibleCount||it in retained||terminal&&it==cumulative}
                            if(retained.size>1)contradictory=true
                        }
                        val exactCount=counts["numberOfItems"]?.singleOrNull()==originals.size.toLong()||
                            counts["photoCount"]?.singleOrNull()==quantity(originals.values,"photoCount")&&
                            counts["videoCount"]?.singleOrNull()==quantity(originals.values,"videoCount")&&
                            quantity(originals.values,"photoCount")+quantity(originals.values,"videoCount")==originals.size.toLong()
                        val allCounts=counts.all{(field,v)->v.isEmpty()||v.singleOrNull()==quantity(originals.values,field)}
                        val proved=!contradictory&&!unresolved&&missingGraph.all{it in resolvedGraph}&&initialSeen()&&originals.isNotEmpty()
                        if(after.blocked&&explicitNext(doc)){
                            continuation=Continuation(blocked=true);false
                        }else if(!after.blocked&&after.address!=null&&!position.more&&!NexusDownloadV11Rendered.explicitMore(doc)){
                            continuation=if(proved)after else Continuation(blocked=true);false
                        }else if(proved&&allCounts&&(terminal||exactCount&&!position.explicitMore&&!NexusDownloadV11Rendered.explicitMore(doc))){
                            continuation=Continuation(explicitEnd=true);false
                        }else{
                            val frame=position to items.map(::identity).toSet()
                            repeated=if(previous==frame)repeated+1 else 0;previous=frame
                            // Stagnation defers a source; there is no limit
                            // on positively advancing viewports or members.
                            !contradictory&&repeated<2
                        }
                    }
                }
            })
        }catch(e:Exception){
            if(stop()||Thread.currentThread().isInterrupted)throw e
            continuation=Continuation(blocked=true)
        }
        if(!continuation.blocked)cacheScope?.let{frontier?.releaseScroll(address,it,cacheIndex)}
        return Result((if(continuation.blocked)initial+originals.values else originals.values).distinctBy(::identity),
            continuation,counts.mapNotNull{(k,v)->v.singleOrNull()?.let{k to it}}.toMap(),contradictory||unresolved,
            missingGraph.any{it !in resolvedGraph})
    }
}
