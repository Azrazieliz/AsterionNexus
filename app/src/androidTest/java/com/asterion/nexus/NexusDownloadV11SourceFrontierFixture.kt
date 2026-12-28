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
    }
}
