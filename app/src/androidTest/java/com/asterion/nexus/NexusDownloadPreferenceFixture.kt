package com.asterion.nexus

import android.content.Context
import org.json.JSONObject
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusPersonalUnderstanding as Understanding

/** Executed only in the existing isolated acquisition-recovery fixture.
 * The ratings, neutral catalogue and exact digest-shaped IDs are synthetic
 * and remain outside the owner's databases. No provider or byte transfers. */
internal object NexusDownloadPreferenceFixture {
    fun verify(context:Context){
        val module="Neutral preference fixture"
        val source=Source("neutral-preference-source","https://publisher.example.org/","Neutral catalogue",module)
        val now=System.currentTimeMillis()-10000
        fun work(id:String,hash:String,genre:String)=Work(id,source.id,module,id,id,"edition-1",
            listOf(Member("one","https://publisher.example.org/"+id,"book.epub",bytes=120,sha256=hash)),
            true,JSONObject().put("genre",genre).toString())
        val wanted=work("known-appreciation","a".repeat(64),"maritime")
        val unrelated=work("unrelated","b".repeat(64),"historical")
        val unknown=work("unrated","c".repeat(64),"maritime")
        val wantDescriptor=NexusDownloadV11Preference.descriptor(wanted)
        val otherDescriptor=NexusDownloadV11Preference.descriptor(unrelated)
        Understanding.recordRating(context,wantDescriptor,100,"fixture-rating-100",now+1)
        Understanding.recordRating(context,otherDescriptor,0,"fixture-rating-0",now+2)
        // The small synthetic population deliberately lacks sufficient
        // independent evidence for a held-out model prediction.
        check(Understanding.predict(context,NexusDownloadV11Preference.descriptor(unknown))==null)
        NexusDownloadV11Store(context).use{db->
            db.putModule(module,"Neutral fixture","preference")
            db.putSource(source)
            db.putDestination(module,"default",NexusDownloadV11Store.Destination("fixture-account","/owned/books",1))
            db.putDestination("Nested fixture","default",NexusDownloadV11Store.Destination("fixture-account","/owned/books/nested",2))
            check(db.destinationDomains("fixture-account","/owned/books/a.epub")==listOf(module))
            check(db.destinationDomains("fixture-account","/owned/books/nested/a.epub")==listOf("Nested fixture"))
            check(db.destinationDomains("fixture-account","/owned/bookshelf/a.epub").isEmpty())
            check(db.destinationDomains("wrong-account","/owned/books/a.epub").isEmpty())
            listOf(wanted,unrelated,unknown).forEach{db.putWork(db.projectPreference(it))}
            val actual=JSONObject(checkNotNull(db.work(wanted.id)).metadata)
            check(actual.getInt("personalRating")==100&&actual.getBoolean("preferenceEligible"))
            val zero=JSONObject(checkNotNull(db.work(unrelated.id)).metadata)
            check(zero.getInt("personalRating")==0&&!zero.getBoolean("preferenceEligible"))
            val none=JSONObject(checkNotNull(db.work(unknown.id)).metadata)
            check(!none.has("personalRating")&&!none.has("suggestedRating")&&!none.getBoolean("preferenceEligible"))
            val term=Understanding.dependencyTerms(wantDescriptor).single{it.startsWith("[")&&it.contains("\"maritime\"")}
            check(db.preferenceWindow(module,"",10,term,module).toSet()==setOf(wanted.id,unknown.id))
            val claim=checkNotNull(db.claim(module,"neutral-preference-fixture",30000))
            check(claim.work.id==wanted.id)
            // A real owner correction (fixture event) must invalidate only
            // the affected work's taste authority before more retrieval.
            Understanding.recordRating(context,wantDescriptor,0,"fixture-corrected",now+3)
            check(!db.refreshClaimAuthority(claim))
            check(JSONObject(checkNotNull(db.work(wanted.id)).metadata).getInt("personalRating")==0)
            check(db.claim(module,"neutral-preference-fixture",30000)==null)
            // Explicit acquisition authority does not depend on inferred taste.
            db.select(unrelated.id)
            val chosen=checkNotNull(db.claim(module,"neutral-preference-fixture",30000))
            check(chosen.work.id==unrelated.id&&db.refreshClaimAuthority(chosen))
            db.release(chosen)
            check(!db.requestProjectReference(unknown.id,"unverified-project","version","missing view"))
        }
        // Independent, prior predictions and genuine feedback events in
        // the isolated journal; errors are stratified by preforecast
        // familiarity, never by knowledge learned after the judgement.
        val journalDomain="Neutral calibration fixture"
        val seen=Understanding.Work(journalDomain,"sha:"+"d".repeat(64),"one")
        val unseen=Understanding.Work(journalDomain,"sha:"+"e".repeat(64),"two")
        val prediction=Understanding.Estimate(70,0.8,Understanding.revision(context),6,familiarSubject=true)
        NexusPreferencePredictionJournal.remember(context,seen,prediction,now+4)
        NexusPreferencePredictionJournal.remember(context,unseen,prediction.copy(rating=80,familiarSubject=false),now+4)
        // Exact SHA feedback persists even if a work's domain was corrected.
        NexusPreferencePredictionJournal.feedback(context,seen.copy(domain="Corrected domain"),0,"fixture-feedback-zero",now+5)
        NexusPreferencePredictionJournal.feedback(context,unseen,90,"fixture-feedback-ninety",now+5)
        NexusPreferencePredictionJournal.feedback(context,seen,100,"fixture-change-of-mind",now+6)
        val result=NexusPreferencePredictionJournal.calibration(context,journalDomain)
        check(result.groups==2&&result.forecasts==2&&result.meanAbsoluteError==40.0)
        check(result.familiarSubject.meanAbsoluteError==70.0&&result.unseenSubject.meanAbsoluteError==10.0)
    }
}
