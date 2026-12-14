package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.videoflow.DirectRangeJournal
import com.asterion.videoflow.VideoCatalogContinuation
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine
import com.asterion.videoflow.WebDiscovery
import com.azrael.pixivdumpsync.PerformerQueueGrant.Lane
import org.jsoup.nodes.Document

/** The same attributed page reader runs for a one-off check, a follow and
 * history. Only history consumes a cursor. A broad title search is always
 * a different operation and can never contribute queue authority. */
internal object ProfileDiscovery {
    data class Listing(val hits:List<RankedHit>,val next:String?,val payload:String?,val problem:String?)

    fun inspect(watch:NameWatch,page:String,doc:Document):Listing{
        fun blocked(message:String)=Listing(emptyList(),null,null,message)
        if(!PerformerIdentity.matchesEvidence(watch.name,watch.source,doc,page))
            return blocked("This page did not confirm the selected profile. Check its address or sign-in.")
        val media=PerformerMediaAttribution.attributableMedia(watch.name,watch.source,doc,page)
        if(media.isEmpty())return blocked("No attributable video grid could be read. Saved results are unchanged.")
        val hits=media.filter{PerformerFollowPolicy.eligibleVideo(it.title,it.url)}.map{source->
            RankedHit(source.title,source.url,"Verified profile: "+watch.source,
                score=350,thumbnail=source.thumbnail)
        }
        // Fingerprint the whole attributed inventory, not captions and not
        // just queued rows. A page of previews can still have a successor.
        val payload=DirectRangeJournal.digest(media.map{SearchRanking.canonicalKey(it.url)}
            .sorted().joinToString("\n"))
        val action=VideoCatalogContinuation.resolve(doc,watch.source,page,emptyList())
        val unsupported=doc.select("button.load-more,[data-load-more],[data-infinite-scroll],"+
            ".pagination [data-next],.pagination button[aria-label=Next]").any{
            it.closest("[disabled],[aria-disabled=true],.disabled,aside,.related,.ads,[data-ad],[hidden]")==null
        }
        return Listing(hits,action.next,payload,when{
            action.continuationBlocked||action.next==null&&unsupported->
                "The next profile page could not be confirmed. History has not advanced."
            else->null
        })
    }

    internal fun dueLane(watch:NameWatch,now:Long):Lane?{
        if(!watch.enabled)return null
        val newest=watch.lastCheck+6L*60*60_000L
        val live=watch.live&&newest<=now
        val older=watch.history&&!watch.exhausted&&watch.due<=now
        return when{
            older&&(!live||watch.due<newest)->Lane.HISTORY
            live->Lane.LIVE
            else->null
        }
    }

    fun visibleProblem(problem:String):String=when{
        problem.startsWith("This page did not confirm")->"The profile identity changed or could not be verified."
        problem.startsWith("No attributable")->"No owned video grid could be confirmed."
        problem.contains("sign-in",true)->"Open the source to check sign-in."
        problem.contains("paused",true)->"Review website or download controls."
        problem.contains("timed out",true)->"The source timed out."
        problem.contains("limiting requests",true)->"Waiting for the source’s cooldown."
        problem.contains("repeated",true)->"The provider repeated a page. Progress was kept."
        problem.contains("next profile",true)->"The next page is unclear. Progress was kept."
        problem.contains("search routes",true)->"Some search routes did not respond."
        problem.contains("response window",true)->"The last page was too large to read completely."
        else->"Check incomplete. Earlier results are still available."
    }

    private fun diagnostic(error:Exception):String{
        val detail=error.message.orEmpty()
        return when{
            "401" in detail || "403" in detail || detail.contains("verification",true)->
                "This source needs a sign-in or website check. Open the profile and reconnect."
            "429" in detail->"The source is limiting requests. Retry after its cooldown."
            "truncated" in detail->"This page exceeded the safe response window. The cursor was kept."
            error is java.net.SocketTimeoutException->"The provider timed out. Earlier results are still available."
            else->"Could not refresh this source. Earlier results and the current page are retained."
        }
    }

