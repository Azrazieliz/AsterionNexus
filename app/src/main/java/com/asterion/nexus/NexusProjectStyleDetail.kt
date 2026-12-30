package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import java.io.File
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject

/** The existing signed K04 remains the style identity and grammar authority.
 * This only attaches an independently fitted, measured detail representation
 * to its exact revision. No prior style file is overwritten. */
internal object NexusProjectStyleDetail {
    private val p=NexusCorpusProtocol
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-subordinate-style-detail-v1",Context.MODE_PRIVATE)
    private fun pin(row:JSONObject)=JSONObject().also{value->
        for(k in listOf("profile","namespace","revision","sha256","manifestChunk"))value.put(k,row.get(k))
    }
    private fun instruction(proof:JSONObject)="Source-bound measured style detail "+p.digest(proof)
    private fun signedFit(c:Context,row:JSONObject,proof:JSONObject,signal:CancellationSignal):JSONObject?{
        val exact=NexusKnowledgeFiles.requireStudySelection(c,row)
        return NexusVisualKnowledge.read(c,exact,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",exact.namespace).put("revision",exact.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K04")
            val id=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            fun value(pointer:String):Any?{
                val reply=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("pointer","/payload/data/visualStudy/"+pointer).put("limit",1).toString()))
                val records=reply.getJSONArray("records");require(reply.getBoolean("complete")&&records.length()==1&&records.getJSONObject(0).getString("id")==id)
                val entry=records.getJSONObject(0);return if(entry.getBoolean("present"))entry.get("value")else null
            }
            if(value("instruction")!=instruction(proof))return@read null
            val roots=NexusSubordinateStyleLaw.roots(proof)
            if(roots.indices.any{value("surveys/$it/sha256")!=roots[it].getString("originalSha256")}||value("surveys/${roots.size}/sha256")!=null)return@read null
            val survey=value("evaluation/survey") as? JSONObject?:return@read null
            NexusSubordinateStyleLaw.fit(JSONObject().put("survey",survey),proof)
        }
    }
    fun runSlice(c:Context,signal:CancellationSignal):Boolean{
        val state=prefs(c);val now=System.currentTimeMillis()
        if(state.getLong("next",0)>now)return false
        // A signed authored Style is the authority for a subordinate
        // operational detail law; generated outputs alone never nominate
        // one. Traverse existing K04 receipts through durable keyset pages
        // rather than rebuilding the entire Knowledge inventory every turn.
        fun eligible(candidate:JSONObject)=candidate.optString("profile")=="K04"&&!candidate.optBoolean("visual")&&
            NexusArtworkKnowledge.typedConstruction(candidate)&&
            NexusKnowledgeFiles.current(c,NexusSubordinateStyleLaw.namespace(pin(candidate)))==null
        val active=state.getString("activeNamespace",null)?.let{NexusKnowledgeFiles.current(c,it)}?.takeIf{candidate->
            candidate.optString("sha256")==state.getString("activeSha",null)&&eligible(candidate)
        }
        // A process interrupted after selection resumes that exact authored
        // authority first. A changed or already-issued parent cannot rebind.
        val chosen:JSONObject
        val scanProgress:Boolean
        if(active!=null){
            chosen=active
            scanProgress=true
        }else{
            val filter=NexusResultIndex.Filter(profile="K04",knowledgeOnly=true)
            val cursor=state.getString("resultCursor",null)?.let{NexusResultIndex.Cursor.decode(filter.scope(),it)}
            val page=NexusResultIndex.page(c,filter,cursor,16)
            var row:JSONObject?=null
            var position=-1
            for((i,item) in page.items.withIndex()){
                signal.throwIfCanceled()
                val candidate=NexusKnowledgeFiles.current(c,item.ref.id)?:continue
                if(candidate.optString("sha256")!=item.ref.sha||!eligible(candidate)||
                    state.getLong("due/"+candidate.getString("sha256"),0)>now)continue
                row=candidate;position=i;break
            }
            val ceiling=page.next?.ceiling?:cursor?.ceiling
            val after=if(position>=0&&ceiling!=null){
                val ref=page.items[position].ref
                NexusResultIndex.Cursor(ceiling,ref.created,ref.key)
            }else page.next
            scanProgress=page.next!=null||(position>=0&&position<page.items.lastIndex)
            val editor=state.edit().remove("activeNamespace").remove("activeSha")
            if(after==null)editor.remove("resultCursor")else editor.putString("resultCursor",after.encode(filter.scope()))
            if(row==null){
                editor.putLong("next",if(page.next!=null)0L else now+15*60*1000L)
                check(editor.commit())
                return page.next!=null
            }
            chosen=checkNotNull(row)
            val key=chosen.getString("sha256")
            check(editor.putLong("next",0L).putLong("due/"+key,now+30*60*1000L)
                .putString("activeNamespace",chosen.getString("namespace")).putString("activeSha",key).commit())
        }
        var interrupted=false
        try{
            val authority=NexusArtworkKnowledge.styleStudyAuthority(c,chosen,signal)?:return scanProgress
            val exact=authority.getJSONObject("authority")
            val fit=authority.getJSONArray("fitOriginals")
            val held=NexusResultIndex.exactRaster(c,authority.getString("withheldOriginal"))?:return scanProgress
            val heldProof=NexusOriginalInitiative.finishedStyleSource(c,held,signal)?:return scanProgress
            val knownIds=mutableSetOf(heldProof.getString("subjectIdentity"))
            val knownNamespaces=mutableSetOf(heldProof.getString("subjectNamespace"))
            val inputs=ArrayList<Pair<NexusIntegratedResults.Saved,JSONObject>>()
            for(i in 0 until fit.length()){
                signal.throwIfCanceled()
                val saved=NexusResultIndex.exactRaster(c,fit.getString(i))?:continue
                val source=try{NexusOriginalInitiative.finishedStyleSource(c,saved,signal)}
                    catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();null}
                    ?:continue
                val identity=source.getString("subjectIdentity");val ns=source.getString("subjectNamespace")
                if(identity in knownIds||ns in knownNamespaces)continue
                knownIds.add(identity);knownNamespaces.add(ns);inputs.add(saved to source)
            }
            if(inputs.size<2)return scanProgress
            inputs.add(held to heldProof)
            val saved=inputs.map{it.first};val sources=inputs.map{it.second};val roots=sources.map{it.getString("originalSha256")}
            val proof=NexusSubordinateStyleLaw.proof(exact,sources.dropLast(1),heldProof)
            val namespace=NexusSubordinateStyleLaw.namespace(exact)
            val provenance=JSONObject().put("schema","nexus.observed-knowledge-study/1").put("profile","K04")
                .put("namespace",namespace).put("group",p.digest(proof)).put("qualityAccepted",false)
                .put("observations",JSONArray(sources)).put("subordinateStyle",proof)
            val producer=NexusApprovedCreateEdition.open(c,"E09",null,signal)
            fun current(){
                signal.throwIfCanceled()
                require(NexusKnowledgeFiles.current(c,chosen.getString("namespace"))?.let(::pin)?.let{p.same(it,exact)}==true)
                for(i in saved.indices){
                    val item=saved[i]
                    require(NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,item)).first==item)
                    val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,item.id))
                    require(p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))==sources[i].getString("receiptSha256"))
                }
            }
            current()
            val retained=NexusIntegratedExecutables.learningLease(c,"E09"){
                NexusPhoneBudget.exclusive(c,signal){
                    NexusVisualKnowledge.create(c,"K04",instruction(proof),
                        saved.map{NexusIntegratedResults.uri(c,it)},null,emptyList(),signal,0,"",emptyList(),emptyList(),producer,
                        chosen.optString("project").takeIf{it.isNotBlank()},beforeCommit=::current,autonomousStudy=provenance,exactOriginals=roots){}
                }
            }
            require(retained.getString("namespace")==namespace&&retained.optBoolean("subordinateStyleStudy")&&retained.optBoolean("visual")&&
                retained.getJSONObject("autonomousStudy").has("subordinateStyleFit")&&
                signedFit(c,retained,proof,signal)?.let{p.same(it,retained.getJSONObject("autonomousStudy").getJSONObject("subordinateStyleFit"))}==true)
            return true
        }catch(cancel:OperationCanceledException){interrupted=true;throw cancel}
        catch(_:Exception){signal.throwIfCanceled();return scanProgress}
        finally{
            if(!interrupted&&!signal.isCanceled&&!Thread.currentThread().isInterrupted)
                state.edit().remove("activeNamespace").remove("activeSha").commit()
        }
    }
    /** Asynchronous ordinary Knowledge observation performs independent
     * full-original native readback, not a producer score or a new training
     * example. Keep the final treatment evidence separately from grammar. */
    fun measureUse(c:Context,ref:NexusKnowledgeObservationQueue.Ref,receipt:JSONObject,receiptSha:String,signal:CancellationSignal){
        val native=receipt.optJSONObject("nativeResult")?:return
        val used=native.optJSONObject("artworkSubordinateStyleApplied")?:return
        val authority=used.getJSONObject("authority")
        if(ref.profile!="K04"||authority.optString("namespace")!=ref.namespace||authority.optString("revision")!=ref.revision||authority.optString("sha256")!=ref.sha)return
        val subordinate=used.getJSONObject("subordinate")
        val row=NexusKnowledgeFiles.resolve(c,subordinate.getString("namespace"),subordinate.getString("sha256"))
        if(!row.optBoolean("subordinateStyleStudy")||!p.same(pin(row),subordinate))return
        val study=row.getJSONObject("autonomousStudy");val proof=study.getJSONObject("subordinateStyle")
        if(!p.same(authority,proof.getJSONObject("authority")))return
        val measured=NexusSubordinateStyleLaw.applied(native,proof,subordinate)?:return
        val final=native.getJSONObject("artworkFullRaster").getString("rgbaSha256")
        if(!p.same(measured.put("finalRgbaSha256",final),used))return
        val files=receipt.getJSONArray("files");val meta=(0 until files.length()).map(files::getJSONObject).singleOrNull{it.optString("mime")=="image/png"}?:return
        val output=meta.getString("sha256");if(NexusSubordinateStyleLaw.roots(proof).any{it.getString("originalSha256")==output})return
        val home=File(c.noBackupFilesDir.canonicalFile,"nexus-subordinate-style-use").also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))}
        val file=File(home,"${ref.sha}-$output.signed").also{require(it.canonicalFile==it)}
        val target=AtomicFile(file)
        NexusPhoneReview.load(target)?.let{if(it.optString("receiptSha256")==receiptSha)return}
        val uri=android.net.Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath(receipt.getString("profile")).appendPath(receipt.getString("id")).appendPath(meta.getString("file")).build()
        val (saved,actual)=NexusIntegratedResults.resolve(c,uri)
        require(saved.sha==output&&saved.bytes==meta.getLong("bytes"))
        NexusIntegratedResults.verify(actual,saved,signal)
        val evaluation=NexusPhoneBudget.exclusive(c,signal){
            val fit=signedFit(c,row,proof,signal)?:return@exclusive null
            val rule=detailRule(c,row,authority,fit,receipt.getString("profile"),signal)?:return@exclusive null
            if(p.digest(rule)!=native.getJSONObject("artworkSubordinateStyleDetail").getString("lawSha256"))return@exclusive null
            NexusVisualKnowledge.read(c,NexusKnowledgeFiles.binding(row),signal){session->
                val original=try{NexusRasterSurvey.original(c,output,signal,review=true)}
                catch(cancel:OperationCanceledException){throw cancel}
                catch(_:Exception){
                    signal.throwIfCanceled()
                    (if(saved.project!=null)NexusRasterSurvey.reuseResult(c,saved,signal,review=true){}else null)
                        ?:NexusRasterSurvey.capture(c,uri,signal,limit=saved.bytes,review=true,expectedOriginalSha=output)
                }
                val survey=NexusRasterSurvey.collect(c,original,session,row.getString("revision"),signal,landmarks=false,review=true,chromatic=fit.optBoolean("chromaticDetail")){}
                require(survey.getString("sha256")==output)
                NexusSubordinateStyleLaw.residualAgreement(rule,survey)?.put("nativeSurveySha256",p.digest(survey))
            }
        }?:return
        signal.throwIfCanceled()
        NexusPhoneReview.save(target,JSONObject().put("schema","nexus.subordinate-style-independent-readback/1")
            .put("receiptSha256",receiptSha).put("outputSha256",output).put("actualUse",used).put("measurement",evaluation)
            .put("qualityAccepted",false).put("causalUtilityEstablished",false))
    }
    private fun detailRule(c:Context,row:JSONObject,authority:JSONObject,fit:JSONObject,profile:String,signal:CancellationSignal):JSONObject?{
        val rules=NexusVisualKnowledge.production(c,profile,listOf(row),signal)
        if(rules.length()!=1)return null
        val actual=rules.getJSONObject(0);val field=actual.optJSONObject("structure")?.optJSONObject("field")?:return null
        val detail=JSONObject()
        if(fit.optBoolean("luminanceDetail"))detail.put("lift",field.getJSONObject("lift"))
        if(fit.optBoolean("chromaticDetail"))detail.put("chroma_lift",field.getJSONObject("chroma_lift"))
        if(detail.length()==0)return null
        return pin(row).put("strength",actual.getDouble("strength")).put("structure",JSONObject().put("field",detail))
            .put("sourceAuthority",authority).put("scope","native-coarse-residual-detail-only")
    }
    data class Detail(val rule:JSONObject,val attachment:JSONObject,val proof:JSONObject)
    /** Job admission pins a retained subordinate, never picks one while
     * resuming an existing image. Only the exact same style/subject contract
     * may keep a pinned measured representation in a controlled variation. */
    fun pinForJob(c:Context,selected:List<JSONObject>,plan:NexusArtworkPlan):JSONObject?{
        if(!plan.coarseMatchedStyleDetail||plan.renderingProtocol!="coverage-native/2")return null
        val style=selected.singleOrNull{it.optString("profile")=="K04"}?:return null
        val subject=selected.singleOrNull{it.optString("profile")=="K01"}?:return null
        if(style.optBoolean("visual"))return null
        val authority=pin(style);val row=NexusKnowledgeFiles.current(c,NexusSubordinateStyleLaw.namespace(authority))?:return null
        if(!row.optBoolean("subordinateStyleStudy")||!row.optBoolean("visual"))return null
        val proof=row.getJSONObject("autonomousStudy").getJSONObject("subordinateStyle")
        val identity=NexusCharacterReceipt.identity(subject)?:return null
        if(!p.same(authority,proof.getJSONObject("authority"))||
            !NexusSubordinateStyleLaw.distinctSubject(proof,subject.getString("namespace"),identity))return null
        return JSONObject().put("authority",authority).put("subordinate",pin(row))
            .put("subject",pin(subject)).put("subjectIdentity",identity)
    }
    fun selected(c:Context,style:JSONObject,characters:List<JSONObject>,profile:String,expected:JSONObject,signal:CancellationSignal):Detail?{
        if(profile !in setOf("E01","E02")||style.optBoolean("visual")||characters.size!=1)return null
        val authority=pin(style);val subject=characters.single()
        require(p.same(authority,expected.getJSONObject("authority"))&&p.same(pin(subject),expected.getJSONObject("subject")))
        val subordinatePin=expected.getJSONObject("subordinate")
        val row=NexusKnowledgeFiles.resolve(c,subordinatePin.getString("namespace"),subordinatePin.getString("sha256"))
        require(p.same(pin(row),subordinatePin)&&row.getString("namespace")==NexusSubordinateStyleLaw.namespace(authority))
        if(!row.optBoolean("subordinateStyleStudy")||!row.optBoolean("visual"))return null
        val study=row.getJSONObject("autonomousStudy");val proof=study.getJSONObject("subordinateStyle")
        if(!p.same(authority,proof.getJSONObject("authority")))return null
        val identity=NexusCharacterReceipt.identity(subject)?:return null
        require(identity==expected.getString("subjectIdentity"))
        if(!NexusSubordinateStyleLaw.distinctSubject(proof,subject.getString("namespace"),identity))return null
        NexusKnowledgeFiles.requireStudySelection(c,style);NexusKnowledgeFiles.requireStudySelection(c,row)
        val fit=signedFit(c,row,proof,signal)?:return null
        require(p.same(fit,study.getJSONObject("subordinateStyleFit")))
        val rule=detailRule(c,row,authority,fit,profile,signal)?:return null
        val subordinate=pin(row)
        val attachment=JSONObject().put("authority",authority).put("subordinate",subordinate)
            .put("scope","native-coarse-residual-detail-only").put("subjectNamespace",subject.getString("namespace")).put("subjectIdentity",identity)
            .put("lawSha256",p.digest(rule)).put("fit",fit).put("independentQualityAccepted",false)
        return Detail(rule,attachment,proof)
    }
}
