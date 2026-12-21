package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A Director take is more than its APNG pictures. Ordinary Results Open
 * reuses the saved timeline and its explicit playback and export controls. */
internal object NexusDirectorResultOpen{
    private const val REFERENCE="nexus.e04.selected-result"
    private const val MOVIE="nexus.e04.selected-movie"
    data class Selection(val saved:NexusIntegratedResults.Saved,val movieSha:String?){
        fun requireExact(exact:NexusAnimationResult)=requireIdentity(exact.saved,soundtrack(exact))
        internal fun requireIdentity(observed:NexusIntegratedResults.Saved,observedMovieSha:String?){
            require(saved==observed&&movieSha==observedMovieSha){
                "This saved picture or soundtrack changed. Reopen the exact result."
            }
        }
        fun identity(c:Context)=NexusResultReference.save(c,saved)+":"+(movieSha?:"")
    }
    data class Target(val pin:NexusPrivateReviewSource.Binding,val project:String,val plan:String,val selection:Selection){
        fun intent(c:Context)=Intent(c,NexusAnimationSequenceActivity::class.java)
            .setData(NexusPrivateReviewSource.uri(c,pin)).putExtra("project",project).putExtra("plan",plan)
            .putExtra(REFERENCE,NexusResultReference.save(c,selection.saved)).putExtra(MOVIE,selection.movieSha?:"")
    }
    private fun soundtrack(exact:NexusAnimationResult):String?=
        if(exact.take.cues.isEmpty())null else exact.record.getJSONObject("movie").getString("sha256")
            .also{require(NexusCorpusProtocol.sha.matches(it))}

    fun capture(pin:NexusPrivateReviewSource.Binding,key:String,exact:NexusAnimationResult):Target{
        require(plan(exact.saved,exact.record)==key&&
            exact.saved.producer==pin.sha&&exact.saved.revision==pin.revision&&exact.saved.namespace==pin.namespace)
        return Target(pin,exact.take.project,key,Selection(exact.saved,soundtrack(exact)))
    }

    /** Saved UI state is only an immutable locator. Never save a selected
     * task, approval, file URI lease, or permission to run Animation. */
    internal data class SavedAddress(val plan:String,val reference:String,val movieSha:String?){
        init{
            require(NexusCorpusProtocol.sha.matches(plan)&&reference.length in 1..8192&&
                (movieSha==null||NexusCorpusProtocol.sha.matches(movieSha)))
        }
        fun encode()=JSONObject().put("plan",plan).put("result",reference)
            .put("movie",movieSha.orEmpty()).toString()
        companion object{
            fun decode(token:String):SavedAddress{
                require(token.length in 1..16_384)
                val value=JSONObject(token)
                require(value.keys().asSequence().toSet()==setOf("plan","result","movie"))
                return SavedAddress(value.get("plan") as String,value.get("result") as String,
                    (value.get("movie") as String).takeIf{it.isNotEmpty()})
            }
        }
    }

    fun saveSigned(c:Context,target:Target):String=
        SavedAddress(target.plan,NexusResultReference.save(c,target.selection.saved),target.selection.movieSha).encode()

    /** Reads a published cut, not the current project head or a new run.
     * Its soundtrack identity is rechecked here; playback and export still
     * verify the actual associated movie and PCM before handing them out. */
    fun reopenSigned(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,token:String,
                     signal:CancellationSignal):Target{
        require(pin.profile=="E04"&&pin.kind=="integrated")
        signal.throwIfCanceled()
        val address=SavedAddress.decode(token)
        val selected=Selection(NexusResultReference.reopen(c,"E04",address.reference),address.movieSha)
        val exact=NexusIntegratedResults.sequence(c,pin,address.plan)
        require(exact.take.project==project&&exact.take.signedTask!=null)
        selected.requireExact(exact)
        NexusIntegratedResults.verify(exact.file,selected.saved,signal)
        signal.throwIfCanceled()
        return capture(pin,address.plan,exact)
    }

    /** Old authored plans opened without a result reference remain editable.
     * A result entry can never fall back to another capture for the same key. */
    fun restore(c:Context,origin:Intent,pin:NexusPrivateReviewSource.Binding,project:String,key:String):Selection?{
        if(origin.getStringExtra("plan")!=key||!origin.hasExtra(REFERENCE))return null
        val reference=checkNotNull(origin.getStringExtra(REFERENCE))
        val movie=checkNotNull(origin.getStringExtra(MOVIE)).takeIf{it.isNotEmpty()}
        val selection=Selection(NexusResultReference.reopen(c,"E04",reference),movie)
        val exact=NexusIntegratedResults.sequence(c,pin,key)
        require(exact.take.project==project)
        selection.requireExact(exact)
        return selection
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
        return capture(pin,plan,exact)
    }
}
