package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.asterion.runtime.NativePackage
import org.json.JSONObject

/** Optional readback, not a learning, issuance, activation or promotion gate.
 * In particular, a new Character need not have an existing reference, and
 * the ordinary digital Creator path does not use a physical Motion gate. */
internal object NexusCreatorPreflight {
    private val p=NexusCorpusProtocol
    private val roles=(1..6).map{"K0"+it}
    private val files=NexusKnowledgeFiles
    private val integrated=NexusIntegratedExecutables
    enum class State { UNAVAILABLE, MISSING, CHOOSE_EXACT, NOT_VERIFIED, INCOMPLETE_DERIVATIVE, VERIFIED }
    class IncompleteDerivative:IllegalStateException("The signed file does not yet contain a complete native reference")
    data class Proof(val pin:NexusPrivateReviewSource.Binding,val manifest:String,val closure:String,
                     val creatorBinding:NexusPrivateReviewSource.Binding?=null)
    data class Reference(val role:String,val state:State,val proof:Proof?=null)
    data class Status(val pretraining:State,val resolver:State,val references:List<Reference>,val incompleteList:Boolean)

    internal fun referenceChoices(pins:List<NexusPrivateReviewSource.Binding>)=
        roles.associateWith{role->pins.filter{it.profile==role && it.kind in setOf("first","knowledge")}.distinct()}

    private fun observed(signal:CancellationSignal,read:()->Unit):Boolean=try {
        signal.throwIfCanceled()
        read()
        signal.throwIfCanceled()
        true
    } catch (stop:OperationCanceledException){throw stop}
      catch (stop:java.io.InterruptedIOException){throw stop}
      catch (stop:CancellationException){throw stop}
      catch (_:Exception){signal.throwIfCanceled();false}
      catch (_:LinkageError){signal.throwIfCanceled();false}

    fun inspect(c:Context,project:String?,signal:CancellationSignal):Status {
        signal.throwIfCanceled()
        val runtime=NexusCreatorTraining.fullAvailable("E09")&&NexusGenesisInput.operationalCreatorAvailable()
        val pretraining=if(!runtime) State.UNAVAILABLE else {
            var found=false
            val checked=observed(signal) {
                val exact=NexusCreatorStudy.latest(c)
                if (exact!=null) {
                    found=true
                    requireNotNull(NexusCreatorStudy.pretrainingReadback(c,exact,signal))
                }
            }
            if(!checked) State.NOT_VERIFIED else if(found) State.VERIFIED else State.MISSING
        }
        val resolver=if(!runtime) State.UNAVAILABLE else {
            var found=false
            val checked=observed(signal) {
                val journal=integrated.operationalJournal(c,"E07")
                if(journal!=null) {
                    found=true
                    val source=requireNotNull(NexusGenesisJobs.soundPairSource(c,"E07",journal.getString("job"),signal)).member
                    require(source.profile=="E07"&&source.job==journal.getString("job")&&source.request==journal.getString("requestSha256")&&
                        source.checkpoint==journal.getString("checkpointSha256"))
                    require(p.same(journal,requireNotNull(integrated.operationalJournal(c,"E07"))))
                }
            }
            if(!checked) State.NOT_VERIFIED else if(found) State.VERIFIED else State.MISSING
        }
        // Only project-local or explicitly unassigned selections. A
        // different current revision disqualifies an old first-file copy.
        var incomplete=false
        val active=files.entries(c,signal){incomplete=true}.filter{r->
            r.optString("profile") in roles&&r.optString("project").let{it.isEmpty()||it==project}
        }.map(files::binding)
        val first=NexusFirstFiles.entries(c).mapNotNull{r->
            signal.throwIfCanceled()
            if(r.optBoolean("incomplete")){incomplete=true;return@mapNotNull null}
            if(r.optString("profile") !in roles)return@mapNotNull null
            val b=NexusFirstFiles.binding(r)
            if(files.hasOperationalSelection(c,b.namespace))null else b
        }
        val references=referenceChoices(active+first).map{(role,candidates)->
            if(candidates.isEmpty())Reference(role,if(incomplete)State.NOT_VERIFIED else State.MISSING)
            else if(candidates.size!=1)Reference(role,State.CHOOSE_EXACT)
            else{
                var proof:Proof?=null
                var partial=false
                val okay=observed(signal){
                    try{proof=reopen(c,candidates.single(),project,signal)}
                    catch(gap:IncompleteDerivative){partial=true;throw gap}
                }
                Reference(role,if(okay)State.VERIFIED else if(partial)State.INCOMPLETE_DERIVATIVE else State.NOT_VERIFIED,proof)
            }
        }
        signal.throwIfCanceled()
        return Status(pretraining,resolver,references,incomplete)
    }

