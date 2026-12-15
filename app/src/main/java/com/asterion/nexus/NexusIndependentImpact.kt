package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/** A read-only, descriptive projection of the evaluator's already released
 * findings. Never opens the case page, calls an arm, or proposes a treatment.
 * The owner sees no case keys, labels, output hashes or per-work scores. */
internal object NexusIndependentImpact {
    private val p=NexusCorpusProtocol
    private val crossed=setOf("previous/previous","previous/candidate","candidate/previous","candidate/candidate")
    private val paired=setOf("previous/previous","candidate/candidate")

    data class Scope(val operation:String,val conditions:Int,val status:String,val previouslyQualifiedLoss:Boolean)
    data class Effect(val metric:String,val cases:Int,val producer:Double,val dependencies:Double,
                      val joint:Double,val interaction:Double,val mixed:Boolean,
                      val families:Int=0,val veto:Int=0)
    data class Summary(val baseline:String,val candidate:String,val attempted:Int,val completed:Int,
                       val complete:Boolean,val resources:Boolean,val scopes:List<Scope>,
                       val changed:Map<String,Int>,val effects:List<Effect>)

    private class Mean {
        val cases=HashSet<String>()
        private var lower=false
        private var higher=false
        private val means=DoubleArray(4)
        fun add(row:JSONObject){
            require(row.get("statisticalClaim")==false&&cases.add(row.getString("case")))
            val values=doubleArrayOf(row.getDouble("producerEffect"),row.getDouble("dependencyEffect"),
                row.getDouble("jointEffect"),row.getDouble("interaction"))
            require(values.all{it.isFinite()})
            val residual=values[2]-values[0]-values[1]-values[3]
            require(abs(residual)<=1e-9*maxOf(1.0,values.maxOf{abs(it)}))
            for(i in means.indices){
                means[i]+=(values[i]-means[i])/cases.size
                require(means[i].isFinite())
            }
            if(values[2]<0)lower=true
            if(values[2]>0)higher=true
        }
        fun finish(metric:String)=Effect(metric,cases.size,means[0],means[1],means[2],means[3],lower&&higher)
    }

    private fun group(role:String):String{
        if(role=="E07")return "embedded interpreter"
        val name=role.removePrefix("parent:").substringBefore(':')
        return if(name.matches(Regex("K0[1-7]")))(if(role.startsWith("parent:"))"inherited " else "")+name
            else "other dependency"
    }
    private fun label(raw:String,other:String):String =
        if(raw.isNotEmpty()&&raw.length<=96&&raw.all{it.isLetterOrDigit()||it in "-_:./ "})raw.replace('-',' ') else other

