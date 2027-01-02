package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException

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
    /** New bootstrap editions own the acquired transcript decoder directly.
     * Only the compatible 48 kHz mono observation topology is selected here;
     * an older edition remains usable through its original resource route. */
    internal fun suitableWindow(contract:JSONObject):Boolean{
        val inputs=contract.optJSONObject("inputs")?:return false
        val out=contract.optJSONObject("outputs")?.optJSONObject("candidates")?:return false
        return inputs.has("validFrames")&&inputs.optJSONObject("media")?.optJSONArray("shape")?.toString()=="[1,1,48000]"&&
            out.optString("semantic_id")=="asterion:speech/acoustically-observed-window-hypotheses"
    }
    fun retainedWindow(c:Context,signal:CancellationSignal):Observer?{
        val pin=try{NexusControlAssetWork.general(c,"E06")}catch(e:OperationCanceledException){throw e}catch(_:Exception){return null}
        return try{
            NexusVisualKnowledge.read(c,pin,signal){native->
                val kept=NexusIntegratedExecutables.retained(c,pin);require(!kept.candidate)
                fun q(op:String)=JSONObject().put("method","nativeQuery").put("operation",op).put("namespace",pin.namespace).put("revision",pin.revision)
                val manifest=JSONObject(native.request(q("manifestMetadata").put("manifestChunk",kept.manifest).toString()))
                require(manifest.getBoolean("complete")&&manifest.getString("namespace")==pin.namespace&&manifest.getString("revision")==pin.revision&&
                    manifest.getString("manifestChunk")==kept.manifest&&manifest.getString("profile")=="E06")
                val op="observe/blind-voice-window"
                val exported=manifest.getJSONObject("exports").optJSONObject(op)?:return@read null
                val id=exported.getString("object")
                val answer=JSONObject(native.request(q("get").put("kind","mechanisms").put("id",id).put("limit",1).toString()))
                require(answer.getBoolean("complete"));val rows=answer.getJSONArray("records");require(rows.length()==1)
                val row=rows.getJSONObject(0);require(row.getString("id")==id)
                if(suitableWindow(row.getJSONObject("payload").getJSONObject("contract")))Observer(pin,op)else null
            }
        }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}catch(_:LinkageError){null}
    }
    internal fun observedWindow(answer:JSONObject,frames:Int):JSONObject{
        require(frames in 1..48000&&answer.getInt("sampleRate")==48000&&answer.getInt("validFrames")==frames&&
            !answer.getBoolean("claimsIndependentAcceptance"))
        val proposals=answer.getJSONArray("candidates")
        require(proposals.length()<=4)
        val valid=mutableListOf<JSONObject>()
        for(i in 0 until proposals.length()){
            val candidate=proposals.getJSONObject(i).optJSONObject("value")?:continue
            val accepted=runCatching{
                val text=candidate.getString("text");require(text.isNotBlank()&&candidate.getString("language").isNotBlank())
                require(candidate.getDouble("uncertainty") in 0.0..1.0)
                val length=text.codePointCount(0,text.length);val support=BooleanArray(length)
                val events=candidate.getJSONArray("events");require(events.length()>0)
                var last=0L
                for(j in 0 until events.length()){
                    val row=events.getJSONObject(j)
                    val from=p.integer(row,"startSample",last,frames.toLong()-1);val to=p.integer(row,"endSample",from+1,frames.toLong())
                    val first=p.integer(row,"startCharacter",0,length.toLong()).toInt();val end=p.integer(row,"endCharacter",first.toLong(),length.toLong()).toInt()
                    require(row.getDouble("uncertainty") in 0.0..1.0&&to>from)
                    when(row.getString("kind")){
                        "speech","singing"->{require(first<end);for(k in first until end)support[k]=true}
                        "music","noise","silence","unknown"->require(first==end)
                        else->error("Unknown observed acoustic event")
                    }
                    last=from
                }
                var at=0;var ordinal=0
                while(at<text.length){val code=text.codePointAt(at);require(Character.isWhitespace(code)||support[ordinal]);ordinal++;at+=Character.charCount(code)}
                p.copy(candidate)
            }.getOrNull()
            if(accepted!=null&&valid.none{p.same(it,accepted)})valid.add(accepted)
        }
        val complete=answer.getBoolean("complete")
        return JSONObject().put("state",if(complete&&valid.size==1)"unambiguous-fit-hypothesis" else if(valid.size>1)"ambiguous" else "unresolved")
            .put("alternatives",org.json.JSONArray(valid)).put("completeFrontier",complete).put("independentTruth",false)
    }
    fun observeWindow(c:Context,observer:Observer?,projection:JSONObject,start:Long,frames:Int,
                      read:(Long)->Float,signal:CancellationSignal,current:()->Unit):State{
        if(observer==null)return State.NO_OBSERVER
        require(start>=0&&frames in 1..48000&&start+frames<=projection.getLong("observedFrames")&&projection.getInt("observedRate")==48000)
        val pin=observer.pin
        val identity=JSONObject().put("schema","nexus.voice-window-observation/1").put("source",p.copy(projection))
            .put("startFrame",start).put("endFrame",start+frames).put("producer",pin.sha).put("revision",pin.revision)
        val key=p.digest(identity);val dest=File(root(c),"$key.json");require(dest.canonicalFile==dest)
        val journal=AtomicFile(dest)
        if(dest.exists()||File(dest.path+".bak").exists()){
            val saved=journal.openRead().use{stream->require(stream.channel.size() in 1..8L*1024*1024);JSONObject(stream.readBytes().toString(Charsets.UTF_8))}
            require(p.same(saved.getJSONObject("identity"),identity)&&saved.getString("digest")==p.digest(saved.getJSONObject("observation")))
            current();return State.RETAINED
        }
        return try{
            current()
            val values=org.json.JSONArray()
            for(i in 0 until 48000){
                if(i%1024==0)signal.throwIfCanceled()
                // Explicit internal conditioning padding is masked by the
                // actual observed frame count; no padding becomes evidence.
                val v=if(i<frames)read(start+i)else 0f
                require(v.isFinite()&&v in -1f..1f);values.put(v)
            }
            val media=JSONObject().put("shape",org.json.JSONArray(listOf(1,1,48000))).put("values",values)
            val obs=NexusVisualKnowledge.read(c,pin,signal){native->
                val reply=JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",observer.operation)
                    .put("revision",pin.revision).put("inputs",JSONObject().put("media",media).put("validFrames",frames)).toString()))
                require(reply.getString("namespace")==pin.namespace&&reply.getString("revision")==pin.revision)
                observedWindow(reply.getJSONObject("result"),frames)
            }
            current()
            val row=JSONObject().put("identity",identity).put("observation",obs).put("digest",p.digest(obs)).put("status","fit-side-hypothesis")
            val wire=p.utf8(row.toString());require(wire.size<=8*1024*1024)
            val out=journal.startWrite();try{out.write(wire);out.fd.sync();current();journal.finishWrite(out)}catch(e:Exception){journal.failWrite(out);throw e}
            State.OBSERVED
        }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();State.UNAVAILABLE}catch(_:LinkageError){State.UNAVAILABLE}
    }
    /** Advance an exact source/revision-local continuation only after each
     * actual observation is committed. A failed/unavailable window remains
     * eligible next time; a saved window followed by process death is reused
     * rather than inferred again. Each visit follows the real lesson's work
     * population, not a fixed lifetime cap. The window receipts remain the
     * evidence; the cursor never promotes their content to transcript truth.
     */
    fun advanceWindowCoverage(c:Context,observer:Observer?,projection:JSONObject,lessonVisits:Int,
                              read:(Long)->Float,signal:CancellationSignal,current:()->Unit):NexusVoiceWindowCoverage.Cursor?{
        if(observer==null)return null
        require(lessonVisits>0&&projection.getInt("observedRate")==48000)
        val total=projection.getLong("observedFrames");require(total>0)
        val pin=observer.pin
        val identity=JSONObject().put("schema",NexusVoiceWindowCoverage.POLICY).put("source",p.copy(projection))
            .put("producer",pin.sha).put("revision",pin.revision).put("operation",observer.operation)
        val key=p.digest(identity);val dest=File(root(c),"coverage-$key.json");val guard=File(root(c),"coverage-$key.lock")
        require(dest.canonicalFile==dest&&guard.canonicalFile==guard)
        val journal=AtomicFile(dest)
        // A per-source OS lock avoids duplicate work without serialising
        // independent sources. A concurrent holder is not a failure.
        RandomAccessFile(guard,"rw").use{file->
            val lock=try{file.channel.tryLock()}catch(_:OverlappingFileLockException){null}?:return null
            lock.use{
                signal.throwIfCanceled();current()
                val cursor=if(dest.exists()||File(dest.path+".bak").exists()){
                    val saved=journal.openRead().use{stream->require(stream.channel.size() in 1..8L*1024*1024);JSONObject(stream.readBytes().toString(Charsets.UTF_8))}
                    val body=saved.getJSONObject("coverage");require(p.same(saved.getJSONObject("identity"),identity)&&saved.getString("digest")==p.digest(body))
                    NexusVoiceWindowCoverage.reopen(body,total)
                }else NexusVoiceWindowCoverage.Cursor(total)
                return NexusVoiceWindowCoverage.advance(cursor,lessonVisits,{signal.throwIfCanceled();current()},observe={span->
                    val result=observeWindow(c,observer,projection,span.start,span.frames,read,signal,current)
                    result==State.OBSERVED||result==State.RETAINED
                },checkpoint={next->
                    val body=next.body()
                    val wire=p.utf8(JSONObject().put("identity",identity).put("coverage",body).put("digest",p.digest(body)).toString())
                    val out=journal.startWrite();try{out.write(wire);out.fd.sync();current();journal.finishWrite(out)}catch(e:Exception){journal.failWrite(out);throw e}
                })
            }
        }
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
        // An independently source-fitted phonetic law is optional. It may
        // corroborate actual CTC regions, never manufacture a transcript,
        // speaker identity or independent acceptance. The exact region
        // roster must agree with the blind CTC observation being retained.
        received.optJSONObject("phones")?.optJSONObject("acousticEvidence")?.let{acoustic->
            val phones=received.getJSONObject("phones")
            require(acoustic.getString("policy")=="asterion.voice-acoustic-phone-observer/1"&&p.sha.matches(acoustic.getString("modelDigest"))&&
                !acoustic.getBoolean("usesLiteralText")&&!acoustic.getBoolean("claimsIdentity")&&!acoustic.getBoolean("claimsCanonicalPronunciation")&&
                !acoustic.getBoolean("claimsIntelligibility")&&acoustic.getInt("sampleRate")==source.getInt("observationSampleRate")&&
                acoustic.getLong("samples")==source.getLong("observedSamples"))
            acoustic.getBoolean("sourceIndependent")
            val original=phones.getJSONArray("units");val verified=acoustic.getJSONArray("units")
            require(original.length()==verified.length())
            var end=0L
            for(i in 0 until verified.length()){
                val a=original.getJSONObject(i);val z=verified.getJSONObject(i)
                val start=z.getLong("startSample");val last=z.getLong("endSample")
                require(start>=end&&last>start&&last<=source.getLong("observedSamples")&&start==a.getLong("startSample")&&last==a.getLong("endSample"))
                val accepted=z.getBoolean("accepted")
                require(if(accepted)!z.isNull("phone")&&z.getLong("phone")>0&&!z.isNull("margin") else z.isNull("phone"))
                if(!z.isNull("margin"))require(z.getDouble("margin").isFinite()&&z.getDouble("margin")>=0.0)
                end=last
            }
        }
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
