package com.asterion.nexus

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A private shelf of signed physical editions. No incoming Intent, saved
 * instance state or selected package can restore a write or evaluation grant. */
class NexusFirstFilesActivity:ComponentActivity(){
    companion object {
        private const val FIRST_CHARACTER = "nexus.first-file.independent-character"
        /** Opens a review, not a grant. No key, plan or target path crosses this intent. */
        internal fun firstCharacter(c:android.content.Context)=Intent(c,NexusFirstFilesActivity::class.java)
            .putExtra(FIRST_CHARACTER,true)
        private const val ROLE = "nexus.first-edition.role"
        private const val CREATIVE = "nexus.first-edition.creative-only"
        internal fun forCreativeExecutable(c:android.content.Context,profile:String):Intent{
            require(profile in NexusAstraCreatorChoices.executables)
            return forExecutable(c,profile).putExtra(CREATIVE,true)
        }
        /** Selection only. Never transfer a source URI, key or authorization. */
        fun forExecutable(c: android.content.Context, profile: String): Intent {
            require(profile in NexusExecutableStream.roles)
            return Intent(c, NexusFirstFilesActivity::class.java).putExtra(ROLE, profile)
        }
    }

    private var running:CancellationSignal?=null
    // Same role names and order as the pinned Files derivatives schema.
    private val roles=listOf("Character","Methodology","Theme","Art Style","Artist","Motion","Identification Taxonomy",
        "Anime Image Generation","Realistic Image Generation","3D Generation","Animation","Sound","Voice","Writing",
        "Identification","File Creator")
    private fun label(profile:String)=profile+" · "+roles[NexusFirstPlan.profiles.indexOf(profile)]
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        // Old Android task restoration may still carry an ordinary creation
        // intent from before the benchmark/production routes were separated.
        // Never put that action back behind the ordered benchmark roster.
        if(intent.getBooleanExtra(FIRST_CHARACTER,false)){
            startActivity(NexusKnowledgeCreationActivity.directAuthor(this,"K01","","character"));finish();return
        }
        if(intent.getBooleanExtra(CREATIVE,false)){
            val profile=intent.getStringExtra(ROLE)?.takeIf{it in NexusAstraCreatorChoices.executables}
            if(profile==null){finish();return}
            setContent{NexusSkin{OrdinaryRestoration(profile)}};return
        }
        setContent{NexusSkin{Editions()}}
    }
    @Composable private fun OrdinaryRestoration(profile:String){
        var generation by remember{mutableIntStateOf(0)}
        var problem by remember{mutableStateOf("")}
        var waiting by remember{mutableStateOf(true)}
        LaunchedEffect(profile,generation){
            val signal=CancellationSignal();running=signal;waiting=true;problem=""
            try{
                val ready=withContext(Dispatchers.IO){NexusExecutableInitialReadiness.prepare(applicationContext,profile,signal)}
                val revision=ready.revision
                val target=if(revision==null)NexusExecutableLearningActivity.training(this@NexusFirstFilesActivity,profile,null)
                    else Intent(this@NexusFirstFilesActivity,NexusNativeAsterionActivity::class.java).setData(NexusPrivateReviewSource.uri(this@NexusFirstFilesActivity,revision.binding))
                startActivity(target);finish()
            }catch(cancel:CancellationException){signal.cancel();throw cancel}
            catch(e:Exception){problem=e.message?:"Unable to reopen the exact learned edition."}
            catch(_:LinkageError){problem="The matching native runtime is not available."}
            finally{if(running===signal)running=null;waiting=false}
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={running?.cancel();finish()}){Text("‹  Back")}
            Text("Open $profile",style=MaterialTheme.typography.titleLarge)
            if(waiting)LinearProgressIndicator(Modifier.fillMaxWidth())else{
                Text(problem);TextButton(onClick={generation++}){Text("Retry")}
            }
        }
    }
    override fun onStop(){running?.cancel();super.onStop()}
    override fun onDestroy(){running?.cancel();super.onDestroy()}

    @Composable private fun Editions(){
        val scope=rememberCoroutineScope()
        val firstCharacter=intent.getBooleanExtra(FIRST_CHARACTER,false)
        val creativeOnly=intent.getBooleanExtra(CREATIVE,false)
        var entries by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        var characterSearch by rememberSaveable{mutableStateOf("")}
        val characterFilter=remember(characterSearch){NexusResultIndex.Filter(profile="K01",knowledgeOnly=true,query=characterSearch)}
        var characterCursor by rememberResultCursor(characterFilter)
        val cursor=characterCursor
        var characterRefresh by remember{mutableIntStateOf(0)}
        var characterPage by remember(characterFilter,cursor,characterRefresh){mutableStateOf<NexusResultIndex.Page?>(null)}
        var savedCharacters by remember(characterFilter,cursor,characterRefresh){mutableStateOf<List<JSONObject>>(emptyList())}
        var characterError by remember(characterFilter,cursor,characterRefresh){mutableStateOf(false)}
        var loaded by remember{mutableStateOf(false)}
        var generation by remember{mutableLongStateOf(0L)}
        var genesis by rememberSaveable{mutableStateOf(intent.getStringExtra(ROLE)?.takeIf { it in NexusExecutableStream.roles })}
        // Saved state contains only the read-only, exact edition address. A grant,
        // signer, pending approval or destination must be chosen again after recreation.
        var editionAddress by rememberSaveable{mutableStateOf<String?>(null)}
        val exact=remember(editionAddress){editionAddress?.let{
            try{NexusPrivateReviewSource.parse(applicationContext,Uri.parse(it)).takeIf{pin->pin.kind=="first"}}
            catch(_:Exception){null}
        }}
        val selected=exact?.key
        fun selectEdition(pin:NexusPrivateReviewSource.Binding?){
            editionAddress=pin?.let{NexusPrivateReviewSource.uri(applicationContext,it).toString()}
        }
        var editing by remember{mutableStateOf(false)}
        var approvalDetails by remember{mutableStateOf(false)}
        var busy by remember{mutableStateOf(false)}
        var message by remember{mutableStateOf("")}
        var grant by remember{mutableStateOf<Uri?>(null)}
        var lowering by remember{mutableStateOf<Uri?>(null)}
        var plan by remember{mutableStateOf<NexusFirstPlan.Plan?>(null)}
        var recovery by remember{mutableStateOf(false)}
        var chunks by remember{mutableStateOf<Uri?>(null)}
        var signer by remember{mutableStateOf<Uri?>(null)}
        var confirm by remember{mutableStateOf(false)}
        var destination by remember{mutableStateOf<JSONObject?>(null)}
        val inputs=remember{mutableSetOf<Uri>()}
        fun closePlan(){
            editing=false;approvalDetails=false;grant=null;lowering=null;plan=null;chunks=null;signer=null;confirm=false;recovery=false
        }
        fun refresh()=scope.launch{
            val version=++generation
            if(firstCharacter)characterRefresh++
            try {
                val (rows,warning)=withContext(Dispatchers.IO){
                    var unavailable=false
                    fun scan(block:()->List<JSONObject>)=try{block()}
                        catch(cancel:CancellationException){throw cancel}
                        catch(_:Exception){unavailable=true;emptyList()}
                    val first=scan{NexusFirstFiles.entries(applicationContext)}
                    first to unavailable
                }
                if(version==generation){entries=rows;loaded=true
                    if(warning&&message.isBlank())message="Some retained Character files could not be checked; the originals are untouched."}
            } catch(e:CancellationException){throw e}
            catch(_:Exception){if(version==generation)message="Private first editions unavailable"}
        }
        val attached = genesis
        if (attached != null) {
            NexusFirstGenesisPage(attached.takeIf { it.isNotEmpty() }, protect = { inputs.add(it) },creativeOnly=creativeOnly) { pin ->
                genesis = null
                selectEdition(pin)
                message = ""
                generation++
                loaded = false
                entries = emptyList()
            }
            return
        }
        val lifecycle=LocalLifecycleOwner.current.lifecycle
        if(firstCharacter)DisposableEffect(lifecycle){
            // File Creator may publish while this shelf is behind its child.
            // Reload the actual selected revisions on return, not saved UI rows.
            val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_RESUME)refresh()}
            lifecycle.addObserver(observer)
            onDispose{lifecycle.removeObserver(observer)}
        }else LaunchedEffect(Unit){refresh()}
        LaunchedEffect(firstCharacter,characterFilter,cursor,characterRefresh){
            if(!firstCharacter)return@LaunchedEffect
            try{
                // Use the ordinary durable result index and its bounded
                // revision pages. Never load every Character receipt merely
                // to open File Creator, and never search only the visible page.
                val (page,rows)=runInterruptible(Dispatchers.IO){
                    val found=NexusResultIndex.page(applicationContext,characterFilter,cursor,8)
                    var partial=found.incomplete
                    val actual=found.items.mapNotNull{item->
                        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                        try{NexusKnowledgeFiles.reviewRow(applicationContext,item.ref)}
                        catch(stop:java.io.InterruptedIOException){throw stop}
                        catch(_:Exception){partial=true;null}
                    }
                    found.copy(incomplete=partial) to actual
                }
                characterPage=page;savedCharacters=rows
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){characterError=true}
        }
        fun work(action:suspend(CancellationSignal)->Unit){
            if(busy)return
            busy=true;message=""
            val signal=CancellationSignal();running=signal
            scope.launch{
                try{action(signal)}
                catch(e:CancellationException){throw e}
                catch(e:Exception){message=e.message?:"First-file operation stopped. Reopen retained work before retrying."}
                finally{if(running===signal)running=null;busy=false;refresh()}
            }
        }
        fun reviewPlan(){
            plan=null;chunks=null;signer=null;recovery=false;message=""
            val g=grant?:return
            val l=lowering?:return
            work{s->
                val result=withContext(Dispatchers.IO){
                    val next=NexusFirstFiles.readPlan(applicationContext,g,l,s)
                    require(!firstCharacter || next.profile=="K01"){"This first-use approval must be for Character (K01)."}
                    next to NexusFirstFiles.recovering(applicationContext,next)
                }
                plan=result.first;recovery=result.second
            }
        }
        val pickGrant=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){u->
            if(u!=null&&!busy&&editing){inputs.add(u);grant=u;reviewPlan()}
        }
        val pickPlan=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){u->
            if(u!=null&&!busy&&editing){inputs.add(u);lowering=u;reviewPlan()}
        }
        val pickChunks=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){u->
            if(u!=null&&!busy&&editing){inputs.add(u);chunks=u}
        }
        val pickKey=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){u->
            if(u!=null&&!busy&&editing){inputs.add(u);signer=u}
        }
        fun export(uri:Uri?,resume:Boolean){
            val row=destination?:return
            destination=null
            if(uri==null||busy||exact==null||exact!=NexusFirstFiles.binding(row))return
            val protected=inputs.toList()
            work{s->
                val b=NexusFirstFiles.binding(row)
                withContext(Dispatchers.IO){
                    val file=NexusPrivateReviewSource.file(applicationContext,b)
                    NexusVerifiedNativeExport.copy(applicationContext,file,b.bytes,b.sha,uri,protected,s,
                        "private-first:"+b.key+":"+b.revision,resume)
                }
                message="Export reopened • "+b.bytes+" bytes • SHA-256 matches"
            }
        }
        val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){export(it,false)}
        val resume=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){export(it,true)}
        fun back(){
            if(busy)running?.cancel()
            else if(editing){closePlan();message=""}
            else if(editionAddress!=null){selectEdition(null);message=""}
            else finish()
        }
        BackHandler{back()}
        val visible=if(firstCharacter)entries.filter{!it.optBoolean("incomplete")&&it.optString("profile")=="K01"}
            else if(creativeOnly)entries.filter{it.optString("profile") in NexusAstraCreatorChoices.executables}else entries
        val current=visible.firstOrNull{it.optString("key")==selected&&!it.optBoolean("incomplete") &&
            NexusFirstFiles.binding(it) == exact}
        val any=arrayOf("*/*")
        val position=rememberLazyListState()
        LaunchedEffect(editing,selected){position.scrollToItem(0)}
        Surface(Modifier.fillMaxSize()){
            LazyColumn(Modifier.fillMaxSize().safeDrawingPadding().imePadding(),state=position,
                contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                item{
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        TextButton(onClick={back()}){Text(if(busy)"Stop at boundary" else if(editing||selected!=null)"First editions" else "Files")}
                        if(!editing&&!firstCharacter&&!creativeOnly)TextButton(enabled=!busy,onClick={
                            startActivity(Intent(this@NexusFirstFilesActivity,NexusInitialBaselinesActivity::class.java))
                        }){Text("Baselines & benchmark")}
                    }
                    Text(when{
                        firstCharacter&&current!=null->"Saved Character"
                        firstCharacter&&editing->"Review first-file approval"
                        firstCharacter->"Create your first Character"
                        editing->"Prepare an edition"
                        current!=null->label(current.getString("profile"))
                        else->"First editions"
                    },style=MaterialTheme.typography.headlineSmall)
                    if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                    if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodyMedium)
                }
                if(editing){
                    item{
                        Text(if(firstCharacter)"Choose the independent approval and the matching Character plan. No existing Asterion file is required."
                            else "Select the owner’s grant separately from the signed operative plan. Neither is an Asterion file.")
                        OutlinedButton(enabled=!busy,onClick={pickGrant.launch(any)}){Text(if(grant==null)"Choose owner grant" else "Replace owner grant")}
                        OutlinedButton(enabled=!busy,onClick={pickPlan.launch(any)}){Text(if(lowering==null)"Choose signed plan" else "Replace signed plan")}
                    }
                    val ready=plan
                    if(ready!=null){
                        if(firstCharacter)item{
                            Text("The approval and plan match Character.")
                            TextButton(enabled=!busy,onClick={approvalDetails=!approvalDetails}){
                                Text(if(approvalDetails)"Hide verification details" else "Verification details")
                            }
                        }
                        if(!firstCharacter||approvalDetails)item{
                            Card(Modifier.fillMaxWidth()){
                                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                                    Text(label(ready.profile),style=MaterialTheme.typography.titleMedium)
                                    Text("Edition "+(NexusFirstPlan.profiles.indexOf(ready.profile)+1)+" of 16 · "+ready.operations+" declared operations")
                                    val actions=ready.payload.getJSONObject("records").getJSONObject("objects")
                                        .getJSONObject(ready.objectId).getJSONObject("payload").getJSONObject("operations")
                                    Text(actions.keys().asSequence().take(3).joinToString(" · "){it.take(80)},
                                        style=MaterialTheme.typography.bodySmall,maxLines=3)
                                    Text("Signer namespace · "+ready.namespace)
                                    Text("Input "+ready.sourceBytes+" bytes · private limit "+ready.maximum+" bytes")
                                    Pin("Operator public key pin",ready.operator)
                                    Pin("Signed plan",ready.planSha)
                                    ready.previous?.let{prior->
                                        Pin("Previous · "+prior.getString("profile"),prior.getString("revision"))
                                        Text("Prior roster ceiling · "+ready.priorLimit+" bytes")
                                    }
                                    ready.proof?.let{proof->Pin("Independent D23 trial · K06",
                                        proof.getJSONObject("seedObservation").getString("observedSeedDigest"))}
                                    Pin("Package signing public key",ready.admission.trust.getJSONObject("trustedKeys").getJSONArray(ready.namespace).getString(0))
                                    Text("Authority epoch "+ready.epoch+" · "+ready.admission.resources.getLong("memory_bytes")+" bytes of native memory")
                                }
                            }
                        }
                        item{
                            if(recovery)Text("A private commit survives. Reopen the exact signed bytes without writing a replacement.")
                            else{
                                OutlinedButton(enabled=!busy,onClick={pickChunks.launch(any)}){Text(if(chunks==null)"Choose original chunk pack" else "Replace chunk pack")}
                                OutlinedButton(enabled=!busy,onClick={pickKey.launch(any)}){Text(if(signer==null)"Choose signing capability" else "Replace signing capability")}
                            }
                            Button(enabled=!busy&&(recovery||chunks!=null&&signer!=null),onClick={confirm=true}){
                                Text(if(recovery)"Review recovery" else "Review private creation")
                            }
                        }
                    }
                }else if(current!=null){
                    item{
                        Text("Private · unpublished · quality not evaluated")
                        if(!firstCharacter){
                            Text(current.getString("namespace"))
                            Text(current.getLong("bytes").toString()+" bytes · "+current.getInt("operations")+" operations")
                        }
                        Button(enabled=!busy,onClick={
                            NexusPrivateReviewSource.launch(this@NexusFirstFilesActivity,NexusFirstFiles.binding(current),current.getJSONObject("trust"))
                        }){Text(if(firstCharacter)"Open Character" else "Inspect signed contents")}
                        OutlinedButton(enabled=!busy,onClick={
                            destination=current
                            save.launch(current.getString("profile")+"-"+current.getString("revision").take(16)+".asterion")
                        }){Text("Export verified copy")}
                        TextButton(enabled=!busy,onClick={destination=current;resume.launch(any)}){Text("Resume interrupted export")}
                    }
                    if(!firstCharacter)item{
                        val binding=current.getJSONObject("binding")
                        Card(Modifier.fillMaxWidth()){
                            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                                Text("First physical and logical revision",style=MaterialTheme.typography.titleSmall)
                                Pin("Revision",current.getString("revision"))
                                Pin("File SHA-256",current.getString("sha256"))
                                Pin("Signed manifest",current.getString("manifestChunk"))
                                Pin("Roster row for the next owner grant",NexusFirstOrder.portable(current).toString())
                                current.optJSONObject("seedObservation")?.let{proof->Pin("Independent pre-Creator observation",proof.toString(2))}
                                Pin("Closure",current.getString("closureDigest"))
                                Pin("Signed operator plan",binding.getString("planSha256"))
                                if (binding.has("genesisSha256"))
                                    Pin("Attached acquisition binding", binding.getString("genesisSha256"))
                                Pin("Authority",binding.getString("publicTrustSha256"))
                                if(current.optBoolean("nativeReceiptObserved")&&!current.isNull("budget"))
                                    Pin("Construction budget receipt",current.getJSONObject("budget").toString(2))
                                else Text("Recovered from signed bytes · original construction meter unavailable")
                            }
                        }
                    }
                }else{
                    item{
                        if (editionAddress != null && loaded) Text("This exact first edition is no longer indexed. No other revision was opened.")
                        if(firstCharacter){
                            Text("Create and save an independent Character with E09. Identification registration follows afterward.")
                            Button(enabled=!busy,onClick={
                                startActivity(Intent(this@NexusFirstFilesActivity,NexusNativeAcquisitionActivity::class.java)
                                    .putExtra(NexusNativeAcquisitionActivity.EXTRA_PRIVATE_CHARACTER,true))
                            }){Text("Create Character with E09")}
                            OutlinedButton(enabled=!busy,onClick={
                                startActivity(NexusNativeResearchActivity.characterReferences(this@NexusFirstFilesActivity))
                            }){Text("Find Character references")}
                            Text("Search by name and series when you need more original references.")
                            OutlinedTextField(value=characterSearch,onValueChange={characterSearch=it},
                                modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Find by name, alias, series or ID")})
                            when{
                                characterError->Text("Saved Character references could not be opened.",color=MaterialTheme.colorScheme.error)
                                characterPage==null->LinearProgressIndicator(Modifier.fillMaxWidth())
                                characterPage?.incomplete==true->Text("Some retained references could not be verified.",color=MaterialTheme.colorScheme.error)
                                savedCharacters.isEmpty()->Text(if(characterSearch.isBlank())"No saved Character revisions." else "No matching Character revisions.")
                            }
                            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                                characterPage?.previous?.let{previous->TextButton(enabled=!busy,onClick={characterCursor=previous}){Text("Newer")}}
                                characterPage?.next?.let{next->TextButton(enabled=!busy,onClick={characterCursor=next}){Text("Older")}}
                                TextButton(enabled=!busy,onClick={characterCursor=null;characterRefresh++}){Text("Refresh") }
                            }
                            TextButton(enabled=!busy,onClick={
                                startActivity(Intent(this@NexusFirstFilesActivity,NexusNativeAcquisitionActivity::class.java)
                                    .putExtra(NexusNativeAcquisitionActivity.EXTRA_RESEARCH_ONLY,true))
                            }){Text("Retained Character research and construction")}
                            TextButton(enabled=!busy,onClick={
                                startActivity(NexusExecutableResultsActivity.characterHistory(this@NexusFirstFilesActivity))
                            }){Text("All Character revisions")}
                            OutlinedButton(enabled=!busy,onClick={selectEdition(null);editing=true;message=""}){
                                Text("Use an existing first-file approval")
                            }
                        }else{
                            Text("Private originals, before further learning. A benchmark needs its own independent inputs and authorization.")
                            Button(enabled=!busy,onClick={generation++;selectEdition(null);genesis="";message=""}){
                                Text("Create from a full acquisition")
                            }
                            if(!creativeOnly){
                                OutlinedButton(enabled=!busy,onClick={selectEdition(null);editing=true;message=""}){Text("Create from signed plan")}
                                OutlinedButton(enabled=!busy,onClick={
                                    startActivity(Intent(this@NexusFirstFilesActivity,NexusExecutablePackActivity::class.java))
                                }){Text("Import or open an Executable pack")}
                            }
                        }
                    }
                    if(firstCharacter)items(savedCharacters,key={"knowledge:"+NexusKnowledgeFiles.binding(it).namespace+":"+NexusKnowledgeFiles.binding(it).sha}){row->
                        val pin=NexusKnowledgeFiles.binding(row)
                        Card(Modifier.fillMaxWidth().clickable(enabled=!busy){
                            work{signal->
                                signal.throwIfCanceled()
                                val intent=withContext(Dispatchers.IO){NexusKnowledgeFiles.opening(applicationContext,row)}
                                signal.throwIfCanceled();startActivity(intent)
                            }
                        }){
                            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                Text(NexusCharacterReceipt.name(row),style=MaterialTheme.typography.titleMedium)
                                NexusCharacterReceipt.seriesLabel(row)?.let{Text("Series $it",style=MaterialTheme.typography.bodySmall)}
                                NexusCharacterReceipt.identity(row)?.let{Text("Identity $it",style=MaterialTheme.typography.bodySmall)}
                                NexusCharacterReceipt.aliasPreview(row)?.let{Text(it,maxLines=2,style=MaterialTheme.typography.bodySmall)}
                                Text(NexusCharacterReceipt.status(row).description)
                                if(row.optJSONObject("identificationRegistration")?.optString("state")=="pending-k07-association")
                                    Text("Identification registration pending",style=MaterialTheme.typography.bodySmall)
                                Text(when{row.optBoolean("selectionUnavailable")->"Current selection unavailable";row.optBoolean("selected")->"Selected revision";else->"Historical revision"},style=MaterialTheme.typography.bodySmall)
                                NexusCharacterReceipt.missingCount(row)?.takeIf{it>0}?.let{Text("$it outstanding evidence obligations",style=MaterialTheme.typography.bodySmall)}
                                Text(Formatter.formatFileSize(this@NexusFirstFilesActivity,pin.bytes)+" · revision "+pin.revision.take(16))
                                TextButton(enabled=!busy,onClick={
                                    startActivity(NexusCharacterFactsActivity.intent(this@NexusFirstFilesActivity,row))
                                }){Text("Inspect identity facts")}
                                TextButton(enabled=!busy,onClick={
                                    startActivity(NexusKnowledgeQuestionsActivity.intent(this@NexusFirstFilesActivity,pin))
                                }){Text("Ask Knowledge")}
                                NexusKnowledgeRatingButton(applicationContext,pin,!busy)
                            }
                        }
                    }
                    items(visible,key={it.getString("key")}){row->
                        val incomplete=row.optBoolean("incomplete")
                        Card(Modifier.fillMaxWidth().clickable(enabled=!busy){
                            message=""
                            if(incomplete){selectEdition(null);editing=true}else selectEdition(NexusFirstFiles.binding(row))
                        }){
                            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                if(incomplete){
                                    Text("Receipt unavailable · "+row.getString("key").take(12))
                                    Text("For a full acquisition, reopen that run above. For a signed plan, tap here and reselect the exact grant and plan. The file is untouched.")
                                }else{
                                    val profile=row.getString("profile")
                                    Text(if(firstCharacter)"Character" else label(profile),style=MaterialTheme.typography.titleMedium)
                                    if(!firstCharacter){
                                        Text(row.getInt("operations").toString()+" operations · unpublished",style=MaterialTheme.typography.bodySmall)
                                        Text(row.getString("namespace"))
                                    }
                                    Text(Formatter.formatFileSize(this@NexusFirstFilesActivity,row.getLong("bytes"))+
                                        " · revision "+row.getString("revision").take(16)+" · private")
                                }
                            }
                        }
                    }
                }
            }
        }
        if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text(if(recovery)"Recover this exact edition?" else "Create one signed private file?")},
            text={Text("Authorize only this plan’s private construction and independent structural reopening. "+
                "No publication, canonical write, acquisition, training or benchmark is included.")},
            dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}},
            confirmButton={Button(onClick={
                confirm=false
                val next=checkNotNull(plan);val g=checkNotNull(grant);val l=checkNotNull(lowering)
                require(!firstCharacter || next.profile=="K01")
                val source=chunks;val capability=signer
                work{s->
                    val row=withContext(Dispatchers.IO){NexusFirstFiles.create(applicationContext,next,g,l,source,capability,s)}
                    closePlan();selectEdition(NexusFirstFiles.binding(row))
                }
            }){Text(if(recovery)"Recover" else "Create privately")}})
    }
    @Composable private fun Pin(label:String,value:String){
        Text(label,style=MaterialTheme.typography.labelMedium)
        SelectionContainer{Text(value,style=MaterialTheme.typography.bodySmall,fontFamily=FontFamily.Monospace)}
    }
}
