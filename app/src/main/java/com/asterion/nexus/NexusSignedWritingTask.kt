package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject

/** Binds the exact original selection to the current native receiver. No UI
 * text, private signer, loose JSON, or different project can supply a task. */
internal object NexusSignedWritingTask {
    private val p = NexusCorpusProtocol
    private val files = NexusKnowledgeFiles
    private fun now() = System.currentTimeMillis() / 1000L
    private fun receiver(pin: NexusPrivateReviewSource.Binding) = JSONObject().put("profile", pin.profile)
        .put("namespace", pin.namespace).put("revision", pin.revision).put("sha256", pin.sha)

    sealed interface Source {
        fun locator(c:Context):JSONObject
        class Retained(row:JSONObject):Source {
            private val exact=p.copy(row)
            override fun locator(c:Context):JSONObject {
                val pin=files.requireStudySelection(c,exact)
                return NexusSignedWritingContract.carrier(exact).put("path",files.file(c,pin).path)
            }
        }
        class Picked(private val staged:NexusSignedCarrierStage):Source {
            override fun locator(c:Context):JSONObject {
                staged.requireCurrent(c)
                return NexusSignedWritingContract.carrier(staged.descriptor()).put("path",staged.file().path)
            }
        }
    }
    class Selection internal constructor(internal val source:Source,internal val locator:JSONObject,
                                         internal val accepted:NexusSignedWritingContract.Accepted)
    private fun requireReceiver(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal){
        signal.throwIfCanceled()
        require(pin.profile=="E07"&&pin.kind=="integrated"&&NexusControlAssetWork.general(c,"E07")==pin){
            "The saved Writing edition changed. Reopen Writing before running this task."
        }
        require(NexusMeasuredProduction.current(c,pin,null)==null)
    }
    private fun read(c:Context,pin:NexusPrivateReviewSource.Binding,source:Source,project:String,
                     signal:CancellationSignal,held:NativePackage?=null):Selection{
        requireReceiver(c,pin,signal)
        val locator=source.locator(c)
        val wire=JSONObject().put("method","nexusSignedTask").put("expected",pin.revision)
            .put("project",project).put("carrier",locator)
        fun inspect(native:NativePackage):NexusSignedWritingContract.Accepted{
            val raw=JSONObject(native.request(wire.toString()))
            signal.throwIfCanceled()
            return NexusSignedWritingContract.fromNative(raw,locator,receiver(pin),project,now())
        }
        val accepted=if(held==null)NexusVisualKnowledge.read(c,pin,signal,::inspect) else inspect(held)
        requireReceiver(c,pin,signal)
        require(p.same(source.locator(c),locator)){"The exact Writing Knowledge selection changed."}
        return Selection(source,locator,accepted)
    }
    fun inspect(c:Context,pin:NexusPrivateReviewSource.Binding,source:Source,project:String,signal:CancellationSignal)=
        read(c,pin,source,project,signal)
    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,selected:Selection,
            signal:CancellationSignal,progress:(String)->Unit):NexusWritingSequence.SignedResult=
        NexusIntegratedExecutables.learningLease(c,"E07"){
            fun verify(held:NativePackage?=null){
                val fresh=read(c,pin,selected.source,project,signal,held)
                require(p.same(fresh.locator,selected.locator)&&fresh.accepted==selected.accepted){
                    "The approved Writing task changed. Choose it again."
                }
            }
            progress("Checking the selected Knowledge file…")
            verify()
            NexusWritingSequence.runSigned(c,pin,project,selected.accepted,signal,check={
                requireReceiver(c,pin,signal)
                require(p.same(selected.source.locator(c),selected.locator))
                selected.accepted.requireCurrent(now())
            },readback=::verify,progress=progress)
        }
}
