package com.asterion.nexus

import android.content.Context
import org.jsoup.nodes.Document
import com.azrael.galleryflow.AdaptiveProviderEngine.Continuation

/** Incremental selected scroll observation. Every visible exact card is
 * returned through the ordinary source cursor's relational pending ledger.
 * Restarts replay actual publisher viewports and skip already-known card
 * identities; a scrollTop value is never authority to jump over unseen rows. */
internal object NexusDownloadV11ScrollCatalogue {
    data class Result<T>(val rows:List<T>,val continuation:Continuation,val counts:Set<Long>,
                        val contradictory:Boolean,val viewport:NexusDownloadV11Rendered.Viewport?)
    fun <T> observe(c:Context,source:NexusDownloadV11Contract.Source,address:String,
                    initial:Document,initialRows:List<T>,observedCount:Long,resumeTop:Long,known:(String)->Boolean,identity:(T)->String,
                    extract:(Document)->List<T>,next:(Document)->Continuation,counts:(Document)->Set<Long>,
                    stop:()->Boolean,resumeRoot:String?=null):Result<T>{
        val rows=linkedMapOf<String,T>();val totals=linkedSetOf<Long>();val fresh=hashSetOf<String>()
        var contradictory=false;var viewport:NexusDownloadV11Rendered.Viewport?=null
        var result=Continuation(blocked=true);var newViewports=0
        var previousSignature:Set<String>?=null;var previousViewport:NexusDownloadV11Rendered.Viewport?=null
        var repeated=0;var beyondWithoutNew=0
        var liveRoot:String?=null
        val priorRoot=resumeRoot?:"document"
        initialRows.forEach{rows.putIfAbsent(identity(it),it)}
        fun record(doc:Document,items:List<T>,selectedEnd:Boolean):Boolean{
            var added=false
            for(item in items){val key=identity(item)
                if(!known(key)&&fresh.add(key)){rows.putIfAbsent(key,item);added=true}}
            val evidence=NexusDownloadV11CatalogueEvidence.observe(doc)
            val cumulative=Math.addExact(observedCount,fresh.size.toLong())
            // Dynamic ItemList.numberOfItems can denote the current
            // loaded/virtualized roster. A count equal to that visible
            // roster alone is not a global infinite-scroll total. Retain
            // actual larger total declarations; use an exact same-size
            // count only with a real selected end and matching cumulative
            // coverage (or an already witnessed larger-list total).
            val visibleCount=evidence.rows.size.toLong()
            totals.addAll(counts(doc).filter{n->n !in evidence.counts||n!=visibleCount||n in totals||
                selectedEnd&&n==cumulative})
            contradictory=contradictory||totals.size>1||evidence.contradictory
            return added
        }
        record(initial,initialRows,false)
        // Each productive new viewport is durably committed in a bounded
        // batch. Replaying a known prefix does not consume that new-work
        // allowance. Real cancellation/renderer inactivity still wins.
        try{
            NexusDownloadV11Rendered.scrollPage(c,source.url,address,stop,
                ready={doc->extract(doc).isNotEmpty()||NexusDownloadV11Rendered.scrollEnd(doc)||NexusDownloadV11CatalogueEvidence.observe(doc).exactEmpty},
                observeViewport={doc,position->
                    // A virtualized roster must remain within one uniquely
                    // observed physical root throughout this wake. Root
                    // changes or ambiguity hold inventory rather than
                    // inventing a complete result from another panel.
                    if(position==null||liveRoot!=null&&liveRoot!=position.root||
                        liveRoot==null&&priorRoot.startsWith("nested:")&&position.root=="document"&&!position.more&&!position.end){
                        result=Continuation(blocked=true);false
                    }else{
                        liveRoot=position.root
                        val items=extract(doc);val added=record(doc,items,position.end)
                        if(added)newViewports++
                        viewport=position
                        val continuation=next(doc)
                        val exactCount=!contradictory&&totals.singleOrNull()==Math.addExact(observedCount,fresh.size.toLong())
                        val anyMore=position.more||NexusDownloadV11Rendered.scrollRequested(doc)
                        val explicitMore=position.explicitMore||NexusDownloadV11Rendered.explicitMore(doc)
                        if(!continuation.blocked&&continuation.address!=null){result=continuation;false}
                        else if(!contradictory&&((!anyMore&&(continuation.explicitEnd||position.end))||
                            exactCount&&!explicitMore)){
                            result=Continuation(explicitEnd=true);false
                        }else{
                            val signature=items.map(identity).toSet()
                            repeated=if(position==previousViewport&&signature==previousSignature)repeated+1 else 0
                            previousViewport=position;previousSignature=signature
                            // A retained physical frontier applies only to
                            // that same structural scope. We replay on every
                            // wake, never jumping unseen virtualized rows.
                            val previousTop=if(priorRoot==position.root)resumeTop else 0L
                            if(added)beyondWithoutNew=0 else if(position.top>=previousTop)beyondWithoutNew++
                            // A quiet bottom or a vanished marker is not an
                            // end. Only positive scoped end/count evidence
                            // above can certify a terminal inventory.
                            newViewports<4&&repeated<2&&beyondWithoutNew<4
                        }
                    }
                })
        }catch(e:Exception){
            if(stop()||Thread.currentThread().isInterrupted)throw e
            // Preserve observed exact cards even if the next viewport is
            // unavailable or the connected renderer no longer responds.
            result=Continuation(blocked=true)
        }
        return Result(rows.values.toList(),result,totals,contradictory,viewport)
    }
}
