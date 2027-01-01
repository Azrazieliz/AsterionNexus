package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.ailm.android.runtime.PersonalRating
import com.ailm.android.runtime.StandaloneRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** An interactive, local consumer of the same Personal Preference Knowledge
 * authority used by the companion. This module has no assessment database or
 * operational Review permissions. Its only mutations are explicit owner
 * feedback and the existing non-judgement question receipts. */
internal object NexusLaboratoryEvidence {
    private val knowledge=NexusPersonalUnderstanding
    data class Question(val domain:String,val context:Map<String,String>,val facet:NexusPersonalUnderstanding.Facet,
        val id:String,val authority:String,val revision:Long,val comparisons:List<List<String>>) {
        val scope: String get()=context.entries.joinToString(" · "){"${it.key}: ${it.value}"}
        fun encoded()=JSONObject().put("domain",domain).put("context",JSONObject(context))
            .put("role",facet.role).put("key",facet.key).put("value",facet.value).put("id",id)
            .put("authority",authority).put("revision",revision).put("comparisons",JSONArray(comparisons.map{JSONArray(it)})).toString()
    }
    data class Original(val source:NexusFilePreferenceReview.Source,val work:NexusPersonalUnderstanding.Work,
        val contentFeatures:Set<NexusPersonalUnderstanding.Facet> = emptySet()){
        val sha get()=requireNotNull(source.sha)
        val title get()=source.name
        val uri:Uri get()=source.uri
    }
    data class PairOffer(val question:Question,val first:Original,val second:Original)
    data class Saved(val receiptConfirmed:Boolean=true)

    fun decode(raw:String):Question=JSONObject(raw).let{q->
        Question(q.getString("domain"),scope(q.getJSONObject("context")),
            NexusPersonalUnderstanding.Facet(q.getString("role"),q.getString("key"),q.getString("value")),
            q.getString("id"),q.getString("authority"),q.getLong("revision"),
            q.getJSONArray("comparisons").let{a->List(a.length()){i->a.getJSONArray(i).let{b->List(b.length(),b::getString)}}})
    }
    private fun scope(row:JSONObject)=row.keys().asSequence().associateWith{row.getString(it)}
    private fun question(domain:String,authority:String,revision:Long,row:JSONObject):Question=
        Question(domain,scope(row.getJSONObject("context")),
            NexusPersonalUnderstanding.Facet(row.getString("role"),row.getString("key"),row.getString("value")),
            row.getString("id"),authority,revision,
            row.getJSONArray("comparisons").let{a->List(a.length()){i->
                a.getJSONObject(i).getJSONArray("evidenceIds").let{b->List(b.length(),b::getString)}
            }})

