package com.asterion.nexus

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A Director take is more than its APNG pictures. Ordinary Results Open
 * reuses the saved timeline and its explicit playback and export controls. */
internal object NexusDirectorResultOpen{
    data class Target(val pin:NexusPrivateReviewSource.Binding,val project:String,val plan:String){
        fun intent(c:Context)=Intent(c,NexusAnimationSequenceActivity::class.java)
            .setData(NexusPrivateReviewSource.uri(c,pin)).putExtra("project",project).putExtra("plan",plan)
    }

    private fun candidate(saved:NexusIntegratedResults.Saved)=saved.profile=="E04"&&saved.mime=="image/apng"

    // A standalone APNG remains an image. A purported Director record that
    // names another take must not quietly open in either viewer.
    internal fun plan(saved:NexusIntegratedResults.Saved,record:JSONObject):String?{
        if(!candidate(saved)||record.optString("schema")!=NexusAnimationTakes.SCHEMA)return null
        val plan=record.getString("plan")
        val producer=saved.producer
        require(NexusCorpusProtocol.sha.matches(plan)&&saved.file=="output-0.apng"&&
            UUID.nameUUIDFromBytes(NexusCorpusProtocol.utf8("E04/$producer/$plan")).toString()==saved.id&&
            record.getString("executable")==producer&&record.getString("revision")==saved.revision&&
            record.getString("project")==saved.project.orEmpty()&&
            (!record.has("encodedApngSha256")||record.getString("encodedApngSha256")==saved.sha)){
            "This is not the selected retained Animation take."
        }
        return plan
    }

    /** Source came from resolve() of this exact Results row on the IO worker.
     * Recheck the Director's published witness, without decoding a poster. */
    fun resolve(c:Context,saved:NexusIntegratedResults.Saved,source:File):Target?{
        if(!candidate(saved))return null
        val receipt=File(source.parentFile,"receipt.json")
        require(receipt.canonicalFile==receipt&&receipt.isFile&&receipt.length() in 1..8L*1024*1024)
        val native=JSONObject(receipt.readText()).optJSONObject("nativeResult")?:return null
        val plan=plan(saved,native)?:return null
        val pin=NexusIntegratedExecutables.retainedBinding(c,"E04",saved.producer)
        require(pin.namespace==saved.namespace&&pin.revision==saved.revision)
        val exact=NexusIntegratedResults.sequence(c,pin,plan)
        require(exact.saved==saved&&exact.file==source)
        return Target(pin,exact.take.project,plan)
    }
}