    /** Only for a verified diagnosis and its exact signed competence record.
     * Do not pool metric units or drop failed arms when calculating effects. */
    internal fun summarize(verified:JSONObject,observed:JSONObject,cancel:()->Unit={}):Summary{
        require(verified.getString("schema")=="asterion.verified-learning-diagnosis/1"&&
            observed.getString("schema")=="asterion.competence-observation/1")
        for(key in listOf("baselineSha256","candidateSha256","contractDigest"))
            require(verified.getString(key)==observed.getString(key)&&p.sha.matches(verified.getString(key)))
        val before=observed.getJSONObject("dependenciesBefore")
        val after=observed.getJSONObject("dependenciesAfter")
        val names=before.keys().asSequence().toSet()+after.keys().asSequence().toSet()
        val changed=names.filter{before.optString(it)!=after.optString(it)}
            .groupingBy{group(it)}.eachCount().toSortedMap()
        val labels=observed.getJSONArray("matchedCombinations")
        val required=if(changed.isEmpty())paired else crossed
        require(labels.length()==required.size&&(0 until labels.length()).map{labels.getString(it)}.toSet()==required)
        val complete=observed.getBoolean("experimentComplete")
        val suitable=observed.getBoolean("resourceSuitable")
        val total=observed.getInt("attempted")
        val done=observed.getInt("completed")
        require(total>0&&done in 0..total&&(!complete||done==total))
        val findings=verified.getJSONArray("findings")
        val scopes=mutableListOf<Scope>()
        var comparison:JSONObject?=null
        for(i in 0 until findings.length()){
            cancel()
            val row=findings.getJSONObject(i)
            when(row.getString("kind")){
                "capability-comparison"->{
                    require(row.get("causeIdentified")==false)
                    val status=when(row.getString("status")){
                        "unmeasured"->"not measured"
                        "measured-regression"->"regression measured"
                        "not-qualified"->"criteria not met"
                        "incomplete-observation"->"observation incomplete"
                        "resource-unsuitable"->"resource allowance not met"
                        "measured-criteria-satisfied"->"measured criteria met"
                        else->"no recognized verdict"
                    }
                    scopes+=Scope(label(row.getString("capability"),"Production operation"),
                        row.getJSONArray("conditions").length(),status,row.getBoolean("previouslyQualifiedRegressionObserved"))
                }
                "dependency-comparison"->{
                    require(comparison==null&&row.get("causalClaim")==false&&row.getBoolean("complete")==complete&&
                        p.canonical(row.getJSONArray("matchedCombinations"))==p.canonical(labels))
                    comparison=row
                }
            }
        }
        require((comparison==null)==changed.isEmpty())
        val effects=sortedMapOf<String,Mean>()
        val matrix=observed.optJSONObject("productionMatrix")
        if(matrix!=null)NexusProductionMatrix.verify(matrix,verified.getString("contractDigest"),changed.isNotEmpty(),total)
        val balanced=mutableListOf<Effect>()
        if(complete&&suitable&&comparison!=null){
            val rows=comparison.getJSONArray("effects")
            val original=observed.getJSONArray("interactions")
            require(rows.length()==original.length())
            for(i in 0 until rows.length()){
                cancel()
                val row=rows.getJSONObject(i)
                require(p.same(row,original.getJSONObject(i)))
                if(matrix==null){
                    effects.getOrPut(row.getString("metric")){Mean()}.add(row)
                    continue
                }
                require(row.getString("schema")=="asterion.crossed-family-effects/1"&&
                    row.get("statisticalClaim")==false&&row.get("standaloneActivation")==false&&!row.has("case"))
                val count=row.getInt("cases")
                val families=row.getInt("families")
                val veto=row.getInt("jointWorseThanEither")
                require(count in 12..total&&families in 12..count&&veto in 0..count)
                val producer=row.getDouble("producerEffect")
                val dependencies=row.getDouble("dependencyEffect")
                val joint=row.getDouble("jointEffect")
                val interaction=row.getDouble("interaction")
                require(abs(joint-producer-dependencies-interaction)<=1e-9&&
                    abs(joint-dependencies-row.getDouble("producerAtChangedDependencies"))<=1e-9&&
                    abs(joint-producer-row.getDouble("dependenciesAtChangedProducer"))<=1e-9)
                val condition=label(row.getString("condition"),"Condition "+(i+1))
                val metric=label(row.getString("metric"),"Independent measure")
                balanced+=Effect(metric+" · "+condition,count,producer,dependencies,joint,interaction,
                    row.getBoolean("mixed"),families,veto)
            }
            if(matrix!=null)require(balanced.sumOf{it.cases.toLong()}==total.toLong()&&
                balanced.map{it.metric}.distinct().size==balanced.size)
        }
        val display=effects.mapNotNull{(metric,values)->
            require(values.cases.size<=total)
            // A one-row "aggregate" would reveal that case's exact result.
            if(values.cases.size<2)null else values.finish(label(metric,"Independent measure"))
        }
        return Summary(verified.getString("baselineSha256"),verified.getString("candidateSha256"),total,
            done,complete,suitable,scopes,changed,display+balanced)
    }

    fun read(c:Context,profile:String,sha:String,signal:CancellationSignal):Summary?{
        val store=NexusIntegratedExecutables
        return store.learningLease(c,profile){
            NexusPhoneBudget.exclusive(c,signal){
                val pin=store.retainedBinding(c,profile,sha)
                val record=store.diagnosis(c,pin)?:return@exclusive null
                val proof=record.getJSONObject("envelope")
                val verified=NexusCompetenceQualification.verifyDiagnosis(c,pin,proof,signal)
                require(p.same(verified,record.getJSONObject("verification")))
                val body=proof.getJSONObject("body")
                require(verified.getString("reviewDigest")==body.getString("reviewDigest"))
                val observation=body.getJSONObject("review").getJSONObject("body").getJSONObject("competence")
                val result=summarize(verified,observation,signal::throwIfCanceled)
                signal.throwIfCanceled()
                NexusJointActivation.requireAuthority(proof,store.evaluatorTrust(c,profile))
                result
            }
        }
    }
}

