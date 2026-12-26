package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Reopen the ordinary retained output on a separate, read-only K04 native
 * measurement session. Only an explicitly signed field's separately held
 * evaluator source may provide control evidence; neither output metadata
 * nor the producer's self-evaluation can substitute for either original. */
internal object NexusProductionKnowledgeWitness {
    private const val SCHEMA="asterion.k04-production-raster-witness/1"
    private const val METRIC="cell-luma-gradient-energy"
    private const val UNIT="normalized-luma-code-gradient-energy"
    private val p=NexusCorpusProtocol

    /** Null means no applicable enrolled witness law. An empty array means
     * an enrolled law has no available independent evidence in this receipt;
     * callers must not mark that law's measurement as completed. */
    fun collect(c:Context,row:JSONObject,descriptor:JSONObject,receipt:JSONObject,sha:String,
                signal:CancellationSignal):JSONArray? {
        val pin=NexusKnowledgeFiles.binding(row)
        val producer=receipt.getString("profile")
        if(pin.profile!="K04"||producer !in setOf("E01","E02"))return null
        require(p.sha.matches(sha)&&descriptor.getString("namespace")==pin.namespace&&descriptor.getString("revision")==pin.revision)
        val fields=descriptor.optJSONObject("fields")?:return null
        val enrolled=fields.keys().asSequence().mapNotNull{field->
            val rule=fields.getJSONObject(field).optJSONObject("measurementLearning")?:return@mapNotNull null
            val policy=rule.optJSONObject("productionWitness")?:return@mapNotNull null
            if(rule.optString("kind")!="style-contour"||rule.optString("units")!=UNIT||
                policy.optString("schema")!=SCHEMA||policy.optString("metric")!=METRIC||
                policy.optString("controlRole")!="independent-held-out")return@mapNotNull null
            val control=policy.getString("controlSha256")
            val roots=policy.getJSONArray("teachingRoots").let{a->(0 until a.length()).map{a.getString(it)}.toSet()}
            require(p.sha.matches(control)&&roots.isNotEmpty()&&roots.all(p.sha::matches)&&control !in roots)
            require(policy.getDouble("maximumAbsoluteDifference") in 0.0..2.0)
            Triple(field,control,roots)
        }.toList()
        if(enrolled.isEmpty())return null

        val id=receipt.getString("id")
        require(p.uuid.matches(id))
        val files=receipt.getJSONArray("files")
        val outputs=(0 until files.length()).map{files.getJSONObject(it)}.filter{it.getString("mime")=="image/png"}
        if(outputs.isEmpty())return JSONArray()
        val witnesses=JSONArray()
        // The isolated review directory separates held control bytes and
        // generated witness projections from ordinary teaching intake.
        val controls=enrolled.map{it.second}.distinct().mapNotNull{control->
            try{control to NexusRasterSurvey.original(c,control,signal,review=true)}
            catch(e:Exception){signal.throwIfCanceled();null}
        }.toMap()
        if(controls.isEmpty())return witnesses
        NexusPhoneBudget.exclusive(c,signal){
            NexusVisualKnowledge.read(c,pin,signal){native->
                val observedControls=hashMapOf<String,JSONObject>()
                for(meta in outputs){
                    signal.throwIfCanceled()
                    val digest=meta.getString("sha256")
                    val applicable=enrolled.filter{(_,control,teaching)->control in controls&&digest!=control&&digest !in teaching}
                    if(applicable.isEmpty())continue
                    val locator=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
                        .appendPath(producer).appendPath(id).appendPath(meta.getString("file")).build()
                    val (saved,file)=NexusIntegratedResults.resolve(c,locator)
                    require(saved.sha==digest&&saved.bytes==meta.getLong("bytes")&&saved.namespace==receipt.getString("namespace")&&
                        saved.revision==receipt.getString("revision")&&saved.producer==receipt.getString("executableSha256"))
                    // Reuse a verified immutable local inode where possible;
                    // a separate protected source copy is the real fallback.
                    NexusIntegratedResults.verify(file,saved,signal)
                    val output=try{NexusRasterSurvey.original(c,digest,signal,review=true)}
                    catch(e:Exception){
                        signal.throwIfCanceled()
                        (if(saved.project!=null)NexusRasterSurvey.reuseResult(c,saved,signal,review=true){}else null)
                            ?:NexusRasterSurvey.capture(c,locator,signal,limit=saved.bytes,review=true,expectedOriginalSha=digest)
                    }
                    val survey=NexusRasterSurvey.collect(c,output,native,pin.revision,signal,landmarks=false,review=true){}
                    require(survey.getString("sha256")==digest)
                    for((field,control) in applicable){
                        signal.throwIfCanceled()
                        val reference=observedControls.getOrPut(control){
                            NexusRasterSurvey.collect(c,checkNotNull(controls[control]),native,pin.revision,signal,
                                landmarks=false,review=true){}
                        }
                        if(survey.getLong("width")!=reference.getLong("width")||survey.getLong("height")!=reference.getLong("height"))continue
                        witnesses.put(JSONObject().put("schema",SCHEMA).put("field",field).put("receiptSha256",sha)
                            .put("output",survey).put("control",reference))
                    }
                }
            }
        }
        // Keep the source identity and enrollment unchanged across the
        // potentially long observation, before the signed writer opens.
        signal.throwIfCanceled()
        require(NexusKnowledgeFiles.current(c,pin.namespace)?.let(NexusKnowledgeFiles::binding)==pin)
        return witnesses
    }
}
