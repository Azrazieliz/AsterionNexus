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
            // fenced if the owner pauses and resumes the same exact roster.
            val old=checkNotNull(db.beginRegisteredPosition(expanded,Scope.OBJECTIVE,"neutral",true))
            check(!db.toggleSource(first.id,first.module).enabled)
            check(db.toggleSource(first.id,first.module).enabled)
            check(runCatching{db.recordPage(expanded,Scope.OBJECTIVE,"neutral",Page(emptyList(),null,true),old.generation)}.isFailure)
            check(db.position(first.id,first.module,Scope.HISTORY).complete)
        }
        verifyPagedLedger(context)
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
