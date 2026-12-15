package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The evaluator returns no scores, labels, cases or examples. This compact
 * cursor lives in the same identity transaction as any resulting restoration. */
internal object NexusProductionHistory {
    const val GRANT="retired-production/1"
    const val MATCHED="retired-production-matrix/1"
    const val FIELD="productionHistory"
    private val outcomes=setOf("unchanged","changed","regression","interrupted","incomplete")
    fun request(previous:JSONObject?,candidate:String,allocation:String,certificate:String,size:Int,arms:Int=1):JSONObject?{
        require(size>0&&arms in setOf(1,2,4))
        val retained=previous?.takeIf{it.optString("allocation")==allocation}
        if(retained!=null)require(retained.getString("candidateSha256")==candidate&&retained.getString("certificate")==certificate&&
            retained.getBoolean("historical")&&!retained.getBoolean("published")&&retained.getInt("index") in 0 until size&&
            (if(arms==1)!retained.has("arms")&&!retained.has("arm") else retained.getInt("arms")==arms&&retained.getInt("arm")==arms-1)&&
            retained.getString("status")!="regression"&&retained.getString("status") in allowed(arms)&&
            NexusCorpusProtocol.sha.matches(retained.getString("receipt")))
        val index=(retained?.getInt("index")?:-1)+1
        if(index>=size)return null
        return JSONObject().put("allocation",allocation).put("certificate",certificate).put("candidateSha256",candidate)
            .put("index",index).put("previous",retained?.getString("receipt")?:JSONObject.NULL)
    }
    private fun allowed(arms:Int)=if(arms==1)outcomes else outcomes+"control-drift"

    /** A prefix is not a verdict. Only the terminal signed-chain edge
     * reaches the identity transaction. On restart, existing edges are
     * looked up by the same ordinal, not replaced by fresh observations. */
    fun step(check:JSONObject,arms:Int,arm:Int,prefix:JSONObject?):JSONObject{
        require(arms in setOf(2,4)&&arm in 0 until arms&&(arm==0)==(prefix==null))
        if(prefix!=null){
            for(name in listOf("allocation","certificate","candidateSha256","index"))require(prefix.get(name)==check.get(name))
            require(prefix.getInt("arm")==arm-1&&prefix.getInt("arms")==arms&&prefix.getString("status")=="continuing"&&
                NexusCorpusProtocol.sha.matches(prefix.getString("receipt")))
        }
        return NexusCorpusProtocol.copy(check).put("arms",arms).put("arm",arm)
            .put("prefix",prefix?.getString("receipt")?:JSONObject.NULL)
    }
    fun verify(check:JSONObject,reply:JSONObject):JSONObject{
        val matched=check.has("arms")
        val arms=if(matched)check.getInt("arms")else 1
        if(matched){
            val arm=check.getInt("arm")
            require(arms in setOf(2,4)&&arm in 0 until arms&&
                reply.getString("schema")=="asterion.retired-production-matrix/1"&&
                reply.getInt("arms")==arms&&reply.getInt("arm")==arm)
            if(arm<arms-1)require(reply.getString("status")=="continuing")
            else require(reply.getString("status") in allowed(arms))
        }else require(reply.getString("schema")=="asterion.retired-production/1"&&!reply.has("arm")&&!reply.has("arms")&&
            reply.getString("status") in outcomes)
        require(reply.get("historical")==true&&reply.get("published")==false&&reply.get("cached") is Boolean&&
            reply.getInt("index")==check.getInt("index")&&NexusCorpusProtocol.sha.matches(reply.getString("receipt")))
        for(name in listOf("allocation","certificate","candidateSha256"))require(reply.getString(name)==check.getString(name))
        return JSONObject().apply{
            for(name in listOf("allocation","certificate","candidateSha256","historical","published","index","status","receipt","cached"))
                put(name,reply.get(name))
            if(matched)put("arm",reply.getInt("arm")).put("arms",arms)
        }
    }
    fun record(result:JSONObject,history:JSONObject?):Boolean{
        if(history==null)return false
        val arms=history.optInt("arms",1)
        require(arms in setOf(1,2,4)&&history.getString("status") in allowed(arms)&&
            (arms==1||history.getInt("arm")==arms-1))
        result.put(FIELD,history)
        val detail=if(history.optBoolean("exhausted"))"The separate production check allowance is spent. No private case was repeated."
            else (if(history.getBoolean("cached"))"Recovered historical check: " else if(arms>1)"Matched replay ($arms arms): " else "One historical production check: ")+when(history.getString("status")){
                "unchanged"->"output matched."
                "changed"->"output changed without measured loss."
                "regression"->"measured regression."
                "interrupted"->"interrupted after starting. No verdict or repeat."
                "incomplete"->"could not establish preservation. No verdict."
                "control-drift"->"a control changed. No verdict or automatic restoration from this check."
                else->error("Unknown monitoring result")
            }
        result.put("summary",result.getString("summary")+" "+detail)
        return history.getString("status")=="regression"
    }
}

@Composable
internal fun NexusProductionHistoryUi(profile:String,idle:Boolean){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val version=NexusPhoneBudget.version(profile)
    var selected by remember(profile){mutableStateOf<NexusPrivateReviewSource.Binding?>(null)}
    var status by remember(profile){mutableStateOf("")}
    var stopping by remember(profile){mutableStateOf(false)}
    LaunchedEffect(profile,version,idle){
        if(!idle)return@LaunchedEffect
        try{selected=withContext(Dispatchers.IO){NexusPhoneReview.monitoredProduction(c,profile)}}
        catch(cancel:CancellationException){throw cancel}
        catch(problem:Exception){status=problem.message?:"Monitoring permission unavailable"}
    }
    selected?.let{pin->
        Text("Each authorized replay can also check one retired production case for edition "+pin.sha.take(12)+". No new qualification.")
        TextButton(enabled=idle&&!stopping,onClick={
            stopping=true
            scope.launch{
                try{
                    withContext(Dispatchers.IO){NexusPhoneReview.stopProductionHistory(c,pin)}
                    selected=null
                    status="Private production checks stopped. The ordinary comparison remains available."
                }catch(cancel:CancellationException){throw cancel}
                catch(problem:Exception){status=problem.message?:"Unable to stop production checks"}
                finally{stopping=false}
            }
        }){Text("Stop private production checks")}
    }
    if(status.isNotEmpty())Text(status)
}
