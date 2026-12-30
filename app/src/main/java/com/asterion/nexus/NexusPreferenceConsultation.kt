package com.asterion.nexus

import android.content.Context
import com.ailm.android.runtime.CorePreferenceEvidence
import org.json.JSONArray
import org.json.JSONObject

/** A focused Control consultation of exact known Library originals. It
 * consults the sole owner Knowledge authority and never opens or acquires
 * media, chooses a reference, writes a personal observation, or asserts
 * suitability for a current creative project. */
internal object NexusPreferenceConsultation {
    private val model=NexusPersonalUnderstanding
    private fun registered(c:Context,sha:String):NexusPersonalUnderstanding.Work? {
        val present=NexusRegistry(c).retainedResultIndex().use{h->
            h.readableDatabase.rawQuery("""SELECT 1 FROM locations WHERE sha256=?
                UNION SELECT 1 FROM device_content_proofs WHERE sha256=? LIMIT 1""",arrayOf(sha,sha)).use{it.moveToFirst()}
        }
        // Historical Download bindings can supply descriptors for genuine
        // old ratings, but cannot independently make a removed work a
        // currently registered consultation candidate.
        return if(present)NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)else null
    }
    internal fun row(sha:String,assessment:NexusPersonalUnderstanding.ExactAssessment?,
                     adjustment:NexusPreferenceCalibration.Adjustment?=null):JSONObject {
        val row=JSONObject().put("sha256",sha).put("ratingScale",com.ailm.android.runtime.PersonalRating.SCHEMA)
        if(assessment==null)return row.put("state","unavailable-in-scope")
        val owner=assessment.owner
        val prediction=assessment.estimate
        return row.put("state","assessed").put("domain",assessment.domain)
            .put("ownerRating",owner?.score?:JSONObject.NULL)
            .put("ownerRatingState",if(owner?.score!=null)"rated"else if(owner!=null)"cleared"else "unknown")
            .put("ownerEvidence",owner?.eventId?:JSONObject.NULL)
            .put("effectiveRating",owner?.score?:prediction?.rating?:JSONObject.NULL)
            .put("effectiveRatingKind",if(owner?.score!=null)"owner"else if(prediction!=null)"suggested"else "unknown")
            .put("suggested",prediction?.let{e->JSONObject()
                .put("rating",e.rating).put("revision",e.revision).put("modelConfidence",e.confidence)
                .put("confidence",e.confidence*(adjustment?.factor?:1.0))
                .put("calibrationCohorts",adjustment?.cohorts?:JSONObject.NULL)
                .put("independentSupport",e.support).put("reason",e.reason)
                .put("family",e.family?:JSONObject.NULL)
                .put("evidenceReferences",JSONArray(e.evidenceReferences))
                .put("familiarSubject",e.familiarSubject?:JSONObject.NULL)
                .put("familiarCreator",e.familiarCreator?:JSONObject.NULL)
                .put("familiarSeries",e.familiarSeries?:JSONObject.NULL)
            }?:JSONObject.NULL)
    }
    fun assess(c:Context,query:NexusPreferencePeerContract.WorkAssessment):JSONObject {
        val scope=query.scope;val authority=checkNotNull(scope.expectedAuthority);val revision=checkNotNull(scope.expectedRevision)
        val state=model.authorityState(c)
        NexusPreferencePeerContract.validateCurrent(scope,state,state.getLong("revision"),state.getString("knowledgeAuthority"))
        val port=checkNotNull(CorePreferenceEvidence.port){"Owner judgement route unavailable"}
        val calibrationRevision=NexusPreferencePredictionJournal.revision(c,scope.domain)
        val descriptors=linkedMapOf<String,NexusPersonalUnderstanding.Work?>()
        val observed=linkedMapOf<String,CorePreferenceEvidence.OwnerJudgement?>()
        val rows=query.shas.map{sha->
            val work=registered(c,sha);descriptors[sha]=work
            val assessment=work?.let{
                model.assessExact(c,it.copy(context=scope.context),scope.domain,authority,revision)
            }
            if(assessment==null)return@map row(sha,null)
            // Core already gives the same immediate precedence to an explicit
            // registry rating/clear while its authority event is in flight.
            // Never mix that newer pending change with an older revision.
            val committed=assessment.owner?.let{CorePreferenceEvidence.OwnerJudgement(it.score,it.observedAt)}
            check(port.ownerJudgement(sha)==committed){"PREFERENCE_REVISION_CONFLICT"}
            observed[sha]=committed
            val adjustment=assessment.estimate?.let{NexusPreferencePredictionJournal.attenuation(c,scope.domain,it,calibrationRevision,work?.copy(context=scope.context))}
            row(sha,assessment,adjustment)
        }
        // Recognition, registry and calibration can update independently of
        // the authority. Reject a mixed consultation instead of returning
        // stale evidence with current-looking provenance.
        check(descriptors.all{(sha,work)->registered(c,sha)==work}&&
            observed.all{(sha,rating)->port.ownerJudgement(sha)==rating}&&
            NexusPreferencePredictionJournal.revision(c,scope.domain)==calibrationRevision){"PREFERENCE_REVISION_CONFLICT"}
        return state.put("schema","nexus.owner-work-assessment/1")
            .put("domain",scope.domain).put("context",JSONObject(scope.context)).put("calibrationRevision",calibrationRevision)
            .put("works",JSONArray(rows)).put("mediaAvailabilityVerified",false)
            .put("referenceSuitabilityEstablished",false).put("acquisitionAuthorized",false)
    }
}
