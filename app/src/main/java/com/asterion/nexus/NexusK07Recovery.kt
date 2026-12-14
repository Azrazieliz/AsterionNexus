package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File

/** The owner can stop a native writer at its current head even after
 * authorized repairs. A stopped head can neither accept another edit nor
 * give the legacy store new authority. Recovery is specific to that stop. */
internal object NexusK07Recovery {
    private val p=NexusCorpusProtocol
    internal class Approval(val statement:JSONObject,val proof:JSONObject)
    internal fun binding(status:JSONObject):JSONObject{
        val state=status.getJSONObject("nativeMigration")
        val rollback=when(state.getString("mode")){
            "recovery-read-only"->false
            "rollback-read-only"->true
            else->error("Select a signed hold or immediate rollback")
        }
        val active=if(rollback)state.getJSONObject("activation") else state
        val installed=active.getJSONObject("installedReview")
        val held=if(rollback)state.getString("activatedRevision") else state.getJSONObject("recovery").getString("frozenFromRevision")
        val receipt=if(rollback)held else state.getJSONObject("recovery").getString("receipt")
        require(state.get("legacyWritesEnabled")==false&&active.get("legacyWritesEnabled")==false&&
            (!rollback||state.get("localWritesEnabled")==false&&active.getString("mode")=="local-k07")&&
            installed.getString("schema")=="asterion.k07-verified-transfer/1"&&
            installed.getString("freezeReceipt")==active.getString("freezeReceipt"))
        val binding=JSONObject().put("namespace",status.getString("namespace")).put("revision",status.getString("revision"))
            .put("issuer",installed.getString("issuer")).put("operation",if(rollback)"reactivate" else "resume-native")
            .put("retainedRevision",held).put("recoveryReceipt",receipt)
            .put("reviewDigest",installed.getString("reviewDigest")).put("freezeReceipt",installed.getString("freezeReceipt"))
        for(field in listOf("revision","retainedRevision","recoveryReceipt","reviewDigest","freezeReceipt"))
            require(p.sha.matches(binding.getString(field)))
        return binding
    }
    /** Native verification, not this structural cross-check, authenticates the envelope. */
    internal fun verifyProof(g:NexusNativeMigration.Grant,status:JSONObject,proof:JSONObject){
        val binding=binding(status)
        require(proof.getString("schema")=="asterion.k07-recovery-preflight/1"&&
            proof.getString("namespace")==g.namespace&&proof.getString("issuer")==g.reviewAuthority&&
            proof.get("recoveryAuthorized")==false&&proof.get("authorityTransferred")==false&&
            p.sha.matches(proof.getString("reconciliationReceipt")))
        for(field in listOf("namespace","issuer","revision","operation","retainedRevision","recoveryReceipt","freezeReceipt"))
            require(proof.get(field)==binding.get(field)){"The recovery proof does not match this exact signed hold"}
    }
    fun inspect(c:Context,file:File,g:NexusNativeMigration.Grant,key:Uri,s:CancellationSignal,
                revision:String,uri:Uri):Approval{
        NexusPhoneBudget.ready(c,s)
        val statement=JSONObject(NexusNativeMigration.readText(c,uri,s))
        val proof=NexusNativeMigration.checkRecovery(c,file,g,key,s,revision,statement)
        return Approval(statement,proof)
    }
}
