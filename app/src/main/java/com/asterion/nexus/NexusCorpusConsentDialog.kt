package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.openlocal.office.core.FgTeraboxClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Collection authorization is an independent, foreground owner decision.
 * The remote caller cannot open this dialog or silently widen its permissions. */
@Composable
internal fun NexusCorpusConsentDialog(partner:NexusPartnerBridge.Partner,onClose:()->Unit){
    val c=LocalContext.current.applicationContext
    val job=rememberCoroutineScope()
    var scopes by remember{mutableStateOf<List<NexusCorpusConsent.Scope>>(emptyList())}
    var accounts by remember{mutableStateOf<List<Pair<String,String>>>(emptyList())}
    var collections by remember{mutableStateOf<List<String>>(emptyList())}
    var kind by remember{mutableStateOf("registry-collection")}
    var account by remember{mutableStateOf("")}
    var root by remember{mutableStateOf("")}
    var purposes by remember{mutableStateOf("train_owned_candidate")}
    var knowledge by remember{mutableStateOf(false)}
    var confirmed by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var writeToken by remember{mutableStateOf<String?>(null)}
    var writeConfirm by remember{mutableStateOf(false)}
    suspend fun reload(){
        val data=withContext(Dispatchers.IO){
            Triple(NexusCorpusConsent.scopes(c,partner),
                FgTeraboxClient.accounts(c).map{it.scope to it.label},
                NexusRegistry(c).corpusCollectionIds())
        }
        scopes=data.first;accounts=data.second;collections=data.third
        writeToken=withContext(Dispatchers.IO){NexusCorpusConsent.canonicalTagToken(c,partner)}
    }
    fun execute(block:()->Unit){job.launch{
        busy=true;message=""
        runCatching{withContext(Dispatchers.IO){block()};reload()}
            .onFailure{message=it.message?:"Collection permission operation failed"}
        busy=false
    }}
    LaunchedEffect(partner.pkg){busy=true;runCatching{reload()}.onFailure{message=it.message?:"Unable to load collections"};busy=false}
    AlertDialog(onDismissRequest={if(!busy)onClose()},title={Text("Authorized collections")},
        text={
            LazyColumn(Modifier.heightIn(max=520.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                item{Text(partner.label+" · "+partner.pkg,style=MaterialTheme.typography.titleSmall)}
                item{Text("Grant read-only access to a specific collection for up to 30 days. Original leases are renewable while approval remains valid. Canonical knowledge is a separate permission. Canonical tag writes require their own explicit approval.")}
                items(scopes,key={it.id}){s->
                    Card{Column(Modifier.padding(8.dp)){
                        Text(s.kind+" · "+s.root)
                        Text(s.purposes.joinToString()+if(s.canonicalRead)" · canonical read" else "")
                        Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(s.expires)))
                        TextButton(onClick={execute{NexusCorpusConsent.revoke(c,partner,s.id)}},enabled=!busy){Text("Revoke")}
                    }}
                }
                item{
                    HorizontalDivider()
                    Text("Separate canonical tag write permission",style=MaterialTheme.typography.titleSmall)
                    Text("Allows this certificate to add or rename Fusion tags and add aliases in existing families for 24 hours. No character, series, rating, deletion or retirement authority is included.")
                    if(writeToken!=null){
                        Text("Grant active. Configure the token in the specialist's owner authorization setting.")
                        TextButton(onClick={
                            val clipboard=c.getSystemService(android.content.ClipboardManager::class.java)
                            val clip=android.content.ClipData.newPlainText("Nexus canonical authorization",writeToken)
                            if(android.os.Build.VERSION.SDK_INT>=33)clip.description.extras=android.os.PersistableBundle().apply{putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE,true)}
                            clipboard.setPrimaryClip(clip)
                        },enabled=!busy){Text("Copy authorization token")}
                        TextButton(onClick={execute{NexusCorpusConsent.revokeCanonicalTags(c,partner)}},enabled=!busy){Text("Revoke tag write permission")}
                    }else{
                        Row{Checkbox(checked=writeConfirm,onCheckedChange={writeConfirm=it});Text("Explicitly approve these canonical effects",Modifier.padding(top=12.dp))}
                        TextButton(enabled=!busy&&writeConfirm,onClick={writeConfirm=false;execute{NexusCorpusConsent.approveCanonicalTags(c,partner)}}){Text("Authorize tag writes")}
                    }
                }
                item{HorizontalDivider();Text("New collection permission",style=MaterialTheme.typography.titleSmall)}
                item{Row{
                    FilterChip(selected=kind=="registry-collection",onClick={kind="registry-collection";root="";account="";confirmed=false},label={Text("Nexus")})
                    Spacer(Modifier.width(6.dp))
                    FilterChip(selected=kind=="terabox",onClick={kind="terabox";root="";account="";confirmed=false},label={Text("TeraBox")})
                }}
                if(kind=="registry-collection"){
                    if(collections.isEmpty())item{Text("No existing registry collections found.")}
                    items(collections){id->Row{
                        RadioButton(selected=root==id,onClick={root=id;confirmed=false})
                        Text(id,Modifier.padding(top=12.dp))
                    }}
                }else{
                    if(accounts.isEmpty())item{Text("No connected TeraBox accounts.")}
                    items(accounts){a->Row{
                        RadioButton(selected=account==a.first,onClick={account=a.first;confirmed=false})
                        Text(a.second,Modifier.padding(top=12.dp))
                    }}
                    item{OutlinedTextField(value=root,onValueChange={root=it;confirmed=false},label={Text("Exact folder path")},placeholder={Text("/SelectedFolder")},singleLine=true)}
                }
                item{OutlinedTextField(value=purposes,onValueChange={purposes=it;confirmed=false},label={Text("Allowed purposes (comma-separated)")})}
                item{Row{Checkbox(checked=knowledge,onCheckedChange={knowledge=it;confirmed=false});Text("Allow reading canonical Fusion knowledge",Modifier.padding(top=12.dp))}}
                item{Row{Checkbox(checked=confirmed,onCheckedChange={confirmed=it});Text("Approve access to the selected scope",Modifier.padding(top=12.dp))}}
                if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
                if(message.isNotEmpty())item{Text(message,color=MaterialTheme.colorScheme.error)}
            }
        },
        confirmButton={TextButton(enabled=!busy&&confirmed&&root.isNotBlank()&&(kind!="terabox"||account.isNotBlank()),
            onClick={
                val selectedKind=kind;val selectedAccount=account;val selectedRoot=root
                val selectedPurposes=purposes.split(',').map{it.trim()}.filter{it.isNotEmpty()}
                val selectedKnowledge=knowledge;confirmed=false
                execute{NexusCorpusConsent.authorize(c,partner,selectedKind,selectedAccount,selectedRoot,selectedPurposes,selectedKnowledge)}
            }){Text("Authorize")}},
        dismissButton={TextButton(enabled=!busy,onClick=onClose){Text("Done")}})
}
