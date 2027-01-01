package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject

/** Voluntary use of the measured successor, not a new default or an
 * independent proposal-facts route. No issue, admission or evaluation
 * key enters this call. The native port is the exact reviewed resolver
 * and zero-seed producer, without a target or extra Knowledge. */
internal object NexusCreatorProposals {
    private val store=NexusIntegratedExecutables
    private val p=NexusCorpusProtocol
    data class Draft(val kind:String,val request:String,val instruction:String,val confirmation:String)
    sealed interface Outcome{
        data class Interpretation(val draft:Draft):Outcome
        data class Retained(val saved:NexusIntegratedResults.Saved):Outcome
    }

    fun current(c:Context):NexusMeasuredProduction.Route?{
        return store.measuredRoutes(c,"E09").firstOrNull{route->
            val report=store.comparison(c,route.pin)?:return@firstOrNull false
            val approved=report.getJSONObject("qualification")
            val contract=approved.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract")
            route.pins==null&&report.getString("state")=="beneficial"&&
                approved.getJSONObject("verification").getString("certificateDigest")==route.certificate&&
                p.sha.matches(approved.getJSONObject("verification").optJSONObject("dependenciesAfter")?.optString("E07").orEmpty())&&NexusCreatorReview.complete(contract)
        }
    }

    internal fun request(pin:NexusPrivateReviewSource.Binding,resolver:String,kind:String,text:String,draft:Draft?):JSONObject{
        val input=text.trim()
        require(pin.profile=="E09"&&pin.kind=="integrated"&&p.sha.matches(resolver)&&kind in NexusCreatorReview.kinds)
        require(input.isNotEmpty()&&p.utf8(input).size<=NexusJournalWire.request/4){"Enter the request within the local instruction allowance."}
        val q=JSONObject().put("method","nativeMeasuredCreator").put("namespace",pin.namespace).put("expected",pin.revision)
            .put("producerSha256",pin.sha).put("resolver",resolver).put("kind",kind).put("utterance",input)
        if(draft!=null){
            require(draft.kind==kind&&draft.request==input&&p.sha.matches(draft.confirmation)&&draft.instruction.isNotBlank()){
                "The request changed. Check its interpretation again."
            }
            q.put("confirmation",draft.confirmation)
        }
        return q
    }

    fun run(c:Context,route:NexusMeasuredProduction.Route,kind:String,text:String,draft:Draft?,
            project:String?,signal:CancellationSignal):Outcome=store.learningLease(c,"E09"){
        NexusPhoneBudget.exclusive(c,signal){
            val pin=route.pin
            require(pin.profile=="E09"&&route.pins==null)
            route.check(c)
            val report=checkNotNull(store.comparison(c,pin))
            NexusPairedDecision.verify(report)
            val approved=report.getJSONObject("qualification")
            val contract=approved.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract")
            require(report.getString("candidate")==pin.sha&&report.getString("state")=="beneficial"&&
                report.getJSONObject("frozenCases").has(NexusCreatorReview.FIELD)&&NexusCreatorReview.complete(contract))
            val baseline=store.retainedBinding(c,"E09",report.getString("baseline"))
            val prior=if(contract.isNull("predecessorProfile"))null else
                checkNotNull(store.comparison(c,baseline)).getJSONObject("qualification").getJSONObject("certificate")
            val verified=NexusCompetenceQualification.requireActivation(c,pin,report,store.evidence(c,baseline),
                store.evidence(c,pin),signal,prior)
            require(verified.getString("certificateDigest")==route.certificate)
            val resolver=verified.getJSONObject("dependenciesAfter").getString("E07")
            val q=request(pin,resolver,kind,text,draft)
            NexusPhoneBudget.ready(c,signal)
            route.check(c)
            NexusVisualKnowledge.read(c,pin,signal){native->
                val value=JSONObject(native.request(q.toString()))
                signal.throwIfCanceled()
                val receipt=if(draft==null)value else value.getJSONObject("creatorRequest")
                val confirmation=receipt.getString("confirmation")
                require(receipt.getString("sourceRevision")==pin.revision&&receipt.getString("resolver")==resolver&&
                    receipt.getString("proposalKind")==kind&&p.sha.matches(confirmation))
                route.check(c)
                if(draft==null){
                    val instruction=value.getString("instruction")
                    require(instruction.isNotBlank()&&!value.has("objects")&&!value.has("artifacts"))
                    Outcome.Interpretation(Draft(kind,q.getString("utterance"),instruction,confirmation))
                }else{
                    require(confirmation==draft.confirmation&&value.getString("sourceRevision")==pin.revision&&
                        value.getString("namespace")==pin.namespace&&value.getString("revision")==pin.revision&&
                        value.getString("state")=="unaccepted-candidate"&&value.get("published")==false&&
                        value.getJSONArray("artifacts").length()==0&&p.sha.matches(value.getString("operationDigest")))
                    val objects=value.getJSONArray("objects")
                    require(objects.length()==2&&(0 until objects.length()).map{i->
                        val obj=objects.getJSONObject(i)
                        require(obj.getString("namespace")==pin.namespace&&obj.getString("revision")==pin.revision&&
                            obj.get("outputView")==false)
                        obj.getString("type")
                    }.toSet()==setOf("owned:E09-result","owned:E09-construction"))
                    route.mark(value)
                    value.getJSONObject("measuredProduction").put("scope","File Creator · "+kind+" proposal")
                        .put("operation",NexusJointActivation.operation("E09")).put("zeroSeed",true)
                        .put("requestDigest",p.digest(draft.request)).put("instructionDigest",p.digest(draft.instruction))
                        .put("issued",false)
                    NexusPhoneBudget.ready(c,signal)
                    val exact=checkNotNull(NexusCreatorRetained.primary(value,pin.namespace,pin.revision))
                    val delivery=NexusIntegratedResults.Delivery(pin,project)
                    NexusIntegratedResults.retain(c,pin,native,value.toString(),signal,delivery)
                    Outcome.Retained(NexusIntegratedResults.savedCreatorProposal(c,pin,delivery,exact,signal))
                }
            }
        }
    }
}

