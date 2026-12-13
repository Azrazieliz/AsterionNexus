package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import android.util.Base64
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.Signature

/** Operator grants are distinct from evaluator proofs. A learning journal
 * never receives an evaluator path, a reference, a key or a signing port. */
internal object NexusPhoneReview {
    private const val MIB=1048576L
    private val store=NexusIntegratedExecutables
    private val p=NexusCorpusProtocol
    private val keys=NexusExecutableKeys
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"independent-review").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun issuer(key:String):String{
        // Key material comes from a fresh device Ed25519 key. Encode its
        // domain-separated random identity with the native UUIDv4 layout.
        val id=p.digest("nexus-independent-writing/1/$key")
        return id.take(8)+"-"+id.substring(8,12)+"-4"+id.substring(13,16)+"-"+
            "89ab"[id[16].digitToInt(16) and 3]+id.substring(17,20)+"-"+id.substring(20,32)
    }
    fun enroll(c:Context):String{
        val key=keys.evaluatorKey(c)
        store.evaluator(c,"E07",issuer(key),key)
        return issuer(key)
    }
    private fun enrolled(c:Context):String{
        val key=keys.evaluatorKey(c)
        val trust=checkNotNull(store.evaluatorTrust(c,"E07")){"Enroll the independent evaluator first"}
        val accepted=trust.getJSONObject("trustedKeys").getJSONArray(issuer(key))
        val revoked=trust.getJSONArray("revokedKeys")
        require((0 until accepted.length()).any{accepted.getString(it)==key}&&
            (0 until revoked.length()).none{revoked.getString(it)==key}){"Evaluator unavailable or revoked"}
        return key
    }
    private fun originals(text:String):JSONArray{
        require(p.utf8(text).size<=MIB)
        val rows=JSONArray()
        val families=mutableSetOf<String>()
        val labels=mutableSetOf<Int>()
        for(line in text.lineSequence().filter{it.isNotBlank()}){
            val fields=line.split('\t').map{java.text.Normalizer.normalize(it.trim(),java.text.Normalizer.Form.NFC)}
            require(rows.length()<512&&fields.size==5&&fields.all{it.isNotBlank()&&p.utf8(it).size<=254}){
                "Use five tab-separated fields per line, up to 254 UTF-8 bytes each and 512 lines"
            }
            families.add(fields[0].lowercase().replace(Regex("\\s+")," "))
            val label=listOf("entailed","contradicted","unknown").indexOf(fields[4].lowercase())
            require(label>=0){"Label each relation entailed, contradicted or unknown"}
            labels.add(label)
            rows.put(JSONObject().put("family",fields[0]).put("target",label).put("case",JSONObject()
                .put("brief",fields[1]).put("argument",fields[2]).put("statement",fields[3])))
        }
        require(families.size>=12&&labels.size==3){"Include at least 12 independent families and all three labels"}
        return rows
    }
    private fun exclusions(c:Context,pin:NexusPrivateReviewSource.Binding,base:NexusPrivateReviewSource.Binding,
                           signal:CancellationSignal):JSONArray{
        val evidence=store.evidence(c,pin)
        require(evidence.getString("baselineSha256")==base.sha&&base.namespace==pin.namespace)
        val journal=evidence.getJSONObject("journal")
        val prior=checkNotNull(store.learningEvidence(store.evidence(c,base)))
        require(journal.getBoolean("lineageComplete")&&prior.getString("checkpointSha256")==journal.getString("parentCheckpoint"))
        NexusCreatorTraining.verifyTrial(c,journal,"E07",signal,independent=true)
        val excluded=sortedSetOf<String>()
        fun insert(a:JSONArray){for(i in 0 until a.length())excluded.add(a.getString(i))}
        insert(journal.getJSONArray("acquiredRoots"))
        val earlier=prior.getJSONArray("acquiredRoots")
        require(excluded.isNotEmpty()&&(0 until earlier.length()).all{earlier.getString(it) in excluded})
        for(spec in listOfNotNull(store.probeReview(c,"E07"),store.comparison(c,pin)?.optJSONObject("frozenCases"))){
            spec.optJSONArray("used")?.let(::insert)
            val cases=spec.getJSONArray("cases")
            for(i in 0 until cases.length())for(name in listOf("brief","argument","statement")){
                val text=cases.getJSONObject(i).opt(name) as? String?:continue
                excluded.add(p.digest(text))
                excluded.add(p.digest(text.trim().lowercase().replace(Regex("\\s+")," ")))
            }
        }
        return JSONArray(excluded.toList())
    }
    private fun job(c:Context,sha:String):AtomicFile{
        require(p.sha.matches(sha))
        return AtomicFile(File(root(c),"$sha.grant"))
    }
    internal fun save(file:AtomicFile,body:JSONObject){
        val bytes=NexusSymbolicRequest.signed(body)
        val out=file.startWrite()
        try{
            out.write(Base64.encode(keys.sign(bytes),Base64.NO_WRAP));out.write(10);out.write(bytes)
            file.finishWrite(out)
        }catch(e:Throwable){file.failWrite(out);throw e}
        val dir=android.system.Os.open(checkNotNull(file.baseFile.parent),android.system.OsConstants.O_RDONLY,0)
        try{android.system.Os.fsync(dir)}finally{android.system.Os.close(dir)}
    }
    internal fun load(file:AtomicFile):JSONObject?{
        if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return null
        val bytes=file.openRead().use{require(it.channel.size() in 1..(9*MIB));it.readBytes()}
        val split=bytes.indexOf(10.toByte())
        require(split in 1..256)
        val proof=Base64.decode(bytes.copyOfRange(0,split),Base64.NO_WRAP)
        require(Signature.getInstance("SHA256withECDSA").run{
            initVerify(keys.operator());update(bytes,split+1,bytes.size-split-1);verify(proof)
        }){"Campaign authorization changed"}
        return JSONObject(String(bytes,split+1,bytes.size-split-1,Charsets.UTF_8))
    }
    private fun grant(c:Context,pin:NexusPrivateReviewSource.Binding,base:NexusPrivateReviewSource.Binding,
                      text:String,key:String,excluded:JSONArray):JSONObject{
        val source=store.retained(c,pin)
        val old=store.retained(c,base)
        require(source.candidate&&p.same(source.admission.trust,old.admission.trust))
        val prior=store.qualification(c,base)?.getJSONObject("verification")?.getString("certificateDigest")
        val q=p.copy(source.admission.trust)
        require(!q.getJSONObject("trustedKeys").has(issuer(key)))
        q.getJSONObject("trustedKeys").put(issuer(key),JSONArray().put(key))
        val target=JSONObject().put("namespace",pin.namespace).put("candidate",pin.revision).put("baseline",base.revision)
            .put("candidateSha256",pin.sha).put("baselineSha256",base.sha)
            .put("candidateFile",store.file(c,pin).path).put("baselineFile",store.file(c,base).path)
        val rows=originals(text)
        val reads=Math.addExact(128*MIB,Math.multiplyExact(Math.addExact(pin.bytes,base.bytes),6L))
        val work=Math.addExact(16_000_000_000L,Math.multiplyExact(reads,32L))
        val limits=JSONObject().put("work",work).put("read_bytes",reads).put("memory_bytes",256*MIB)
            .put("output_bytes",16*MIB).put("depth",128).put("branches",100000)
        q.put("target",target).put("producerTrust",source.admission.trust).put("budget",limits)
            .put("profile","E07").put("operation","phoneReview").put("independentCustody",true)
            .put("evaluatorNamespace",issuer(key)).put("ledger",File(root(c),"ledger").path)
            .put("cases",rows).put("excluded",excluded).put("predecessor",prior?:JSONObject.NULL)
            .put("executionAuthorized",true).put("evaluationGrant",true)
        return JSONObject().put("schema","nexus.phone-qualification/1").put("request",q)
            .put("remaining",rows.length()*2+8).put("phase","approved")
    }
    private fun qualified(c:Context,pin:NexusPrivateReviewSource.Binding,state:JSONObject,signal:CancellationSignal):JSONObject{
        val q=state.getJSONObject("request")
        val base=checkNotNull(store.current(c,"E07",signal)).binding
        val attested=checkNotNull(store.qualification(c,pin))
        val cert=attested.getJSONObject("certificate")
        val key=enrolled(c)
        require(state.getString("phase") in setOf("delivered","routed")&&state.getBoolean("routeIfQualified")&&
            q.getString("evaluatorNamespace")==issuer(key)&&q.getJSONObject("target").getString("baselineSha256")==base.sha&&
            q.getJSONObject("target").getString("candidateSha256")==pin.sha&&
            p.same(q.getJSONObject("producerTrust"),store.retained(c,pin).admission.trust)&&
            p.same(q.getJSONObject("producerTrust"),store.retained(c,base).admission.trust))
        val prior=store.qualification(c,base)?.getJSONObject("certificate")
        val verified=NexusCompetenceQualification.verify(c,pin,cert,signal,prior)
        val scope=verified.getJSONArray("scope")
        require(verified.getString("activation")=="scoped_components"&&scope.length()==1&&scope.getString(0)=="semantic-entailment"&&
            verified.getString("issuer")==issuer(key)&&verified.getString("baseline")==base.revision&&
            verified.getString("baselineSha256")==base.sha&&verified.getString("reviewDigest")==state.getString("reviewDigest")&&
            verified.getJSONObject("dependenciesBefore").length()==0&&verified.getJSONObject("dependenciesAfter").length()==0&&
            cert.getJSONObject("body").getString("allocation")==state.getString("allocation")&&
            p.same(verified,attested.getJSONObject("verification")))
        return verified
    }
    private fun activate(c:Context,pin:NexusPrivateReviewSource.Binding,state:JSONObject,signal:CancellationSignal):String{
        if(!state.optBoolean("eligible")||!state.getBoolean("routeIfQualified"))return state.getString("result")
        val verified=qualified(c,pin,state,signal)
        store.installEntailment(c,pin,verified,state.getString("allocation"),signal)
        state.put("phase","routed").put("result","Entailment active. Other Writing operations are unchanged.")
        save(job(c,pin.sha),state)
        return state.getString("result")
    }
    fun restore(c:Context)=store.learningLease(c,"E07"){
        store.stopEntailment(c,checkNotNull(store.entailmentRoute(c)),"owner restored baseline")
        "Restored the original Writing operation."
    }
    /** Each production action authorizes at most one replay, with no transfer
     * of historical inputs or targets to the product or the acquisition UI. */
    fun decide(c:Context,input:JSONObject,signal:CancellationSignal):String=store.learningLease(c,"E07"){
        NexusPhoneBudget.exclusive(c,signal){
            val route=store.entailmentRoute(c)
            val base=checkNotNull(store.current(c,"E07",signal)).binding
            var selected=base
            var note="Original Writing edition"
            if(route!=null){
                val pin=store.retainedBinding(c,"E07",route.getString("candidate"))
                val file=job(c,pin.sha)
                val state=checkNotNull(load(file))
                val certificate=qualified(c,pin,state,signal)
                require(certificate.getString("certificateDigest")==route.getString("certificate")&&
                    route.getString("allocation")==state.getString("allocation"))
                val q=state.getJSONObject("request")
                val index=state.optInt("nextHistorical",0)
                val check=JSONObject().put("allocation",route.getString("allocation")).put("index",index)
                    .put("certificate",route.getString("certificate"))
                require(NexusPhoneBudget.spendable(root(c))>=48*MIB)
                val replay=try{keys.observe(c,q.put("historicalReplay",check),signal)}finally{q.remove("historicalReplay")}
                require(replay.getString("schema")=="asterion.retired-replay/1"&&replay.getInt("index")==index&&
                    replay.getString("allocation")==route.getString("allocation"))
                state.put("lastReplay",replay.getString("receipt")).put("nextHistorical",(index+1)%q.getJSONArray("cases").length())
                if(replay.getBoolean("matched")){
                    selected=pin
                    note="Qualified entailment · historical replay matched"
                    state.put("phase","routed")
                }else{
                    store.stopEntailment(c,route,replay.getString("receipt"))
                    state.put("phase","restored")
                    note="Historical output changed · original Writing edition restored"
                }
                save(file,state)
            }
            NexusPhoneBudget.ready(c,signal)
            val result=NexusVisualKnowledge.read(c,selected,signal){native->
                JSONObject(native.request(JSONObject().put("method","nativeRoutedEntailment").put("expected",selected.revision)
                    .put("case",input).toString()))
            }
            require(result.getString("revision")==selected.revision)
            if(selected!=base){
                enrolled(c)
                require(p.same(checkNotNull(route),checkNotNull(store.entailmentRoute(c))))
            }
            note+" · "+selected.revision.take(12)+"\n"+result.getString("label")
        }
    }
    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,text:String?,signal:CancellationSignal,routeIfQualified:Boolean,
            progress:(String)->Unit):String=store.learningLease(c,"E07"){
        NexusPhoneBudget.exclusive(c,signal){
            require(pin.profile=="E07"&&pin.kind=="integrated")
            val file=job(c,pin.sha)
            val previous=load(file)
            if(previous?.optString("phase")=="delivered")return@exclusive activate(c,pin,previous,signal)
            if(previous?.optString("phase")=="routed")return@exclusive previous.getString("result")
            val key=enrolled(c)
            val base=checkNotNull(store.current(c,"E07",signal)).binding
            val excluded=exclusions(c,pin,base,signal)
            val state=previous?:grant(c,pin,base,checkNotNull(text){"No outstanding authorization"},key,excluded).put("routeIfQualified",routeIfQualified).also{save(file,it)}
            val q=state.getJSONObject("request")
            require(state.getString("schema")=="nexus.phone-qualification/1"&&q.getString("evaluatorNamespace")==issuer(key)&&
                q.getJSONObject("target").getString("baselineSha256")==base.sha&&q.getJSONObject("target").getString("candidateSha256")==pin.sha&&
                q.getJSONArray("excluded").toString()==excluded.toString()){"The producer, acquired roots or development history changed"}
            NexusNativeHost.initialize(c)
            while(state.getInt("remaining")>0){
                NexusPhoneBudget.ready(c,signal)
                require(enrolled(c)==key&&p.same(q.getJSONObject("producerTrust"),store.retained(c,pin).admission.trust)&&
                    p.same(q.getJSONObject("producerTrust"),store.retained(c,base).admission.trust))
                check(NexusPhoneBudget.spendable(root(c))>=48*MIB){"Preserve space for the next ledger transaction"}
                state.put("remaining",state.getInt("remaining")-1)
                save(file,state)
                val result=keys.observe(c,q,signal)
                if(result.getString("schema")=="asterion.independent-outcome/1"){
                    require(result.getJSONObject("diagnosis").getJSONObject("body").getJSONObject("review")
                        .getJSONObject("body").getString("allocation")==state.getString("allocation"))
                    require(enrolled(c)==key&&p.same(q.getJSONObject("producerTrust"),store.retained(c,pin).admission.trust)&&
                    p.same(q.getJSONObject("producerTrust"),store.retained(c,base).admission.trust))
                    val review=NexusCompetenceQualification.accept(c,pin,result,signal)
                    val status=if(review.qualification==null)"Diagnosis retained. Entailment remains unqualified."
                        else "Entailment qualified. Other Writing operations are unchanged."
                    state.put("phase","delivered").put("eligible",review.qualification!=null).put("result",status).put("reviewDigest",result.getString("reviewDigest"))
                    save(file,state)
                    return@exclusive activate(c,pin,state,signal)
                }
                require(result.getString("schema")=="asterion.phone-review/1")
                val id=result.getString("allocation")
                require(!state.has("allocation")||state.getString("allocation")==id)
                state.put("allocation",id).put("phase",result.getString("phase"))
                progress(result.getString("phase")+" · "+result.getInt("finishedArms")+" / "+result.getInt("arms"))
            }
            error("Evaluation authorization exhausted. No further work started.")
        }
    }
}

