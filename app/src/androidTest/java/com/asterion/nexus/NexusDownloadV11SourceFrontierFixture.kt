package com.asterion.nexus

import android.content.Context
import com.asterion.nexus.NexusDownloadV11Contract.Page
import com.asterion.nexus.NexusDownloadV11Contract.Scope
import com.asterion.nexus.NexusDownloadV11Contract.Source
import org.json.JSONArray
import org.json.JSONObject

/** Actual SQLite store race, called only with the acquisition recovery
 * fixture's disposable database. No network or transfer actions. */
internal object NexusDownloadV11SourceFrontierFixture {
    fun verify(context:Context){
        val base="https://publisher.example.org/"
        val a=base+"a";val b=base+"b"
        fun source(vararg sections:String)=Source("neutral-section-fixture",base,"Neutral","Books",
            metadata=JSONObject().put("entryUrl",a).put("entryUrls",JSONArray(sections.toList())).toString())
        val first=source(a);val expanded=source(a,b)
        fun proof(vararg sections:String)=JSONObject().put("schema","nexus-web-sections/1")
            .put("binding",NexusDownloadV11SourceFrontier.historyBinding(first))
            .put("sections",JSONObject().apply{sections.forEach{put(it,JSONObject().put("complete",true).put("cursor",JSONObject.NULL))}})
            .toString()
        NexusDownloadV11Store(context).use{db->
            check(db.replaceSource(null,first))
            val initial=checkNotNull(db.beginRegisteredPosition(first,Scope.HISTORY,null,false))
            val capturedA=checkNotNull(db.beginRegisteredPosition(first,Scope.RELEASES,null,false))
            val search=checkNotNull(db.beginRegisteredPosition(first,Scope.SEARCH,"neutral",false))
            db.recordPage(first,Scope.HISTORY,null,Page(emptyList(),proof(a),true),initial.generation)
            db.recordPage(first,Scope.SEARCH,"neutral",Page(emptyList(),null,true),search.generation)
            val completed=db.position(first.id,first.module,Scope.HISTORY)
            NexusDownloadV11Store(context).use{other->check(other.replaceSource(first,expanded))}
            val reopened=db.position(first.id,first.module,Scope.HISTORY)
            check(!reopened.complete&&reopened.cursor==proof(a)&&reopened.generation>completed.generation)
            check(db.beginRegisteredPosition(first,Scope.HISTORY,null,false)==null)
            check(runCatching{db.recordPage(first,Scope.HISTORY,null,Page(emptyList(),null,true),reopened.generation)}.isFailure)
            check(runCatching{db.recordPage(first,Scope.RELEASES,null,Page(emptyList(),null,true),capturedA.generation)}.isFailure)
            check(db.position(first.id,first.module,Scope.HISTORY)==reopened)
            check(!db.position(first.id,first.module,Scope.SEARCH,"neutral").complete)
            val fresh=checkNotNull(db.beginRegisteredPosition(expanded,Scope.HISTORY,null,false))
            db.recordPage(expanded,Scope.HISTORY,null,Page(emptyList(),proof(a,b),true),fresh.generation)
            check(db.position(first.id,first.module,Scope.HISTORY).complete)
            // A previously issued, initially empty frontier must also be
            // fenced if the owner removes and explicitly re-registers the same roster.
            val old=checkNotNull(db.beginRegisteredPosition(expanded,Scope.OBJECTIVE,"neutral",true))
            check(db.removeWebsite(first.id,first.module))
            val removed=checkNotNull(db.source(first.id,first.module))
            check(!removed.enabled&&NexusDownloadV11WebsitePolicy.removed(removed))
            check(db.sources(first.module).none{it.id==first.id})
            db.restoreContinuousWebsites()
            check(db.source(first.id,first.module)==removed)
            db.putSource(expanded) // stale autonomous write cannot restore registration
            check(db.source(first.id,first.module)==removed)
            check(!db.replaceSource(removed,expanded))
            check(db.replaceSource(removed,NexusDownloadV11WebsitePolicy.restore(removed),ownerRestore=true))
            check(checkNotNull(db.source(first.id,first.module)).enabled)
            check(runCatching{db.recordPage(expanded,Scope.OBJECTIVE,"neutral",Page(emptyList(),null,true),old.generation)}.isFailure)
            check(db.position(first.id,first.module,Scope.HISTORY).complete)
        }
        verifyPagedLedger(context)
        verifyRegistrationAndSelectionSeparate(context)
    }
    private fun verifyRegistrationAndSelectionSeparate(context:Context){
        val source=Source("neutral-selection-fixture","https://selection.example.org/","Selection","Audio")
        val chosen=NexusDownloadV11Contract.Member("a",source.url+"a.mp3","a.mp3","audio/mpeg")
        val sibling=NexusDownloadV11Contract.Member("b",source.url+"b.mp3","b.mp3","audio/mpeg")
        val work=NexusDownloadV11Contract.Work("neutral-selection-work",source.id,source.module,"Selection","identity-selection","edition-selection",
            listOf(chosen,sibling),true)
        NexusDownloadV11Store(context).use{db->
            db.putSource(source)
            db.putWork(work)
            check(!db.selectedOriginal(work,chosen))
            db.select(work.id,listOf(chosen.id))
            check(db.selectedOriginal(work,chosen))
            check(!db.selectedOriginal(work,sibling))
            check(db.removeWebsite(source.id,source.module))
            check(db.selectedOriginal(work,chosen))
            check(!db.selectedOriginal(work,sibling))
            check(!db.selectedOriginal(work,chosen.copy(url=source.url+"new.mp3")))
            db.markRemoved(work.id,chosen.id)
            check(!db.selectedOriginal(work,chosen))
        }
    }
    private fun verifyPagedLedger(context:Context){
        val source=Source("neutral-paged-ledger-fixture","https://publisher.example.org/","Neutral ledger","Books")
        val key=Scope.HISTORY
        NexusDownloadV11Store(context).use{db->
            db.putSource(source)
            val first=checkNotNull(db.beginRegisteredPosition(source,key,null,false))
            val old=JSONObject().put("binding","fixture").put("next","https://publisher.example.org/page/2")
                .put("observedWorks",JSONArray(listOf("a","b"))).put("pending",JSONArray(listOf(
                    JSONObject().put("url","a"),JSONObject().put("url","b"))))
            NexusDownloadV11CatalogueLedger(context,old){it.getString("url")}.use{ledger->
                val epoch=ledger.epoch
                check(ledger.observedCount==2L&&ledger.pendingCount==2L)
                val delta=ledger.finish()
                val page=Page(emptyList(),old.toString(),false,listOf(delta))
                db.recordPage(source,key,null,page,first.generation)
                check(!JSONObject(checkNotNull(db.position(source.id,source.module,key).cursor)).has("pending"))
                check(db.catalogueRow(epoch,"observedWorks","a")!=null)
                val position=db.position(source.id,source.module,key)
                val state=JSONObject(checkNotNull(position.cursor))
                NexusDownloadV11CatalogueLedger(context,state){it.getString("url")}.use{resumed->
                    check(resumed.firstPending()?.getString("url")=="a")
                    check(resumed.removePending("a"))
                    resumed.remember("resolvedCards","a")
                    val delta=resumed.finish()
                    db.recordPage(source,key,null,Page(emptyList(),state.toString(),false,listOf(delta)),position.generation)
                }
                check(db.catalogueRow(epoch,"pending","a")==null&&db.catalogueRow(epoch,"pending","b")!=null)
                check(db.catalogueRow(epoch,"resolvedCards","a")!=null)
                check(runCatching{db.recordPage(source,key,null,page,first.generation)}.isFailure)
                db.resetPosition(source.id,source.module,key)
                check(db.catalogueRow(epoch,"pending","b")==null)
            }
            // Existing non-adaptive cursor protocols retain exact text even
            // beyond one SQLite CursorWindow row, including surrogate pairs.
            val oversized="opaque-"+("😀a".repeat(90_000))
            val position=checkNotNull(db.beginRegisteredPosition(source,Scope.SEARCH,"large",false))
            db.recordPage(source,Scope.SEARCH,"large",Page(emptyList(),oversized,false),position.generation)
            check(db.position(source.id,source.module,Scope.SEARCH,"large").cursor==oversized)
            db.resetPosition(source.id,source.module,Scope.SEARCH,"large")
            check(db.position(source.id,source.module,Scope.SEARCH,"large").cursor==null)
        }
    }
}
