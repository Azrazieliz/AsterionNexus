package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONObject

/** Exact location and source-revision receipts. Same-content files in
 * different locations do not acquire one another's owner review history.
 * A retained review never grants canonical, learning or publication rights. */
internal object NexusNativeReviewEvidence{
    private val P=NexusCorpusProtocol
    data class Location(val kind:String,val scope:String,val identity:String){
        init{require(valid(kind,scope,identity))}
        val key:String get()=key(kind,scope,identity)
        // These are retained provider proofs, not new byte reads. An unknown
        // provider revision cannot resolve an otherwise unverified digest.
        fun revision(bytes:Long,mime:String,modified:Long?,md5:String?,path:String?):String?{
            if(bytes<=0)return null
            val v=JSONObject().put("sourceKey",key).put("bytes",bytes)
            return when(kind){
                "terabox"->if(md5!=null&&md5.matches(Regex("[0-9a-f]{32}"))&&!path.isNullOrBlank())
                    P.digest(v.put("md5",md5).put("path",path)) else null
                "device-tree"->if(modified!=null&&modified>0&&mime.isNotBlank())
                    P.digest(v.put("modified",modified).put("mime",mime))else null
                else->null
            }
        }
    }
    private fun valid(kind:String,scope:String,id:String):Boolean{
        if(id.isBlank()||id.length>4096||scope.length>4096||id.any{it.isISOControl()}||scope.any{it.isISOControl()})return false
        return when(kind){
            "registry-all"->scope.isEmpty()&&(id.toLongOrNull()?:0)>0
            "terabox"->P.uuid.matches(scope)&&(id.toLongOrNull()?:0)>0
            "device-tree"->scope.startsWith("content://")
            "direct"->scope.isEmpty()&&P.sha.matches(id)
            else->false
        }
    }
    @JvmStatic fun key(kind:String,scope:String,id:String):String{
        require(valid(kind,scope,id))
        return P.digest(JSONObject().put("kind",kind).put("scope",scope).put("identity",id))
    }
    fun registered(id:Long)=Location("registry-all","",id.toString())
    fun cloud(account:String,fsId:Long)=Location("terabox",account,fsId.toString())
    fun device(tree:String,id:String)=Location("device-tree",tree,id)
    fun selected(c:Context,uri:Uri,registered:NexusRegistry.Item?,remote:NexusCloudOperations.Remote?):Location{
        if(registered!=null)return this.registered(registered.locationId)
        if(remote!=null)return cloud(remote.account,remote.fsId)
        if(DocumentsContract.isDocumentUri(c,uri)&&DocumentsContract.isTreeUri(uri)){
            val authority=checkNotNull(uri.authority)
            val root=DocumentsContract.buildTreeDocumentUri(authority,DocumentsContract.getTreeDocumentId(uri))
            // A direct document grant is not a whole-tree grant.
            if(NexusCorpusDevice.trees(c).any{it==root})
                return device(root.toString(),DocumentsContract.getDocumentId(uri))
        }
        return Location("direct","",P.digest(uri.toString()))
    }
    fun observed(s:NexusCorpusConsent.Scope,e:NexusCorpusInventory.Entry):Location=
        when(s.kind){
            "registry-all"->registered(e.fsId)
            "terabox"->cloud(s.account,e.fsId)
            "device-tree"->device(s.root,e.path)
            else->error("Unsupported review source kind")
        }
    internal fun projection(review:JSONObject,event:String,location:Location,sha:String,bytes:Long):JSONObject{
        P.require(review.getString("schema")=="nexus.native-recognition-owner-review/1"&&review.getString("event")==event&&
            review.getString("sourceKey")==location.key&&review.getString("sha256")==sha&&review.getLong("bytes")==bytes&&
            review.get("canonicalWrite")==false&&review.get("independentAcceptance")==false&&review.get("learningAuthorized")==false,
            "INTEGRITY","Retained owner recognition review binding is invalid")
        P.require(review.getString("choice") in (setOf("confirm-observation","reject","abstain","propose-candidate")+
            NexusNativeRecognitionReview.correctionChoices),
            "INTEGRITY","Unknown owner recognition disposition")
        if(review.getString("choice")=="reject")review.optJSONObject("candidate")?.let{candidate->
            val descriptor=candidate.optJSONObject("descriptor");val page=if(candidate.isNull("pageIndex"))null else candidate.getInt("pageIndex")
            val subject=review.getJSONObject("subject")
            P.require(candidate.getString("identity").matches(Regex("CH[0-9]+"))&&candidate.getInt("index")>=0&&
                P.sha.matches(candidate.getString("candidateDigest"))&&review.optJSONObject("selectedAttribute")==null&&
                review.optJSONObject("selectedTaxonomyTeaching")==null&&
                (if(page==null)descriptor==null else page>=0&&descriptor!=null&&descriptor.getString("kind")=="candidate-comparisons"&&
                    descriptor.getJSONObject("selection").getString("subject")==subject.getString("subject")&&
                    descriptor.getJSONObject("selection").getInt("reading")==review.getInt("reading")&&
                    descriptor.getJSONObject("selection").getInt("ordinal")==page),
                "INTEGRITY","Stored rejected Character does not bind the exact reviewed candidate page")
        }
        review.optJSONObject("selectedAttribute")?.let{chosen->
            val positive=chosen.getBoolean("positive")
            val subject=review.getJSONObject("subject")
            P.require(chosen.getString("schema")=="nexus.native-reviewed-attribute-selection/1"&&
                chosen.get("canonicalWrite")==false&&chosen.getString("subject")==subject.getString("subject")&&
                chosen.getInt("region")==subject.getInt("region")&&P.sha.matches(chosen.getString("observationDigest"))&&
                chosen.getString("term").matches(Regex("[A-Za-z][A-Za-z0-9._:-]*"))&&
                !chosen.getString("term").matches(Regex("CH[0-9]+"))&&
                review.getString("choice")== (if(positive)"confirm-observation" else "reject")&&
                subject.getJSONArray("families").let{a->(0 until a.length()).any{a.getString(it)==chosen.getString("family")}},
                "INTEGRITY","Stored selected observation does not bind the exact reviewed subject")
        }
        review.optJSONObject("selectedTaxonomyTeaching")?.let{chosen->
            NexusNativeRecognitionReview.validateTaxonomyTermPin(chosen.getJSONObject("term"))
            val subject=review.getJSONObject("subject");val positive=chosen.getBoolean("positive")
            P.require(review.optJSONObject("selectedAttribute")==null&&chosen.getString("schema")=="nexus.native-owner-taxonomy-teaching/1"&&
                chosen.get("canonicalWrite")==false&&chosen.get("claimsNativeObservation")==false&&
                chosen.getBoolean("ownerObservedVisibleApplicable")&&chosen.getString("subject")==subject.getString("subject")&&
                chosen.getInt("region")==subject.getInt("region")&&review.getString("choice")== (if(positive)"confirm-observation" else "reject"),
                "INTEGRITY","Stored owner taxonomy teaching does not bind the exact reviewed subject")
        }
        if(review.getString("choice") in NexusNativeRecognitionReview.correctionChoices){
            val correction=review.getJSONObject("protectedCorrection")
            val proof=correction.getJSONObject("certificate")
            val scope=NexusNativeRecognitionReview.Scope(proof.getString("kind"),if(proof.isNull("family"))null else proof.getString("family"))
            NexusNativeRecognitionReview.validateComparison(proof,review.getString("namespace"),review.getString("revision"),
                review.getString("object"),review.getInt("reading"),review.getJSONObject("subject").getString("subject"),scope,
                correction.getString("alternativeObject"),correction.getInt("alternativeReading"),false)
            P.require(correction.get("independentAcceptance")==false&&correction.getString("certificateDigest")==NexusNativeRecognitionReview.digest(proof),
                "INTEGRITY","Stored native correction certificate changed")
        }
        return JSONObject().put("kind","native-recognition-owner-review").put("source","NexusRegistry.native_recognition_reviews")
            .put("reviewReceiptDigest",P.digest(review)).put("review",review)
            .put("claimsCanonicalTruth",false).put("learningAuthorized",false)
    }
    /** Reuse one schema inspection per read transaction. No database is
     * created or upgraded by ordinary Library metadata access. */
    class Reader(private val db:SQLiteDatabase){
        private val available=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='native_recognition_reviews'",null).use{it.moveToFirst()}
        private val revisionAvailable=available&&db.rawQuery("PRAGMA table_info(native_recognition_reviews)",null).use{r->
            var present=false;while(r.moveToNext())if(r.getString(1)=="source_revision")present=true;present
        }
        /** Conflicting historical hashes fail closed. A verified review
         * read is historical evidence of a source revision, not a fresh
         * provider read or an independently qualified acquisition result. */
        fun retainedDigest(location:Location,revision:String?,bytes:Long):String?{
            if(revision==null||bytes<=0||!revisionAvailable)return null
            return db.rawQuery("SELECT DISTINCT source_sha FROM native_recognition_reviews WHERE source_key=? AND source_revision=? AND source_bytes=? LIMIT 2",
                arrayOf(location.key,revision,bytes.toString())).use{r->
                if(!r.moveToFirst())null else{
                    val sha=r.getString(0)
                    P.require(P.sha.matches(sha)&&!r.moveToNext(),"STALE","Conflicting retained recognition original proofs; verify the current source")
                    sha
                }
            }
        }
        /** Append complete exact owner evidence. Never introduce candidate
         * tags into the canonical association or tag filtering mechanisms.
         * The bounded v1 envelope rejects an oversized record explicitly. */
        fun append(asset:JSONObject,location:Location,sha:String,bytes:Long){
            if(!available)return
            require(P.sha.matches(sha)&&bytes>0)
            val observations=asset.getJSONArray("observations")
            val corrections=asset.getJSONArray("corrections")
            var used=P.utf8(P.canonical(asset)).size.toLong()
            db.rawQuery("SELECT event_id,record_json FROM native_recognition_reviews WHERE source_key=? AND source_sha=? AND source_bytes=? ORDER BY id",
                arrayOf(location.key,sha,bytes.toString())).use{rows->
                while(rows.moveToNext()){
                    val review=JSONObject(rows.getString(1))
                    val entry=projection(review,rows.getString(0),location,sha,bytes)
                    used=Math.addExact(used,P.utf8(P.canonical(entry)).size.toLong()+1)
                    P.require(used<=256L*1024-8192,"RESOURCE","Exact owner-review evidence exceeds the v1 per-asset metadata envelope")
                    (if(review.getString("choice") in setOf("propose-candidate","propose-protected-correction"))corrections else observations).put(entry)
                }
            }
        }
    }
}