@Composable
internal fun NexusPhoneReviewUi(pin:NexusPrivateReviewSource.Binding,refresh:suspend ()->Unit){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var route by remember(pin.sha){mutableStateOf(false)}
    var text by remember(pin.sha){mutableStateOf("")}
    var message by remember(pin.sha){mutableStateOf("")}
    var active by remember(pin.sha){mutableStateOf<CancellationSignal?>(null)}
    DisposableEffect(pin.sha){onDispose{active?.cancel()}}
    fun launch(enroll:Boolean,resume:Boolean=false){
        val signal=CancellationSignal()
        active=signal
        val input=if(resume)null else text
        val allowRoute=route
        scope.launch{
            try{
                message=withContext(Dispatchers.IO){
                    if(enroll)"Independent evaluator "+NexusPhoneReview.enroll(c)
                    else NexusPhoneReview.run(c,pin,input,signal,allowRoute){update->scope.launch{message=update}}
                }
                if(!enroll){text="";refresh()}
            }catch(e:Exception){message=if(signal.isCanceled)"Stopped. Resume the same observation ledger." else e.message?:"Review unavailable"}
            finally{active=null}
        }
    }
    Text("Independent entailment qualification",style=MaterialTheme.typography.titleMedium)
    Text("Enroll a separate device signing key. Only the evaluator can use these originals. Keep related material in one family.")
    OutlinedButton(enabled=active==null,onClick={launch(true)}){Text("Enroll on this phone")}
    Text("Paste one tab-separated row per case. Use family, premise, plan, statement and entailed / contradicted / unknown. Include 12 or more independent families and all labels.")
    OutlinedTextField(text,{if(it.length<=1048576)text=it},enabled=active==null,maxLines=6,label={Text("Independent originals")})
    Text("Requires complete pairs, no loss of a correct answer and ≥0.01 confidence-adjusted gain in half Brier loss. Family error budget 5%.")
    Text("By approving I confirm these original labels are authorized and independent of learning and development. Two runs per row plus eight ledger or recovery steps. Each step allows 256 MiB memory, 16 MiB output, reads up to six times both files plus 128 MiB, and 16 billion work units plus 32 per authorized read byte.")
    Text("Automatically use a qualified result for the entailment checker only. Leave off to retain the trial for inspection.")
    Switch(checked=route,onCheckedChange={route=it},enabled=active==null)
    Button(enabled=active==null&&text.isNotBlank(),onClick={launch(false)}){Text("Freeze and evaluate this pair")}
    if(active==null)TextButton(onClick={launch(false,true)}){Text("Resume sealed review")}
    else TextButton(onClick={active?.cancel()}){Text("Stop review")}
    if(message.isNotEmpty())Text(message)
}