    /** Independent closure read: no execution, file construction or promotion. */
    internal fun referenceProof(pin:NexusPrivateReviewSource.Binding,manifest:String,
                                cap:JSONObject,closure:JSONObject,derivative:JSONObject):Proof {
        fun exact(row:JSONObject)=row.get("profile")==pin.profile&&row.get("namespace")==pin.namespace&&
            row.get("revision")==pin.revision
        require(pin.profile in roles&&pin.bytes>0&&p.sha.matches(pin.sha)&&p.sha.matches(manifest))
        require(exact(cap)&&cap.get("authority")=="Authorized"&&cap.get("preservedBaselineSha256")==pin.sha&&
            cap.get("compute")==false&&cap.get("edit")==false&&cap.get("tasks")==false)
        val report=closure.getJSONObject("report");val reachable=closure.getJSONObject("closure")
        val digest=reachable.getString("closureDigest")
        require(closure.get("complete")==true&&reachable.get("complete")==true&&reachable.getLong("chunks")>0&&
            p.sha.matches(digest)&&exact(report)&&report.get("authority")=="authorized-for-observation"&&
            report.getLong("physicalBytes")==pin.bytes&&report.getLong("committedBytes")==pin.bytes&&
            report.getLong("ignoredTailBytes")==0L&&report.get("mechanismsExecuted")==false&&
            report.get("signedManifestChunk")==manifest)
        require(derivative.get("profile")==pin.profile&&derivative.get("revision")==pin.revision&&
            derivative.get("scope")=="content-and-native-action-bindings")
        if(derivative.get("state")=="incomplete")throw IncompleteDerivative()
        require(derivative.get("state")=="structurally-admissible")
        return Proof(pin,manifest,digest)
    }

    private fun reopen(c:Context,pin:NexusPrivateReviewSource.Binding,project:String?,signal:CancellationSignal):Proof{
        fun current():JSONObject=when(pin.kind){
            "knowledge"->files.metadata(c,pin).also{r->
                require(r.optString("project").let{it.isEmpty()||it==project}&&files.requireStudySelection(c,r)==pin)
            }
            "first"->NexusFirstFiles.receipt(c,pin.key).also{
                require(NexusFirstFiles.binding(it)==pin&&!files.hasOperationalSelection(c,pin.namespace))
            }
            else->error("Unsupported Creator reference")
        }
        val row=current()
        val manifest=row.getString("manifestChunk")
        val admission=NexusNativeTaskOptions.parse(row.getJSONObject("opening").toString())
        val ceiling=minOf(admission.maximumStoreBytes,admission.resources.getLong("read_bytes"))
        require(pin.bytes in 200L..ceiling)
        val file=if(pin.kind=="knowledge")files.file(c,pin) else
            requireNotNull(NexusFirstFiles.baseline(c,pin.profile,pin.namespace,pin.revision,pin.sha,ceiling))
        val options=p.copy(admission.trust).put("compute",false).put("edit",false)
            .put("revision",pin.revision).put("preservedBaselineSha256",pin.sha)
        NexusNativeTaskOptions.applyOpeningGrant(options,admission)
        NexusNativeHost.initialize(c)
        NexusResidentBudget.requireOpening(c,options)
        val proof=NativePackage(file,options.toString()).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
                signal.throwIfCanceled()
                fun query(method:String)=JSONObject().put("method",method).put("namespace",pin.namespace).put("revision",pin.revision)
                val cap=JSONObject(native.request(query("capabilities").toString()))
                val closure=JSONObject(native.request(query("verifyClosure").put("semanticTables",true)
                    .put("history",false).put("includeOptional",false).put("maximumClosureBytes",ceiling).toString()))
                val derivative=JSONObject(native.request(query("derivativeValidate").toString()))
                val verified=referenceProof(pin,manifest,cap,closure,derivative)
                val creator=if(pin.kind=="knowledge"&&row.has("producerSha256")){
                    val inspection=JSONObject(native.request(query("inspect").toString()))
                    val origin=inspection.getJSONObject("discovery").getJSONObject("knowledgeProducer")
                    require(origin.get("namespace")==row.get("producer")&&origin.get("revision")==row.get("producerRevision")&&
                        origin.get("sha256")==row.get("producerSha256")&&p.sha.matches(origin.getString("resultSha256")))
                    integrated.retainedBinding(c,"E09",origin.getString("sha256")).also{
                        require(it.namespace==origin.getString("namespace")&&it.revision==origin.getString("revision"))
                    }
                }else null
                verified.copy(creatorBinding=creator)
            }finally{signal.setOnCancelListener(null)}
        }
        signal.throwIfCanceled()
        require(p.same(row,current()))
        if(pin.kind=="first")require(row.getString("closureDigest")==proof.closure)
        return proof
    }
}

