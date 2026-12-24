package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Use an actual signed native blind Voice recognizer, when a retained
 * general edition contains one. These are fit-side observations, not
 * independent transcript truth, performer consent or voice identity. */
internal object NexusVoiceObservations {
    private val p=NexusCorpusProtocol
    data class Observer(val pin:NexusPrivateReviewSource.Binding,val operation:String)
    internal fun suitable(contract:JSONObject):Boolean{
        val inputs=contract.optJSONObject("inputs")?:return false
        val output=contract.optJSONObject("outputs")?.optJSONObject("transcript")?:return false
        return inputs.has("audioResource")&&inputs.has("audioSha256")&&
            output.optString("semantic_id")=="asterion:speech/acoustically-observed-transcript"
    }
    fun retained(c:Context,signal:CancellationSignal):Observer?{
        val pin=try{NexusControlAssetWork.general(c,"E06")}catch(e:OperationCanceledException){throw e}catch(_:Exception){return null}
        return try{NexusVisualKnowledge.read(c,pin,signal){native->
            val kept=NexusIntegratedExecutables.retained(c,pin);require(!kept.candidate)
            fun q(op:String)=JSONObject().put("method","nativeQuery").put("operation",op).put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(q("manifestMetadata").put("manifestChunk",kept.manifest).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("namespace")==pin.namespace&&manifest.getString("revision")==pin.revision&&
                manifest.getString("manifestChunk")==kept.manifest&&manifest.getString("profile")=="E06")
            val exports=manifest.getJSONObject("exports")
            val operations=exports.keys().asSequence().filter{it.startsWith("observe/blind-voice-transcription/")}.filter{name->
                signal.throwIfCanceled();val id=exports.getJSONObject(name).getString("object")
                val answer=JSONObject(native.request(q("get").put("kind","mechanisms").put("id",id).put("limit",1).toString()))
                require(answer.getBoolean("complete"));val rows=answer.getJSONArray("records");require(rows.length()==1)
                val row=rows.getJSONObject(0);require(row.getString("id")==id)
                suitable(row.getJSONObject("payload").getJSONObject("contract"))
            }.toList()
            operations.singleOrNull()?.let{Observer(pin,it)}
        }}catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}catch(_:LinkageError){null}
    }
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-observations").also{
        require(it.canonicalFile==it.absoluteFile&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    internal fun observation(received:JSONObject,namespace:String,revision:String,sha:String):JSONObject{
        require(!received.getBoolean("claimsIndependentAcceptance")&&received.getBoolean("requiresSeparatedEvaluator"))
        require(received.getJSONObject("recognizer").getString("namespace")==namespace&&received.getJSONObject("recognizer").getString("revision")==revision)
        val source=received.getJSONObject("source")
        require(source.getString("sha256")==sha&&source.getLong("observedSamples")>0&&source.getInt("originalSampleRate")>0&&source.getInt("observationSampleRate")>0)
        require(received.getString("state") in setOf("unambiguous-observation","unresolved","ambiguous","incomplete-frontier"))
        require((received.getString("state")=="unambiguous-observation")==!received.isNull("transcript"))
        // Never keep a transient native lease or working resource locator.
        val copy=p.copy(received);copy.getJSONObject("source").remove("resource")
        return copy
    }
    enum class State{OBSERVED,RETAINED,NO_OBSERVER,UNAVAILABLE}
    fun observe(c:Context,observer:Observer?,file:File,sha:String,bytes:Long,mime:String,signal:CancellationSignal,current:()->Unit):State{
        if(observer==null)return State.NO_OBSERVER
        val pin=observer.pin;current()
        require(file.isFile&&NexusOriginalStore.matches(file,bytes,sha){signal.throwIfCanceled()})
        val identity=JSONObject().put("schema","nexus.voice-observation/1").put("originalSha256",sha).put("originalBytes",bytes)
            .put("producer",pin.sha).put("revision",pin.revision).put("operation",observer.operation)
        val key=p.digest(identity);val dest=File(root(c),"$key.json");require(dest.canonicalFile==dest)
        val journal=AtomicFile(dest)
        if(dest.exists()||File(dest.path+".bak").exists()){
            val receipt=journal.openRead().use{stream->require(stream.channel.size() in 1..8L*1024*1024);JSONObject(stream.readBytes().toString(Charsets.UTF_8))}
            require(p.same(receipt.getJSONObject("identity"),identity)&&receipt.getString("digest")==p.digest(receipt.getJSONObject("observation")))
            current();return State.RETAINED
        }
        return try{
            val observed=NexusVisualKnowledge.read(c,pin,signal){native->
                val admission=NexusIntegratedExecutables.retained(c,pin).admission
                val maximum=minOf(admission.maximumScratchStorageBytes,NexusPhoneBudget.spendable(c.cacheDir))
                if(bytes>maximum)return@read null
                val imported=JSONObject(native.request(JSONObject().put("method","nativeImport").put("path",file.path).put("mime",mime)
                    .put("filename","original-vocal-observation").put("purpose","owner selected fit-side vocal observation")
                    .put("maximumBytes",maximum).put("expectedBytes",bytes).put("expectedSha256",sha).toString()))
                require(imported.getString("state")=="observed_input"&&imported.getString("sha256")==sha&&imported.getLong("size")==bytes)
                try{
                    val handle=JSONObject().apply{for(field in listOf("namespace","revision","object","lease","lease_epoch","generation","selector"))put(field,imported.get(field))}
                    val reply=JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",observer.operation)
                        .put("revision",pin.revision).put("inputs",JSONObject().put("audioResource",handle).put("audioSha256",sha)).toString()))
                    require(reply.getString("namespace")==pin.namespace&&reply.getString("revision")==pin.revision)
                    observation(reply.getJSONObject("result"),pin.namespace,pin.revision,sha)
                }finally{
                    val released=JSONObject(native.request(JSONObject().put("method","nativeReleaseInput")
                        .put("namespace",imported.getString("namespace")).put("revision",imported.getString("revision")).toString()))
                    require(released.getBoolean("released")&&!released.getBoolean("originalLibraryBytesDeleted"))
                }
            }?:return State.UNAVAILABLE
            current();require(NexusOriginalStore.matches(file,bytes,sha){signal.throwIfCanceled()})
            val row=JSONObject().put("identity",identity).put("observation",observed).put("digest",p.digest(observed))
                .put("status","fit-side-hypothesis").put("independentTruth",false)
            val wire=p.utf8(row.toString());require(wire.size<=8*1024*1024)
            val out=journal.startWrite();try{out.write(wire);out.fd.sync();current();journal.finishWrite(out)}catch(e:Exception){journal.failWrite(out);throw e}
            State.OBSERVED
        }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();State.UNAVAILABLE}catch(_:LinkageError){State.UNAVAILABLE}
    }
    fun count(c:Context):Int=root(c).listFiles()?.count{it.name.matches(Regex("[0-9a-f]{64}[.]json"))}?:0
}