@Composable
internal fun NexusEntailmentUi(){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var premise by remember{mutableStateOf("")}
    var plan by remember{mutableStateOf("")}
    var statement by remember{mutableStateOf("")}
    var status by remember{mutableStateOf("")}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    var routed by remember{mutableStateOf(false)}
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    LaunchedEffect(status){routed=withContext(Dispatchers.IO){NexusIntegratedExecutables.entailmentRoute(c)!=null}}
    fun run(restore:Boolean){
        val signal=CancellationSignal()
        active=signal
        val input=JSONObject().put("brief",premise).put("argument",plan).put("statement",statement)
        scope.launch{
            try{status=withContext(Dispatchers.IO){
                if(restore)NexusPhoneReview.restore(c) else NexusPhoneReview.decide(c,input,signal)
            }}catch(e:Exception){status=if(signal.isCanceled)"Stopped" else e.message?:"Entailment unavailable"}
            finally{active=null}
        }
    }
    Text("Check a statement",style=MaterialTheme.typography.titleMedium)
    OutlinedTextField(premise,{premise=it.take(254)},label={Text("Premise")})
    OutlinedTextField(plan,{plan=it.take(254)},label={Text("Plan")})
    OutlinedTextField(statement,{statement=it.take(254)},label={Text("Statement")})
    if(routed){
        Text("Includes one independent replay under the original per-step allowance. A changed output restores the original edition.")
        TextButton(enabled=active==null,onClick={run(true)}){Text("Restore original entailment")}
    }
    Button(enabled=active==null&&listOf(premise,plan,statement).all{it.isNotBlank()},onClick={run(false)}){
        Text(if(routed)"Replay and check" else "Check statement")
    }
    if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
    if(status.isNotBlank())Text(status)
}
