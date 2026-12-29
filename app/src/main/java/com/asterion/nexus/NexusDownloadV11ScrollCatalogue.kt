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
                    stop:()->Boolean):Result<T>{
        val rows=linkedMapOf<String,T>();val totals=linkedSetOf<Long>();val fresh=hashSetOf<String>()
        var contradictory=false;var viewport:NexusDownloadV11Rendered.Viewport?=null
        var result=Continuation(blocked=true);var newViewports=0
        var previousSignature:Set<String>?=null;var previousViewport:NexusDownloadV11Rendered.Viewport?=null
        var repeated=0;var beyondWithoutNew=0
        initialRows.forEach{rows.putIfAbsent(identity(it),it)}
        fun record(doc:Document,items:List<T>):Boolean{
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
                NexusDownloadV11Rendered.scrollEnd(doc)&&n==cumulative})
            contradictory=contradictory||totals.size>1||evidence.contradictory
            return added
        }
        record(initial,initialRows)
        // Each productive new viewport is durably committed in a bounded
        // batch. Replaying a known prefix does not consume that new-work
        // allowance. Real cancellation/renderer inactivity still wins.
        try{
            NexusDownloadV11Rendered.scrollPage(c,source.url,address,stop,
                ready={doc->extract(doc).isNotEmpty()||NexusDownloadV11Rendered.scrollEnd(doc)||NexusDownloadV11CatalogueEvidence.observe(doc).exactEmpty},
                observeViewport={doc,position->
                    val items=extract(doc);val added=record(doc,items)
                    if(added)newViewports++
                    viewport=position
                    val continuation=next(doc)
                    val more=NexusDownloadV11Rendered.scrollRequested(doc)
                    val exactCount=!contradictory&&totals.singleOrNull()==Math.addExact(observedCount,fresh.size.toLong())
                    if(!continuation.blocked&&continuation.address!=null){result=continuation;false}
                    else if(!contradictory&&((!more&&(continuation.explicitEnd||NexusDownloadV11Rendered.scrollEnd(doc)))||
                        exactCount&&!NexusDownloadV11Rendered.explicitMore(doc))){
                        result=Continuation(explicitEnd=true);false
                    }else{
                        val signature=items.map(identity).toSet()
                        repeated=if(position==previousViewport&&signature==previousSignature)repeated+1 else 0
                        previousViewport=position;previousSignature=signature
                        // Replay the actual previously observed range; once
                        // reaching its retained physical frontier, bound a
                        // no-new-card slice too. Its last actually observed
                        // position is returned, so later turns can advance
                        // farther even through a long sparse reading region.
                        if(added)beyondWithoutNew=0 else if(position!=null&&position.top>=resumeTop)beyondWithoutNew++
                        // A quiet bottom or a vanished marker is NOT an end.
                        // Only actual positive publisher end evidence above
                        // can certify a terminal infinite-scroll inventory.
                        position!=null&&newViewports<4&&repeated<2&&beyondWithoutNew<4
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