    /** The live search route is deliberate and separate from profile checks.
     * An offline route or partial response cannot erase indexed results. */
    private fun titles(app:Context,watch:NameWatch,current:()->Boolean):String? {
        SearchResultsDb(app).use{results->
            SourceIndexDb(app).use{entries->
                val end=entries.titleCandidateEnd()
                var after=0L
                while(current()&&after<end){
                    val batch=entries.titleCandidates(after,end)
                    if(batch.isEmpty())break
                    after=batch.last().first
                    val found=batch.mapNotNull{(_,item)->
                        if(!SearchExactness.matchesPhrase(watch.name,item.title) ||
                            !PerformerFollowPolicy.eligibleVideo(item.title,item.url) ||
                            !SourceIndexParser.sameSite(item.source,item.url))null
                        else RankedHit(item.title,item.url,"Name match · "+item.source,score=110,
                            thumbnail=item.preview)
                    }
                    if(found.isNotEmpty()&&current())results.save(watch.name,found)
                }
            }
            if(!current())return "Check stopped."
            val live=KeywordSources.searchDetailed(app,watch.name,VideoSearchArea.PORN)
            if(!current())return "Check stopped."
            results.save(watch.name,live.hits.asSequence().filter{
                SearchExactness.matchesPhrase(watch.name,it.title) &&
                    SearchRanking.isDiscoverablePage(it.url) &&
                    PerformerFollowPolicy.eligibleVideo(it.title,it.url)
            }.distinctBy{SearchRanking.canonicalKey(it.url)}
                .map{it.copy(source="Name match · "+it.source)}.toList())
            return when{
                live.successful==0->"Live search unavailable. Saved matches are still available."
                live.failures.isNotEmpty()||live.successful<live.checked->
                    "Only "+live.successful+" of "+live.checked+" search routes responded. Review saved matches."
                else->null
            }
        }
    }

    fun run(app:Context,watch:NameWatch,lane:Lane,stop:()->Boolean,
            titlesOnly:Boolean=false,status:(String)->Unit={}){
        NameWatchDb(app).use{watches->
            fun current()=!Thread.currentThread().isInterrupted&&!stop()&&AppPower.enabled(app)&&
                watches.current(watch,true)
            if(!current())return
            val history=lane==Lane.HISTORY
            val profile=PerformerIdentity.isProfileUrl(watch.name,watch.source)
            val reviewing=titlesOnly||!profile
            fun report(problem:String?,listing:Listing?=null){
                if(!current())return
                if(history)watches.historyStep(watch,listing?.next,listing?.payload,problem)
                else if(!titlesOnly||!profile)watches.report(watch,problem)
                status(problem?:if(reviewing)"Title search refreshed. Review the saved matches."
                    else "Profile checked. "+(listing?.hits?.size?:0)+" eligible videos on this page.")
            }
            if(!PerformerFollowPolicy.permittedName(watch.name)||ProviderRetirement.isRetired(watch.source)){
                report("This name or provider is no longer available.");return
            }
            if(reviewing&&(history||!profile&&
                !(watch.source.isBlank()&&PerformerFollowPolicy.canTrackUnverified(watch.name) ||
                    PublicCreatorEvidence.isPublisherPage(watch.source)))){
                report("Verify this source before checking it.");return
            }
            try{
                if(reviewing){
                    report(titles(app,watch,::current))
                    return
                }
                val origin=PerformerQueueGrant.origin(watch.id,lane)
                fun granted()=current()&&PerformerQueueGrant.permitted(app,watches,origin)
                if(!granted()){
                    report("This source is paused. Review its website controls.");return
                }
                val page=if(history)watch.cursor?:watch.source else watch.source
                if(page!=watch.source&&!VideoCatalogContinuation.belongs(watch.source,page)){
                    report("The saved page is no longer part of this profile.");return
                }
                val doc=WebDiscovery.selectedDocument(page,app,wholeListing=true)
                if(!granted())return
                val listing=inspect(watch,page,doc)
                if(listing.payload==null){report(listing.problem);return}
                var runnable=false
                SearchResultsDb(app).use{results->
                    if(!granted())return
                    results.save(watch.name,listing.hits)
                    VideoDb(app).use{videos->
                        for(hit in listing.hits){
                            if(!granted())return
                            if(results.wasQueued(watch.name,hit.url)){
                                val saved=videos.stateForUrl(hit.url)
                                if(saved!=null){
                                    runnable=runnable||saved=="queued"
                                    continue
                                }
                            }
                            val inserted=videos.addVideo(hit.url,hit.title,0L,origin)
                            if(!inserted&&!videos.hasVideo(hit.url)){
                                report("A video could not be retained. This page will be retried.");return
                            }
                            if(!granted())return
                            results.markQueued(watch.name,hit.url)
                            runnable=runnable||inserted
                        }
                    }
                }
                if(!granted())return
                if(runnable&&!VideoEngine.launch(app,false)){
                    report("Downloads are retained. Resume them when background transfers are available.");return
                }
                if(granted())report(if(history)listing.problem else null,listing)
            }catch(cancelled:InterruptedException){
                Thread.currentThread().interrupt()
            }catch(error:Exception){
                report(diagnostic(error))
            }
        }
    }
}