    /** Prepared frontiers are durable; reading them does not scan every
     * Library file. Empty stale pages still advance their keyset. */
    private fun <T:Any> find(c:Context,accept:(Question)->T?):T?{
        // An unrelated genuine owner judgement can advance the shared
        // authority during preparation. Retry one fresh snapshot, not an
        // unbounded busy loop or a false "no questions" result.
        repeat(2){attempt->
            try{return findAtRevision(c,accept)}
            catch(problem:IllegalStateException){
                if(attempt!=0||problem.message!="PREFERENCE_REVISION_CONFLICT")throw problem
            }
        }
        throw IllegalStateException("Preference evidence changed during inspection")
    }
    private fun <T:Any> findAtRevision(c:Context,accept:(Question)->T?):T?{
        val state=knowledge.authorityState(c)
        val authority=state.getString("knowledgeAuthority");val revision=state.getLong("revision")
        var cursor:NexusPreferencePeerContract.AgendaKey?=null
        do {
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Preference inspection cancelled")
            val page=NexusPreferencePeer.localAgendaPage(c,authority,revision,cursor,16)
            val proposals=page.getJSONArray("proposals")
            for(i in 0 until proposals.length()){
                val group=proposals.getJSONObject(i);val candidates=group.getJSONArray("candidates")
                for(j in 0 until candidates.length()){
                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Preference inspection cancelled")
                    accept(question(group.getString("domain"),authority,revision,candidates.getJSONObject(j)))?.let{return it}
                }
            }
            cursor=page.optJSONObject("next")?.let{q->NexusPreferencePeerContract.AgendaKey(
                q.getString("domain"),q.getString("term"),q.getJSONObject("context").toString())}
        }while(cursor!=null)
        return null
    }
    fun nextQuestion(c:Context):Question?=find(c){it}
    fun original(c:Context,sha:String):Original?{
        val source=NexusFilePreferenceReview.currentSourceForSha(c,sha)?:return null
        val work=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)
            ?.takeUnless{it.domain.equals("library",true)}?:return null
        // Confirmed content classes are available as named appreciation
        // targets. Do not copy them into the recognition/model descriptor
        // or alter the technical classification. The owner judges the
        // characteristic's appreciation, not classifier correctness.
        val contentFeatures=StandaloneRuntime.retainedPreferenceWork(c,sha,includeTierFacts=true)
            ?.tierClassifications.orEmpty().map{NexusPersonalUnderstanding.Facet("observed","feature",it.trim())}
            .filter{it.value.isNotBlank()}.toSet()
        return Original(source,work,contentFeatures)
    }
    fun proposalPair(c:Context,q:Question):PairOffer?{
        // Resolve current active owner examples by exact evidence ID,
        // never reuse a suggested score or infer an example from its title.
        val requested=q.comparisons.flatten().distinct()
        val rows=knowledge.evidenceByIds(c,q.domain,q.context,requested).getJSONArray("evidence")
        val shas=buildMap{
            for(i in 0 until rows.length()){
                val r=rows.getJSONObject(i)
                if(r.optBoolean("active")&&!r.isNull("score")&&r.optString("kind") in setOf("rating","feature")&&
                    r.optString("identity").matches(Regex("sha:[a-f0-9]{64}")))
                    put(r.getString("id"),r.getString("identity").removePrefix("sha:"))
            }
        }
        for(ids in q.comparisons){
            if(ids.size!=2)continue
            val a=shas[ids[0]]?:continue;val b=shas[ids[1]]?:continue
            if(a==b)continue
            val first=original(c,a)?:continue;val second=original(c,b)?:continue
            if(compatible(first,second))return PairOffer(q,first,second)
        }
        return null
    }
    fun nextComparison(c:Context):PairOffer?=find(c){proposalPair(c,it)}

    fun compatible(a:Original,b:Original)=compatible(a.work,b.work)
    internal fun compatible(a:NexusPersonalUnderstanding.Work,b:NexusPersonalUnderstanding.Work)=
        a.identity!=b.identity&&a.cohort!=b.cohort&&a.domain.equals(b.domain,true)

    private fun current(c:Context,shown:Original):Original{
        val actual=checkNotNull(original(c,shown.sha)){"Original no longer available"}
        check(actual.source==shown.source&&actual.work.domain==shown.work.domain&&
            actual.work.identity==shown.work.identity&&actual.work.facets==shown.work.facets&&
            actual.contentFeatures==shown.contentFeatures){"Original or identification changed; reselect before confirming."}
        return actual
    }
    /** Recheck a proposed question against its precise current evidence
     * context. Unrelated new facts are not a reason to answer stale axes. */
    private fun verifyQuestion(c:Context,q:Question):Long{
        val state=knowledge.authorityState(c)
        check(state.getString("knowledgeAuthority")==q.authority){"Preference authority changed"}
        val revision=state.getLong("revision")
        val term=JSONArray(listOf(q.facet.role,q.facet.key,q.facet.value)).toString()
        val current=knowledge.calibrationAgendaCurrent(c,q.domain,term,q.authority,revision,q.context)
        check(current?.optString("id")==q.id){"The relevant evidence changed; reopen this question."}
        return revision
    }
    private fun acknowledge(c:Context,q:Question,disposition:String)=
        NexusPreferencePeer.localAgendaDisposition(c,q.domain,q.context,q.authority,q.revision,q.id,disposition)

    fun skip(c:Context,q:Question){
        acknowledge(c,q,"skipped")
    }
    fun answer(c:Context,q:Question,score:Int):Saved{
        require(PersonalRating.isScore(score))
        val revision=verifyQuestion(c,q)
        knowledge.recordStatement(c,q.domain,q.facet,score,q.context,"local-question:"+UUID.randomUUID(),
            System.currentTimeMillis(),revision,q.authority)
        NexusPreferenceEvidence.nudge(c)
        // The evidence mutation is authoritative even if a separate
        // delivery-receipt write suffers an interruption; report that
        // explicitly instead of claiming the answer did not save.
        return Saved(runCatching{acknowledge(c,q,"answered")}.isSuccess)
    }
    fun compare(c:Context,first:Original,second:Original,choice:Choice,question:Question?=null):Saved{
        require(choice!=Choice.SKIP)
        val a=current(c,first);val b=current(c,second)
        require(compatible(a,b)){"Choose distinct works in the same preference context."}
        val state=knowledge.authorityState(c)
        val authority=state.getString("knowledgeAuthority")
        val revision=question?.let{verifyQuestion(c,it)}?:state.getLong("revision")
        check(question==null||question.authority==authority&&question.domain.equals(a.work.domain,true))
        val preferred=if(choice==Choice.SECOND)b else a
        val other=if(choice==Choice.SECOND)a else b
        knowledge.recordExactLibraryComparison(c,preferred.work.domain,question?.context.orEmpty(),
            preferred.sha,other.sha,"local-comparison:"+UUID.randomUUID(),System.currentTimeMillis(),revision,
            authority,equal=choice==Choice.EQUAL){sha->
            NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)
        }
        NexusPreferenceEvidence.markLibraryChanged(c,a.sha)
        NexusPreferenceEvidence.markLibraryChanged(c,b.sha)
        return Saved(question==null||runCatching{acknowledge(c,question,"answered")}.isSuccess)
    }
    fun feature(c:Context,original:Original,facet:NexusPersonalUnderstanding.Facet,score:Int,described:Boolean):Saved{
        require(PersonalRating.isScore(score))
        val actual=current(c,original)
        val state=knowledge.authorityState(c)
        knowledge.recordExactLibraryFeatureRating(c,actual.work.domain,actual.work.context,actual.sha,facet,
            if(described||facet in actual.contentFeatures)"owner-described" else "verified-facet",score,"local-feature:"+UUID.randomUUID(),
            System.currentTimeMillis(),state.getLong("revision"),state.getString("knowledgeAuthority")){sha->
            NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)
        }
        NexusPreferenceEvidence.markLibraryChanged(c,actual.sha)
        return Saved()
    }
    fun features(original:Original)=(original.work.facets.filter(knowledge::appreciationFeature)+original.contentFeatures).distinct()

    enum class Choice { FIRST,SECOND,EQUAL,SKIP }

    /** Exact source chooser is a bounded viewport of actual Registry rows,
     * not a second media catalogue or a cap on selectable content. */
    data class SourceRow(val sha:String,val name:String,val mime:String)
    data class SourcePage(val rows:List<SourceRow>,val nextOffset:Int?)
    fun sourcePage(c:Context,query:String,offset:Int):SourcePage{
        val rows=NexusRegistry(c).searchPage(query,offset,40)
        val sources=NexusFilePreferenceReview.currentSourcesForShas(c,rows.map{it.sha256})
        return SourcePage(sources.mapNotNull{source->source.sha?.let{SourceRow(it,source.name,source.mime)}},
            if(rows.size==40)Math.addExact(offset,rows.size)else null)
    }
}
