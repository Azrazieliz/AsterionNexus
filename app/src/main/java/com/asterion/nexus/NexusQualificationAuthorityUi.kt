package com.asterion.nexus

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun NexusQualificationAuthorityUi(profile:String){
    val c=LocalContext.current.applicationContext;val scope=rememberCoroutineScope()
    var expanded by remember(profile){mutableStateOf(false)}
    var issuer by remember(profile){mutableStateOf("")}
    var key by remember(profile){mutableStateOf("")}
    var trust by remember(profile){mutableStateOf<JSONObject?>(null)}
    var message by remember(profile){mutableStateOf("")}
    var busy by remember(profile){mutableStateOf(false)}
    LaunchedEffect(profile){trust=withContext(Dispatchers.IO){NexusIntegratedExecutables.evaluatorTrust(c,profile)}}
    TextButton(onClick={expanded=!expanded}){Text("Independent qualification authorities")}
    if(!expanded)return
    Text("Choose the evaluator authorized to certify this intelligence. Check its namespace and public key against the evaluator's independently supplied identity. Enrollment grants qualification trust for $profile.")
    OutlinedTextField(issuer,{issuer=it},label={Text("Evaluator namespace")},singleLine=true,enabled=!busy)
    OutlinedTextField(key,{key=it},label={Text("Ed25519 public key · 64 hexadecimal characters")},singleLine=true,enabled=!busy)
    fun change(namespace:String,publicKey:String,revoke:Boolean){scope.launch{
        busy=true;message=""
        try{
            withContext(Dispatchers.IO){NexusIntegratedExecutables.evaluator(c,profile,namespace.trim(),publicKey.trim().lowercase(),revoke)}
            trust=withContext(Dispatchers.IO){NexusIntegratedExecutables.evaluatorTrust(c,profile)}
            message=if(revoke)"Evaluator key revoked for subsequent qualification." else "Evaluator key enrolled for independent qualification."
        }catch(cancel:CancellationException){throw cancel}
        catch(problem:Exception){message=problem.message?:"Evaluator authority could not be updated"}
        finally{busy=false}
    }}
    Button(enabled=!busy&&issuer.isNotBlank()&&key.isNotBlank(),onClick={change(issuer,key,false)}){Text("Trust this independent evaluator")}
    trust?.optJSONObject("trustedKeys")?.let{keys->
        for(namespace in keys.keys()){
            val entries=keys.getJSONArray(namespace)
            for(i in 0 until entries.length()){
                val value=entries.getString(i)
                Text(namespace+"\n"+value)
                TextButton(enabled=!busy,onClick={change(namespace,value,true)}){Text("Revoke evaluator key")}
            }
        }
    }
    if(message.isNotEmpty())Text(message)
}
