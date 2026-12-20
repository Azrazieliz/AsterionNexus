package com.asterion.nexus

import org.json.JSONObject

/** The declared result of the existing reviewed Creator path. A linked
 * construction is visible evidence, never the default proposal or an issue grant. */
internal object NexusCreatorRetained {
    private val p=NexusCorpusProtocol
    const val PROPOSAL="owned:E09-result"
    const val CONSTRUCTION="owned:E09-construction"
    private const val METHOD="produce/knowledge-proposal"
    const val OPEN_REVIEW="result.openCreatorProposal"

    /** The focus has already resolved and matched the exact immutable
     * receipt, project and revision. This decides presentation only. */
    fun openReview(requested:Boolean,focused:String?,locator:String,profile:String,mime:String):Boolean =
        requested && profile=="E09" && mime=="application/json" && focused=="m:"+locator

    data class Proof(val page:Int,val proposal:String,val construction:String,val namespace:String,val revision:String,
                     val operation:String,val kind:String,val resolver:String,val confirmation:String,
                     val certificate:String,val instruction:String,val request:String)

    fun primary(native:JSONObject,namespace:String,revision:String):Proof?{
        if(!native.has("creatorRequest"))return null
        val owner=native.getJSONObject("creatorRequest")
        val review=native.getJSONObject("measuredProduction")
        val kind=owner.getString("proposalKind")
        val resolver=owner.getString("resolver")
        val confirmation=owner.getString("confirmation")
        val operation=native.getString("operationDigest")
        val certificate=review.getString("certificate")
        val instruction=review.getString("instructionDigest")
        val request=review.getString("requestDigest")
        require(native.get("state")=="unaccepted-candidate"&&native.get("published")==false&&review.get("issued")==false&&
            native.get("namespace")==namespace&&native.get("revision")==revision&&native.get("sourceRevision")==revision&&
            owner.get("sourceRevision")==revision&&kind in NexusCreatorReview.kinds&&
            listOf(resolver,confirmation,operation,certificate,instruction,request,revision).all(p.sha::matches)&&
            review.get("resultQualified")==false&&review.get("zeroSeed")==true&&review.get("operation")==METHOD&&
            native.getJSONArray("artifacts").length()==0)
        val outputs=native.getJSONArray("outputs")
        val objects=native.getJSONArray("objects")
        require(outputs.length()==1&&objects.length()==2)
        val output=outputs.getJSONObject(0)
        val selected=output.getString("object")
        val linked=native.getString("construction")
        require(selected.isNotBlank()&&linked.isNotBlank()&&selected!=linked)
        fun scope(row:JSONObject){
            require(row.get("namespace")==namespace&&row.get("revision")==revision&&row.get("outputView")==false)
        }
        scope(output)
        var page=-1
        for(i in 0 until objects.length()){
            val row=objects.getJSONObject(i)
            val id=row.getString("object")
            scope(row)
            require(row.get("id")==id)
            when(row.getString("type")){
                PROPOSAL->{require(id==selected&&page==-1);page=i}
                CONSTRUCTION->require(id==linked)
                else->error("The reviewed Creator result contains a different object.")
            }
        }
        require(page>=0){"The declared Creator proposal is not retained."}
        return Proof(page,selected,linked,namespace,revision,operation,kind,resolver,confirmation,certificate,instruction,request)
    }

    /** Read the counterpart before returning the requested page. The receipt
     * proves the expected identities; it is not proof that both kept bytes
     * can still be reopened. Do not surface half a reviewed proposal. */
    fun <T> readReview(proof:Proof,count:Int,page:Int,readVerified:(Int)->T):T{
        require(count==2&&proof.page in 0..1&&page in 0..1)
        readVerified(1-page)
        return readVerified(page)
    }

    /** Fields needed for exact readback. Do not copy the construction tree
     * or the actual proposal tables into a second JSON representation. */
    val payloadFields=setOf("construction","admittedAsKnowledge","canonicalWrite","title","derivative",
        "source_revision","instruction","independentVerification")

    fun record(proof:Proof,page:Int,record:JSONObject){
        require(page in 0..1)
        val primary=page==proof.page
        val payload=record.getJSONObject("payload")
        require(record.get("id")==if(primary)proof.proposal else proof.construction)
        require(record.get("type")==if(primary)PROPOSAL else CONSTRUCTION)
        require(payload.get("admittedAsKnowledge")==false&&payload.get("canonicalWrite")==false&&payload.get("derivative")==proof.kind)
        if(primary)require(payload.get("construction")==proof.construction&&p.digest(payload.getString("title"))==proof.instruction){
            "The saved proposal does not match the confirmed instruction or construction."
        }else require(payload.get("source_revision")==proof.revision&&payload.get("independentVerification")=="pending"&&
            p.digest(payload.getString("instruction"))==proof.instruction){"The saved Creator construction is not this proposal's source."}
    }
}
