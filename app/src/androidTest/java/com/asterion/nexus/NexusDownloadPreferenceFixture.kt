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
            // Editing an existing custom module is live authority over
            // already indexed members, not a future-discovery preference.
            val originalFolder=checkNotNull(db.destination(module,"default"))
            db.putModule(module,"Neutral fixture","exhaustive")
            val automatic=checkNotNull(db.claim(module,"custom-policy-exhaustive",30_000L))
            check(db.destination(module,"default")==originalFolder)
            db.putModule(module,"Neutral fixture","selection")
            check(!db.isCurrent(automatic)&&db.claim(module,"custom-policy-selection",30_000L)==null)
            db.putModule(module,"Neutral fixture","preference")
            repeat(3){check(db.refreshCustomPolicyProjection(module,1){false})}
            check(!db.refreshCustomPolicyProjection(module,1){false})
            check(db.claim(module,"custom-policy-preference",30_000L)==null)
            // Explicit acquisition authority does not depend on inferred taste.
            db.select(unrelated.id)
            val chosen=checkNotNull(db.claim(module,"neutral-preference-fixture",30000))
            check(chosen.work.id==unrelated.id&&db.refreshClaimAuthority(chosen))
            db.putModule(module,"Neutral fixture","selection")
            check(db.isCurrent(chosen))
            db.putDestination(module,"default",NexusDownloadV11Store.Destination("fixture-account","/owned/new-books",3))
            check(!db.isCurrent(chosen))
            val rebound=checkNotNull(db.claim(module,"custom-policy-rebound",30_000L))
            check(rebound.work.id==unrelated.id&&db.destination(module,"default")?.remoteId==3L)
            db.release(rebound)
            check(!db.requestProjectReference(unknown.id,"unverified-project","version","missing view"))
        }
        // Exact retained feedback must follow a corrected source projection,
        // not continue teaching both the obsolete and corrected attribution.
        val sourceDomain="Books"
        fun f(k:String,v:String)=Understanding.Facet("observed",k,v)
        val oldCreator=f("author","Old attribution")
        val currentCreator=f("author","Verified attribution")
        val preserved=f("genre","adventure")
        val independent=Understanding.Facet("narrative","viewpoint","first person")
        val exact=Understanding.Work(sourceDomain,"sha:"+"9".repeat(64),"verified-family",listOf(oldCreator,preserved),mapOf("scope" to "evening"))
        Understanding.recordRating(context,exact,0,"fixture-descriptor-rated",now+1)
        Understanding.recordFeatureRating(context,exact,preserved,91,"fixture-feature-rated",now+2)
        Understanding.recordObservedFacets(context,exact.identity,sourceDomain,listOf(independent),
            "fixture-independent-index","verified-index-receipt","fixture-independent-observation",now+3)
        val before=Understanding.revision(context)
        val replacement=exact.copy(facets=listOf(currentCreator),context=emptyMap())
        val effective=checkNotNull(Understanding.reconcileRetainedDescriptor(context,replacement,setOf("observed" to "author"),"fixture-current-source"))
        val terms=Understanding.dependencyTerms(context,effective)
        check(terms.none{it.contains("old attribution")}&&terms.any{it.contains("verified attribution")}&&terms.any{it.contains("first person")}&&terms.any{it.contains("adventure")})
        check(effective.context["scope"]=="evening"&&Understanding.ownerRating(context,exact)==0)
        val changed=Understanding.changedDependencies(context,sourceDomain.lowercase(),before,"",100)
        check(changed.any{it.contains("old attribution")}&&changed.any{it.contains("verified attribution")})
        val after=Understanding.revision(context)
        check(Understanding.reconcileRetainedDescriptor(context,replacement,setOf("observed" to "author"),"fixture-current-source")==effective)
        check(Understanding.revision(context)==after&&Understanding.ratingHistory(context,exact).getJSONArray("history").length()==1)
        val unseenCorrection=exact.copy(identity="sha:"+"8".repeat(64))
        check(Understanding.reconcileRetainedDescriptor(context,unseenCorrection,setOf("observed" to "author"),"fixture-unseen-source")==null)
        check(Understanding.revision(context)==after)

        verifyExploratorySelection(context)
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
        // Actual journal/stratum route, not a handcrafted confidence flag.
        // Synthetic fixture scores remain isolated; everyday attenuation
        // requires independently recorded real owner feedback.
        val familyDomain="Neutral family calibration"
        val family=prediction.copy(rating=80,confidence=0.8,family="contextual-facets",
            evidenceReferences=listOf("fixture-evidence"))
        fun familyWork(i:Int):Understanding.Work{
            val hash=java.security.MessageDigest.getInstance("SHA-256").digest("fixture-family:$i".toByteArray())
                .joinToString(""){"%02x".format(it)}
            return Understanding.Work(familyDomain,"sha:$hash","independent-$i")
        }
        check(NexusPreferencePredictionJournal.attenuation(context,familyDomain,family)==null)
        repeat(30){i->
            val w=familyWork(i)
            NexusPreferencePredictionJournal.remember(context,w,family,now+10+i)
            NexusPreferencePredictionJournal.feedback(context,w,60,"fixture-family-feedback-$i",now+50+i)
        }
        check(NexusPreferencePredictionJournal.attenuation(context,familyDomain,family)?.factor==0.5)
        check(NexusPreferencePredictionJournal.attenuation(context,familyDomain,family.copy(family="interaction"))==null)
        check(NexusPreferencePredictionJournal.attenuation(context,familyDomain,family.copy(familiarSubject=false))==null)
        val untimed=familyWork(101)
        NexusPreferencePredictionJournal.remember(context,untimed,family,now+30)
        NexusPreferencePredictionJournal.feedback(context,untimed,0,"fixture-undated-owner-event",0L)
        NexusPreferencePredictionJournal.feedback(context,untimed,100,"fixture-later-change",now+100)
        check(NexusPreferencePredictionJournal.calibration(context,familyDomain).forecasts==30)
        val raw=context.getDatabasePath("nexus-preference-predictions.db")
        android.database.sqlite.SQLiteDatabase.openDatabase(raw.path,null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use{db->
            db.rawQuery("SELECT model_family,evidence_refs FROM forecasts WHERE identity=?",arrayOf(familyWork(1).identity)).use{r->
                check(r.moveToFirst()&&r.getString(0)=="contextual-facets"&&r.getString(1).contains("fixture-evidence"))
            }
        }
    }
    /** Isolated synthetic catalogue and process-only offline authority. The
     * inserted ordinary-cost witness stands in for a retained receipt; this
     * fixture performs no provider retrieval or TeraBox publication. */
    private fun verifyExploratorySelection(context:Context){
        val browser=java.util.UUID.randomUUID().toString();val upload=java.util.UUID.randomUUID().toString()
        val module="Neutral exploratory fixture"
        val source=Source("neutral-exploration-source","https://neutral.example.org/","Neutral catalogue",module)
        com.openlocal.office.core.OfflineFilesystemFixture.open(context,browser,upload).use{
            NexusDownloadV11Store(context).use{db->
                db.putModule(module,"Neutral exploratory fixture","preference");db.putSource(source)
                db.writableDatabase.execSQL("INSERT INTO objects(account,path,remote_id,bytes,sha,checksum,module,verified_at,valid) VALUES(?,?,?,?,?,?,?,?,1)",
                    arrayOf<Any>(browser,"/fixture/ordinary",901L,100L,"f".repeat(64),"1".repeat(32),module,1L))
                fun work(id:String,bytes:Long,digest:String)=Work(id,source.id,module,id,id,"edition-1",
                    listOf(Member("one","https://neutral.example.org/"+id,"work.bin",bytes=bytes,sha256=digest)),true,
                    JSONObject().put("preferenceExploration",true).put("genre","unfamiliar-"+id).toString())
                val cheap=work("neutral-affordable",50,"2".repeat(64));val ordinary=work("neutral-ordinary",100,"3".repeat(64))
                val expensive=work("neutral-costly",10000,"4".repeat(64))
                for(w in listOf(cheap,ordinary,expensive))db.putWork(db.projectPreference(w))
                val before=JSONObject(checkNotNull(db.work(cheap.id)).metadata)
                check(before.getString("preferenceDecision")=="EXPLORE"&&!before.getBoolean("preferenceEligible")&&!before.has("suggestedRating"))
                check(db.claim(module,"exploration-before-choice",30_000L)==null)
                // A flag in source metadata alone cannot authorize retrieval.
                val projected=NexusDownloadV11Preference.projection(context,ordinary,{100L},explorationSelected=true)
                check(JSONObject(projected.metadata).getBoolean("preferenceExplorationAuthorized"))
                db.putWork(projected)
                check(db.claim(module,"untrusted-choice-metadata",30_000L)==null)
                check(db.selectExploration(module,setOf(expensive.id,ordinary.id,cheap.id)))
                val claim=checkNotNull(db.claim(module,"exploration-after-choice",30_000L));check(claim.work.id==cheap.id)
                val admitted=JSONObject(claim.work.metadata)
                check(admitted.getString("preferenceDecision")=="EXPLORATORY_ACQUIRE"&&!admitted.has("suggestedRating")&&!admitted.has("personalRating"))
                val descriptor=NexusDownloadV11Preference.descriptor(cheap)
                check(Understanding.ownerRating(context,descriptor)==null)
                Understanding.recordRating(context,descriptor,0,"fixture-exploration-zero",System.currentTimeMillis())
                check(!db.refreshClaimAuthority(claim))
                val corrected=JSONObject(checkNotNull(db.work(cheap.id)).metadata)
                check(corrected.getInt("personalRating")==0&&!corrected.getBoolean("preferenceEligible"))
                check(!db.selectExploration(module,setOf(cheap.id)))
                check(db.claim(module,"exploration-after-correction",30_000L)==null)
            }
        }
    }

}
