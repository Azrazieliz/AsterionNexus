package com.asterion.nexus

import org.json.JSONObject

/** The evaluator owns the private cases. Android checks the signed closure
 * against the live pair; no arm receipt alone can select a production route. */
internal object NexusProductionMatrix {
    const val CHECK="closed-matched-production-axes"
    const val MODE="sealed-matched-axes/1"
    private val p=NexusCorpusProtocol
    private val fixed=setOf("previous/previous","candidate/candidate")
    private val crossed=fixed+setOf("previous/candidate","candidate/previous")

    internal fun verify(matrix:JSONObject,contract:String,changed:Boolean,total:Int?=null){
        val expected=if(changed)crossed else fixed
        val digests=matrix.getJSONObject("arms")
        val keys=digests.keys().asSequence().toSet()
        val values=keys.map{digests.getString(it)}
        require(matrix.getString("schema")=="asterion.closed-production-matrix/1"&&
            matrix.getString("contractDigest")==contract&&p.sha.matches(contract)&&
            p.sha.matches(matrix.getString("allocation"))&&matrix.getInt("attempted")>0&&
            (total==null||matrix.getInt("attempted")==total)&&matrix.getBoolean("crossed")==changed&&
            matrix.get("standaloneActivation")==false&&matrix.get("statisticalClaimForIsolatedEffects")==false&&
            keys==expected&&values.all{p.sha.matches(it)}&&values.toSet().size==expected.size){
            "Missing or changed independent delivery commitments."
        }
    }

    fun requirePair(verified:JSONObject,role:String,changed:Boolean){
        val checks=verified.optJSONObject("capabilities")?.optJSONObject(role)?.optJSONArray("exactChecks")
        val expected=checks!=null&&(0 until checks.length()).any{checks.getString(it)==CHECK}
        if(!expected){
            require(!verified.has("productionMatrix"))
            return // No retrospective change to older exact scopes.
        }
        val matrix=verified.getJSONObject("productionMatrix")
        verify(matrix,verified.getString("contractDigest"),changed)
        require(matrix.getString("role")==role&&matrix.get("protected")==true){
            "The matched operation did not preserve the exact deployment controls."
        }
    }
}