@Composable
internal fun NexusCreatorProposalsUi(route:NexusMeasuredProduction.Route,project:String?,back:()->Unit){
    val context=LocalContext.current
    val c=context.applicationContext
    val scope=rememberCoroutineScope()
    var kind by remember{mutableStateOf("K01")}
    var menu by remember{mutableStateOf(false)}
    var text by remember{mutableStateOf("")}
    var draft by remember{mutableStateOf<NexusCreatorProposals.Draft?>(null)}
    var saved by remember(route.certificate,route.pin.sha,project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    var note by remember{mutableStateOf("")}
    DisposableEffect(route.certificate){onDispose{active?.cancel()}}
    Text("Reviewed File Creator · "+route.pin.revision.take(12),style=MaterialTheme.typography.titleMedium)
    Text("Check how this edition understood your request before creating a proposal. Nothing enters your Knowledge files or changes canonical facts.")
    OutlinedButton(enabled=active==null,onClick={menu=true}){Text(kind+" · "+NexusAstraExecutables.knowledge[kind].orEmpty())}
    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
        NexusCreatorReview.kinds.forEach{k->
            DropdownMenuItem(text={Text(k+" · "+NexusAstraExecutables.knowledge[k].orEmpty())},
                onClick={kind=k;draft=null;note="";menu=false})
        }
    }
    OutlinedTextField(text,{text=it;draft=null;note=""},label={Text("Ask for a "+kind+" proposal")},
        enabled=active==null,modifier=Modifier.fillMaxWidth(),minLines=2)
    draft?.let{Text("Resolved instruction",style=MaterialTheme.typography.titleSmall);Text(it.instruction)}
    Button(enabled=active==null&&text.isNotBlank(),onClick={
        val checked=draft
        val type=kind
        val input=text
        val signal=CancellationSignal()
        active=signal
        note=if(checked==null)"Checking the signed interpretation…" else "Creating the reviewed proposal…"
        scope.launch{
            try{
                when(val outcome=withContext(Dispatchers.IO){NexusCreatorProposals.run(c,route,type,input,checked,project,signal)}){
                    is NexusCreatorProposals.Outcome.Interpretation->{draft=outcome.draft;note=""}
                    is NexusCreatorProposals.Outcome.Retained->{
                        draft=null;saved=outcome.saved;note="Saved the unaccepted "+type+" proposal."
                    }
                }
            }catch(cancel:CancellationException){signal.cancel();throw cancel}
            catch(_:LinkageError){draft=null;note="The local Creator runtime is unavailable."}
            catch(problem:Exception){draft=null;note=if(signal.isCanceled)"Stopped. Check Results before repeating a save."
                else problem.message?:"Reopen the current Creator edition and check the request again."}
            finally{active=null}
        }
    }){Text(if(draft==null)"Check interpretation" else "Confirm and save this proposal")}
    if(note.isNotEmpty())Text(note)
    saved?.let{ref->
        TextButton(enabled=active==null,onClick={
            context.startActivity(NexusExecutableResultsActivity.focus(context,NexusResultIndex.media(ref))
                .putExtra(NexusCreatorRetained.OPEN_REVIEW,true))
        }){Text("Open the saved proposal")}
    }
    if(active==null)TextButton(onClick=back){Text("Back to the original or independently routed operation")}
    else TextButton(onClick={active?.cancel()}){Text("Stop")}
}