@Composable
internal fun NexusCreatorPreflightPanel(project:String?,enabled:Boolean){
    val app=(LocalContext.current as Activity).applicationContext
    val scope=rememberCoroutineScope()
    var active by remember(project){mutableStateOf<CancellationSignal?>(null)}
    var status by remember(project){mutableStateOf<NexusCreatorPreflight.Status?>(null)}
    var failed by remember(project){mutableStateOf(false)}
    DisposableEffect(project){onDispose{active?.cancel()}}
    TextButton(enabled=enabled&&active==null,onClick={
        if(active!=null)return@TextButton
        val signal=CancellationSignal()
        active=signal;status=null;failed=false
        scope.launch{
            try{status=runInterruptible(Dispatchers.IO){NexusCreatorPreflight.inspect(app,project,signal)}}
            catch(stop:CancellationException){signal.cancel();throw stop}
            catch(_:Exception){failed=!signal.isCanceled}
            catch(_:LinkageError){failed=true}
            finally{if(active===signal)active=null}
        }
    }){Text("Check retained Creator evidence")}
    if(active!=null){
        LinearProgressIndicator()
        TextButton(onClick={active?.cancel()}){Text("Stop checking")}
    }
    if(failed)Text("Could not verify the retained evidence. No edition or reference changed.")
    status?.let{result->
        fun title(state:NexusCreatorPreflight.State)=when(state){
            NexusCreatorPreflight.State.UNAVAILABLE->"native runtime unavailable"
            NexusCreatorPreflight.State.MISSING->"no retained signed source"
            NexusCreatorPreflight.State.CHOOSE_EXACT->"multiple selected references; no substitute chosen"
            NexusCreatorPreflight.State.NOT_VERIFIED->"retained source could not be verified"
            NexusCreatorPreflight.State.INCOMPLETE_DERIVATIVE->"signed file reopened, but its native reference content is incomplete"
            NexusCreatorPreflight.State.VERIFIED->"signed source reopened"
        }
        Text("Creator pretraining: "+title(result.pretraining))
        Text("Writing resolver: "+title(result.resolver))
        for(reference in result.references){
            val detail=reference.proof?.let{proof->
                " · "+proof.pin.revision.take(10)+
                    (if(proof.creatorBinding!=null)" · Creator binding verified" else " · Creator origin not verified")
            }.orEmpty()
            Text(reference.role+": "+title(reference.state)+detail)
        }
        if(result.incompleteList)Text("Some retained entries could not be read.")
        Text("This check does not train, sign, publish, activate or run a reference.")
    }
}