@Composable
internal fun NexusIndependentImpactUi(profile:String,sha:String,idle:Boolean){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val epoch=NexusPhoneBudget.version(profile)
    key(profile,sha,epoch){
        var result by remember{mutableStateOf<NexusIndependentImpact.Summary?>(null)}
        var signal by remember{mutableStateOf<CancellationSignal?>(null)}
        var message by remember{mutableStateOf("")}
        var page by remember{mutableIntStateOf(0)}
        DisposableEffect(Unit){onDispose{signal?.cancel()}}
        val data=result
        if(signal!=null){
            TextButton(onClick={signal?.cancel()}){Text("Stop verification")}
        }else if(data==null){
            TextButton(enabled=idle,onClick={
                val stop=CancellationSignal()
                signal=stop;message=""
                scope.launch{
                    try{
                        result=withContext(Dispatchers.IO){NexusIndependentImpact.read(c,profile,sha,stop)}
                        if(result==null)message="No signed independent diagnosis retained for this revision."
                    }catch(cancel:CancellationException){throw cancel}
                    catch(_:Exception){message=if(stop.isCanceled)"Verification stopped." else
                        "The exact signed comparison could not be verified. Check the evaluator and retained revision, then retry when the tool is idle."}
                    catch(_:LinkageError){message="Native verification is unavailable."}
                    finally{signal=null}
                }
            }){Text("Verify comparison · "+sha.take(12))}
            if(message.isNotBlank())Text(message)
        }else{
            Text("Independent record · "+data.baseline.take(12)+" → "+data.candidate.take(12),
                style=MaterialTheme.typography.titleSmall)
            Text("Completed pairs: "+data.completed+" of "+data.attempted+". This is a historical measurement, not an activation or an artistic verdict.")
            for(item in data.scopes){
                Text(item.operation+" · "+item.conditions+" conditions · "+item.status+
                    if(item.previouslyQualifiedLoss)" · lost previously qualified performance" else "")
            }
            if(data.changed.isNotEmpty()){
                Text("Four matched combinations. Changed together: "+data.changed.entries.joinToString{it.key+" × "+it.value}+".")
                Text("The dependency result measures the entire set. It cannot assign credit or blame to one file.")
            }
            when{
                !data.complete->Text("At least one arm was incomplete. No averages are shown.")
                !data.resources->Text("Resource limits were not met. No averages are shown.")
                data.changed.isEmpty()->Text("Dependencies were fixed. No independent dependency effect was tested.")
                data.effects.isEmpty()->Text("No multi-case aggregate is available.")
                else->{
                    Text("Mean change in loss from the previous pair. Negative is better. Interaction is the joint change minus both isolated changes. These are descriptive, not significance tests.")
                    for(row in data.effects.drop(page*4).take(4)){
                        fun number(value:Double)=String.format(Locale.ROOT,"%+.4g",value)
                        Text(row.metric+" · "+row.cases+" matched cases")
                        if(row.families>0){
                            Text(row.families.toString()+" equally weighted families. Neither change is independently approved.")
                            Text("Producer with prior dependencies "+number(row.producer)+
                                "; with proposed dependencies "+number(row.joint-row.dependencies)+
                                "\nDependencies with prior producer "+number(row.dependencies)+
                                "; with proposed producer "+number(row.joint-row.producer)+
                                "\nTogether "+number(row.joint)+" · interaction "+number(row.interaction)+
                                (if(row.veto>0)"\nThe combined loss exceeded an isolated alternative in "+row.veto+" cases." else "")+
                                (if(row.mixed)"\nSome families improved while others worsened." else ""),
                                style=MaterialTheme.typography.bodySmall)
                        }else Text("Producer "+number(row.producer)+" · dependencies "+number(row.dependencies)+
                            "\nTogether "+number(row.joint)+" · interaction "+number(row.interaction)+
                            if(row.mixed)"\nSome cases improved while others worsened." else "",
                            style=MaterialTheme.typography.bodySmall)
                    }
                    if(page>0)TextButton(onClick={page--}){Text("Previous measures")}
                    if(page*4+4<data.effects.size)TextButton(onClick={page++}){Text("More measures")}
                }
            }
            TextButton(onClick={result=null;page=0}){Text("Close comparison details")}
        }
    }
}
