package com.asterion.nexus

import org.json.JSONObject

/** Reuse the native independent verdict and measured held-out predecessor
 * comparisons. This predicate does not qualify a draft or generate a witness. */
internal object NexusCreatorAdoption {
    private const val PROTOCOL="asterion.creator-downstream-qualification/1"
    private const val WITNESS="downstream_mechanism_utility"
    private val p=NexusCorpusProtocol
    data class Consumer(val profile:String,val namespace:String,val revision:String,val sha:String,val bytes:Long,val operation:String){
        fun matches(value:JSONObject):Boolean=value.get("namespace")==namespace&&value.get("revision")==revision&&
            value.get("operation")==operation&&value.getJSONArray("dependencies").length()==0
        fun matches(pin:NexusPrivateReviewSource.Binding):Boolean=pin.kind=="integrated"&&pin.profile==profile&&
            pin.namespace==namespace&&pin.revision==revision&&pin.sha==sha&&pin.bytes==bytes
    }
    data class Proof(val referenceCases:Int,val comparisonSha256:String,val consumer:Consumer)

    fun consumer(registry:JSONObject):Consumer{
        require(registry.length()==1){"Choose one exact current Executable for this reviewed task."}
        val row=registry.getJSONObject(registry.keys().next())
        val source=row.getJSONObject("source")
        require(row.get("executionAuthorized")==true&&row.getJSONArray("dependencies").length()==0&&
            source.get("kind")=="integrated"&&source.get("key")==source.get("sha256"))
        return Consumer(source.getString("profile"),source.getString("namespace"),source.getString("revision"),
            source.getString("sha256"),source.getLong("bytes"),row.getString("operation")).also{
            require(it.profile.matches(Regex("E0[1-8]"))&&p.uuid.matches(it.namespace)&&p.sha.matches(it.revision)&&
                p.sha.matches(it.sha)&&it.bytes>0L&&it.operation.isNotBlank())
        }
    }


    fun proof(receipt:JSONObject,namespace:String,revision:String,sha:String,consumer:Consumer):Proof {
        require(receipt.get("published")==true && receipt.get("publicationReadbackVerified")==true &&
            receipt.get("phase")=="complete" && receipt.get("status")=="independently_admitted_native_file" &&
            receipt.get("namespace")==namespace && receipt.get("revision")==revision && receipt.get("publishedSha256")==sha &&
            p.sha.matches(revision) && p.sha.matches(sha)){
            "This is not a new fully registered, independently reviewed publication."
        }
        val verify=receipt.getJSONObject("verification")
        require(verify.get("independent")==true && verify.get("actualExecution")==true &&
            verify.get("candidateRevision")==revision && verify.get("candidateSha256")==sha &&
            verify.getJSONObject("witnesses").getJSONObject(WITNESS).get("verdict")=="true"){
            "Independent review did not qualify how this exact revision affects another Executable."
        }
        val report=verify.getJSONObject("downstream")
        val candidate=report.getJSONObject("candidate")
        require(report.get("protocol")==PROTOCOL && report.get("complete")==true &&
            report.get("independentWitness")==WITNESS && report.get("outputChangeImpliesGain")==false &&
            candidate.get("namespace")==namespace && candidate.get("revision")==revision && candidate.get("sha256")==sha &&
            report.getLong("unmatchedAttempts")==0L && report.getLong("matchedComparisons")>0L){
            "The exact candidate must complete all matched downstream comparisons."
        }
        val counters=report.getJSONObject("referenceCases")
        val required=counters.getInt("required")
        val cases=report.getJSONArray("cases")
        require(required in 1..4096 && cases.length()==required && counters.getInt("metFloor")==required &&
            counters.getInt("incomplete")==0){"Complete and pass every held-out reference case before using this revision."}
        val ids=mutableSetOf<String>()
        for(i in 0 until required){
            val row=cases.getJSONObject(i)
            val comparison=row.getJSONObject("referenceComparison")
            val minimum=comparison.getDouble("minimumGain")
            val measured=comparison.getDouble("weakestMeanGain")
            require(row.get("complete")==true && consumer.matches(row.getJSONObject("consumer")) && ids.add(row.getString("task")) && p.sha.matches(row.getString("comparisonDigest")) &&
                comparison.get("meetsFloor")==true && comparison.getInt("regressions")==0 &&
                minimum.isFinite() && minimum>0.0 && measured.isFinite() && measured>=minimum){
                "Not every held-out comparison improved at its frozen threshold."
            }
            val contrasts=row.getJSONArray("observedContrasts")
            require((0 until contrasts.length()).map(contrasts::getJSONObject).count{
                it.opt("control")=="predecessor" && it.opt("completedOutputChanged")==true
            }==1){"Each measured case must change the actual consumer output against the exact predecessor."}
        }
        return Proof(required,p.digest(report),consumer)
    }

    /** The native registry resolves every predecessor by name. With one
     * authorized mechanism, none of the matched trials can resolve another base. */
    fun requireBase(registry:JSONObject,namespace:String,profile:String,revision:String,sha:String):Long{
        require(registry.length()==1){"The frozen tests must select just the exact active predecessor as their mechanism."}
        val entry=registry.getJSONObject(registry.keys().next())
        val p=entry.getJSONObject("source")
        require(entry.get("executionAuthorized")==true && p.get("kind")=="knowledge" &&
            p.get("namespace")==namespace && p.get("profile")==profile && p.get("revision")==revision &&
            p.get("sha256")==sha && p.get("key")==sha){
            "The independently compared predecessor is not the active Knowledge file."
        }
        return p.getLong("bytes").also{require(it>0L)}
    }
}
