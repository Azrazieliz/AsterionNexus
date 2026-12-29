package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** A completed automatic Original Character filing is an earlier open-set
 * result, not an owner declaration that the subject can never be identified.
 * Re-observation must not reset its filing, adjudicate an owner's correction,
 * or accept a proposed group as an identity. */
internal object CoreUnknownReconsideration {
    fun unresolved(e:JSONObject):Boolean{
        if(e.optString("schema")!="nexus.core-native-recognition/1"||e.optString("interpretation")!="grounded-interpretation"||
            !e.optBoolean("originalCharacter")||e.optJSONObject("filingTaxonomy")==null)return false
        val subjects=e.optJSONArray("subjects")?:return false
        val subject=subjects.optJSONObject(0)?:return false
        if(subjects.length()!=1||!subject.has("identity")||!subject.isNull("identity")||
            subject.optString("status")!="unknown-under-calibrated-scope")return false
        val members=subject.optJSONArray("members")?:return false
        return members.length()>0&&(0 until members.length()).all{i->
            val row=members.optJSONObject(i)?:return@all false
            val h=row.optJSONObject("openSetHypothesis")?:return@all false
            row.optBoolean("pageScanComplete")&&row.optString("status")=="unknown-under-calibrated-scope"&&
                h.optString("state")=="supported-no-known-match"&&h.optBoolean("candidateCoverageComplete")&&h.optInt("missingCandidateComparisons",-1)==0
        }
    }
    fun eligible(db:SQLiteDatabase,image:Int,revision:String,ref:CoreOwnerArtworkAnalysis.Ref,proof:String,sha:String):Boolean{
        val evidence=db.rawQuery("""SELECT e.evidence FROM fusion_native_recognition_evidence e
            JOIN fusion_automation_state a ON a.image_id=e.image_id
            JOIN images i ON i.image_id=e.image_id AND i.active=1
            WHERE e.image_id=? AND e.source_revision=? AND e.edition=? AND e.authority=? AND e.proof=?
            AND a.state='complete' AND a.pipeline_complete=1 AND a.organization_complete=1 AND a.needs_review=0
            AND a.source_modified_at_ms=COALESCE(i.modified_at_ms,i.last_modified_ms,0)
            AND (SELECT COUNT(*) FROM fusion_image_subjects s WHERE s.image_id=e.image_id)=1
            AND EXISTS(SELECT 1 FROM fusion_image_subjects s WHERE s.image_id=e.image_id AND s.status='unresolved' AND s.resolved_character_id IS NULL)
            AND NOT EXISTS(SELECT 1 FROM fusion_native_series_membership m WHERE m.image_id=e.image_id)
            AND NOT EXISTS(SELECT 1 FROM fusion_image_canonical_tags t WHERE t.image_id=e.image_id AND t.source='manual')
            AND NOT EXISTS(SELECT 1 FROM review_items r WHERE r.image_id=e.image_id AND r.status='pending')
            AND NOT EXISTS(SELECT 1 FROM fusion_native_rating_decisions d WHERE d.image_id=e.image_id)
            AND NOT EXISTS(SELECT 1 FROM fusion_native_category_refile f WHERE f.image_id=e.image_id)""",
            arrayOf(image.toString(),revision,ref.edition,ref.authority.toString(),proof)).use{r->if(r.moveToFirst())JSONObject(r.getString(0))else null}
            ?:return false
        return unresolved(evidence)&&evidence.optJSONObject("original")?.optString("sha256")==sha
    }
    /** Consume only one actually calibrated, current signed native winner;
     * a failed/ambiguous/open-set output cannot replace the earlier proof. */
    fun winner(output:CoreOwnerArtworkAnalysis.Result,ref:CoreOwnerArtworkAnalysis.Ref,sha:String,
               fullRoster:String,characterRoster:String):CoreOwnerArtworkAnalysis.RecognizedSubject?{
        if(output.edition!=ref.edition||output.sourceSha!=sha||output.abstained||!output.receiptSha.matches(Regex("[a-f0-9]{64}")))return null
        val route=output.nativeRoute?.takeUnless{it.originalCharacter}?:return null
        val subject=route.subjects.singleOrNull()?:return null
        val body=output.nativeRecognition?.let(::JSONObject)?:return null
        if(body.optString("schema")!="nexus.core-native-recognition/1"||body.optString("interpretation")!="grounded-interpretation"||
            body.optString("recognitionRosterDigest")!=fullRoster||body.optString("recognitionCharacterRosterDigest")!=characterRoster||
            body.optJSONObject("original")?.optString("sha256")!=sha)return null
        val observations=body.optJSONArray("subjects")?:return null
        val accepted=body.optJSONArray("acceptedSeriesSubjects")?:return null
        val observed=observations.optJSONObject(0)?:return null
        val chosen=accepted.optJSONObject(0)?:return null
        if(observations.length()!=1||accepted.length()!=1||observed.optString("status")!="identified-inferred"||
            observed.optString("identity")!=subject.identity||chosen.optInt("subjectIndex",-1)!=0||
            chosen.optString("identity")!=subject.identity)return null
        val knowledge=chosen.optJSONObject("knowledge")?:return null
        return subject.takeIf{knowledge.optString("namespace")==it.knowledge.namespace&&knowledge.optString("revision")==it.knowledge.revision&&
            knowledge.optString("sha")==it.knowledge.sha}
    }
}
