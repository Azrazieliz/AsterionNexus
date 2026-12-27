package com.asterion.nexus

import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import org.json.JSONObject

/** Owner-controlled native migration. Staging, independent review and
 * the one-shot signed authority transition are separate decisions. */
class NexusNativeMigrationActivity:ComponentActivity(){
    private var running:CancellationSignal?=null
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        setContent{NexusSkin{MigrationPane()}}
    }
    override fun onStop(){running?.cancel();super.onStop()}
    override fun onDestroy(){running?.cancel();super.onDestroy()}
    @Composable private fun MigrationPane(){
        val scope=rememberCoroutineScope()
        var grant by remember{mutableStateOf<NexusNativeMigration.Grant?>(null)}
        var grantSource by remember{mutableStateOf<Uri?>(null)}
        var key by remember{mutableStateOf<Uri?>(null)}
        var archive by remember{mutableStateOf<Uri?>(null)}
        var local by remember{mutableStateOf<File?>(null)}
        var files by remember{mutableStateOf<List<File>>(emptyList())}
        var member by remember{mutableStateOf("")}
        var authorized by remember{mutableStateOf(false)}
        var confirmation by remember{mutableStateOf(false)}
        var rejection by remember{mutableStateOf(false)}
        var continueStage by remember{mutableStateOf<String?>(null)}
        var busy by remember{mutableStateOf(false)}
        var message by remember{mutableStateOf("")}
        var status by remember{mutableStateOf<JSONObject?>(null)}
        var comparison by remember{mutableStateOf<JSONObject?>(null)}
        var installedEvidence by remember{mutableStateOf<JSONObject?>(null)}
        var installedVerification by remember{mutableStateOf<JSONObject?>(null)}
        var fieldPage by remember{mutableStateOf<JSONObject?>(null)}
        var auditMember by remember{mutableStateOf("")}
        var characterIntake by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        var intakePosition by remember{mutableIntStateOf(0)}
        var verifiedIntake by remember{mutableStateOf<JSONObject?>(null)}
        var intakeSeries by remember{mutableStateOf("")}
        var intakePreview by remember{mutableStateOf<JSONObject?>(null)}
        var livingFamilies by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        var family by remember{mutableStateOf("")}
        var familyMenu by remember{mutableStateOf(false)}
        var newTag by remember{mutableStateOf("")}
        var attributeCharacter by remember{mutableStateOf("")}
        var refineTagId by remember{mutableStateOf("")}
        var refineBroader by remember{mutableStateOf("")}
        var refineTag by remember{mutableStateOf<JSONObject?>(null)}
        var attributeTerms by remember{mutableStateOf("")}
        var tagDefinition by remember{mutableStateOf("")}
        var tagAliases by remember{mutableStateOf("")}
        var tagBroader by remember{mutableStateOf("")}
        // Imported text is only an editable draft. Preserve exact lists
        // including comma-containing aliases until the owner edits them.
        var importedAliases by remember{mutableStateOf<List<String>?>(null)}
        var importedBroader by remember{mutableStateOf<List<String>?>(null)}

        var watchedSeries by remember{mutableStateOf("")}
        var sourceItem by remember{mutableStateOf("")}
        var watchHours by remember{mutableStateOf("24")}
        var autoRoster by remember{mutableStateOf(NexusK07RosterWatch.automatic(applicationContext))}
        var watchRows by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        val auditCorrections=remember{mutableStateMapOf<String,Uri>()}
        fun run(action:suspend(CancellationSignal)->Unit){
            if(busy)return
            busy=true;message=""
            val signal=CancellationSignal();running=signal
            scope.launch{
                try{action(signal)}
                catch(e:Exception){message=e.message?:"Native migration interrupted. Read the current signed status before retrying."}
                finally{if(running===signal)running=null;busy=false}
            }
        }
        var creatorDraftPending by remember{mutableStateOf(intent.hasExtra("creatorDraftFamily"))}
        suspend fun prefillCreatorDraft(signal:CancellationSignal){
            if(!creatorDraftPending)return
            creatorDraftPending=false
            val code=intent.getStringExtra("creatorDraftFamily")?:return
                val prepared=withContext(Dispatchers.IO){
                    val offered=NexusCreatorTaxonomyDraft.families(applicationContext,signal).singleOrNull{it.code==code&&
                        it.pin.namespace==intent.getStringExtra("creatorDraftNamespace")&&it.pin.revision==intent.getStringExtra("creatorDraftRevision")&&
                        it.pin.sha==intent.getStringExtra("creatorDraftSha256")}
                        ?:error("The draft's exact Identification family revision changed. Draft again against the current index.")
                    val opening=NexusK07LivingIndex.opening(applicationContext,signal)
                    require(opening.grant.namespace==offered.pin.namespace)
                    val response=NexusK07LivingIndex.request(applicationContext,opening,JSONObject().put("operation","families"),signal)
                    require(response.getString("revision")==offered.pin.revision)
                    val rows=response.getJSONArray("entries")
                    val actual=(0 until rows.length()).map(rows::getJSONObject).filter{
                        it.optString("state")=="active"&&it.optJSONObject("definition")?.optString("kind")=="tag"
                    }
                    require(actual.any{it.optString("canonicalNamespace")==offered.code})
                    actual
                }
                livingFamilies=prepared;family=code
                newTag=intent.getStringExtra("creatorDraftName").orEmpty()
                tagDefinition=intent.getStringExtra("creatorDraftDefinition").orEmpty()
                importedAliases=intent.getStringArrayListExtra("creatorDraftAliases")?.toList().orEmpty()
                importedBroader=intent.getStringArrayListExtra("creatorDraftBroader")?.toList().orEmpty()
                tagAliases=importedAliases.orEmpty().joinToString(", ");tagBroader=importedBroader.orEmpty().joinToString(", ")
                message="Unadmitted Creator draft opened for editing. No tag was added."
        }
        fun refreshFiles(){run{signal->
            val result=withContext(Dispatchers.IO){
                NexusNativeMigration.workingPackages(applicationContext) to
                    NexusK01IdentificationIntake.pending(applicationContext,signal)
            }
            files=result.first;characterIntake=result.second
            intakePosition=0;verifiedIntake=null;intakePreview=null;intakeSeries=""
            prefillCreatorDraft(signal)
        }}
        fun operation(action:(File,NexusNativeMigration.Grant,Uri,CancellationSignal)->JSONObject){
            val target=local?:return
            val admitted=grant?:return
            val signing=key?:return
            if(!authorized)return
            run{signal->
                val receipt=withContext(Dispatchers.IO){action(target,admitted,signing,signal)}
                message=receipt.optString("status",receipt.optString("stage",
                    receipt.optJSONObject("pending")?.optString("phase","Native operation returned")?:"Native operation returned"))
                // Even when a native commit requires reopening, read the
                // actual newly signed head instead of assuming it succeeded.
                status=withContext(Dispatchers.IO){NexusNativeMigration.status(applicationContext,target,admitted,signing,signal)}
            }
        }
        fun continueOperation(kind:String){
            val target=local?:return
            val admitted=grant?:return
            val signing=key?:return
            if(!authorized)return
            val input=archive
            val corrections=auditCorrections.toMap()
            run{signal->
                status=withContext(Dispatchers.IO){
                    val progress:(JSONObject)->Unit={live->
                        runOnUiThread{if(running===signal&&!isDestroyed)status=live}
                    }
                    when(kind){
                        "archive"->NexusNativeMigration.retainArchiveAll(applicationContext,target,admitted,signing,
                            input,signal,progress)
                        "corrections"->NexusNativeMigration.retainSelectedCorrections(applicationContext,target,admitted,signing,
                            corrections,signal,progress)
                        "verification"->NexusNativeMigration.verifyAll(applicationContext,target,admitted,signing,signal,progress)
                        else->error("Unsupported staging continuation")
                    }
                }
                message=if(kind=="verification")"Native verification finished at the signed staging boundary. No authority activated."
                    else "Selected source retention finished. Review the actual signed population before projection."
            }
        }
        val planPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null)run{signal->
                val loaded=withContext(Dispatchers.IO){
                    NexusNativeMigration.parse(NexusNativeMigration.readText(applicationContext,uri,signal))
                }
                grant=loaded;grantSource=uri;authorized=false;status=null;member="";comparison=null;auditMember="";auditCorrections.clear()
                local=null;key=null;archive=null;continueStage=null
                installedEvidence=null;installedVerification=null;fieldPage=null
                runCatching{withContext(Dispatchers.IO){NexusMigrationSourceAudit.latest(applicationContext,loaded,signal)}}.onSuccess{comparison=it}
                installedEvidence=withContext(Dispatchers.IO){NexusInstalledEvidenceAudit.latest(applicationContext,loaded,signal)}
            }
        }
        val packagePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            val selected=grant
            if(uri!=null&&selected!=null)run{signal->
                local=withContext(Dispatchers.IO){NexusNativeMigration.importWorking(applicationContext,uri,selected,signal)}
                files=withContext(Dispatchers.IO){NexusNativeMigration.workingPackages(applicationContext)}
                authorized=false;status=null
            }
        }
        val originalPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            val target=local;val selected=grant
            if(uri!=null&&target!=null&&selected!=null)run{signal->
                val hash=withContext(Dispatchers.IO){
                    NexusNativeWorkingSource.verify(applicationContext,target,selected.namespace,selected.baseline,uri,signal)
                }
                message="Original bytes verified · SHA-256 "+hash+" · no change to signed staging"
            }
        }
        val keyPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null){key=uri;authorized=false;status=null}
        }
        val archivePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null){archive=uri;comparison=null}}
        val auditCorrectionPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null&&auditMember.isNotBlank()){auditCorrections[auditMember]=uri;comparison=null}
        }
        val correctionPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            val selected=member
            if(uri!=null&&selected.isNotBlank())operation{f,g,k,s->NexusNativeMigration.retainCorrection(applicationContext,f,g,k,selected,uri,s)}
        }
        val pagePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null)operation{f,g,k,s->NexusNativeMigration.page(applicationContext,f,g,k,uri,s)}
        }
        LaunchedEffect(Unit){refreshFiles()}
        if(confirmation)AlertDialog(onDismissRequest={confirmation=false},title={Text("Authorize signed K07 staging?")},
            text={Text("The selected working package will receive the exact owner-approved Fusion archive, corrections and projection pages through the native runtime. Fusion remains unchanged. This does not activate K07, grant learning, or authorize another writer.")},
            confirmButton={TextButton(onClick={confirmation=false;authorized=true}){Text("Authorize staging")}},
            dismissButton={TextButton(onClick={confirmation=false}){Text("Cancel")}})
        if(rejection)AlertDialog(onDismissRequest={rejection=false},title={Text("Reject this signed migration stage?")},
            text={Text("Only the selected unactivated K07 staging state will be rejected through the native runtime. The legacy authority and original inputs remain unchanged. Review signed history before beginning again.")},
            confirmButton={TextButton(onClick={rejection=false;operation{f,g,k,s->NexusNativeMigration.abort(applicationContext,f,g,k,s)}}){Text("Reject stage")}},
            dismissButton={TextButton(onClick={rejection=false}){Text("Keep stage")}})
        continueStage?.let{kind->
            AlertDialog(onDismissRequest={continueStage=null},title={Text(when(kind){
                "archive"->"Retain the complete original archive?"
                "corrections"->"Retain the selected separate corrections?"
                else->"Continue native staging verification?"
            })},text={Text("Continue only the selected signed K07 staging operation while this screen is active. Each native commit is reopened and checked. Cancellation preserves its retained signed head. No activation, legacy writer freeze or authority transfer.")},
                confirmButton={TextButton(onClick={continueStage=null;continueOperation(kind)}){Text("Continue")}},
                dismissButton={TextButton(onClick={continueStage=null}){Text("Cancel")}})
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text("Native K07 migration",style=MaterialTheme.typography.titleLarge)
                TextButton(onClick={finish()}){Text("Done")}
            }
            Text("Staging never transfers authority. Check the signed head before deciding whether to transfer or recover.")
            Text("Living Identification",style=MaterialTheme.typography.titleMedium)
            val currentK07 by produceState<NexusPrivateReviewSource.Binding?>(null,busy){
                value=withContext(Dispatchers.IO){
                    runCatching{
                        val catalogs=NexusK07Transfer.catalogs(applicationContext,CancellationSignal())
                        (catalogs.singleOrNull{it.optBoolean("workingK07")}?:catalogs.singleOrNull())?.let(NexusFirstFiles::binding)
                    }.getOrNull()
                }
            }
            currentK07?.let{NexusKnowledgeRatingButton(applicationContext,it,!busy)}
            TextButton(enabled=!busy,onClick={run{signal->
                val catalogs=withContext(Dispatchers.IO){NexusK07Transfer.catalogs(applicationContext,signal)}
                val selected=catalogs.singleOrNull{it.optBoolean("workingK07")}?:catalogs.singleOrNull()
                if(selected!=null)startActivity(NexusKnowledgeQuestionsActivity.intent(this@NexusNativeMigrationActivity,NexusFirstFiles.binding(selected)))
                else if(catalogs.isEmpty())message="No retained K07 reference is available."
                else android.app.AlertDialog.Builder(this@NexusNativeMigrationActivity).setTitle("Choose K07 reference")
                    .setItems(catalogs.map{it.getString("namespace")+" · "+it.getString("revision").take(12)}.toTypedArray()){_,which->
                        startActivity(NexusKnowledgeQuestionsActivity.intent(this@NexusNativeMigrationActivity,NexusFirstFiles.binding(catalogs[which])))
                    }.setNegativeButton("Cancel",null).show()
            }}){Text("Ask K07")}
            Text("Add new tags directly. Watch series for new Characters and register their identity in K07, even before a K01 exists.")
            val directWriter=NexusK07LivingIndex.retained(applicationContext)
            if(directWriter==null)Text("Use the active K07 writer once; no File Creator setup is required.")
            else Text("Retained writer · "+directWriter.optString("namespace").take(12))
            TextButton(enabled=!busy&&local!=null&&grant!=null&&key!=null&&grantSource!=null,onClick={run{signal->
                withContext(Dispatchers.IO){
                    NexusK07LivingIndex.retain(applicationContext,checkNotNull(local),checkNotNull(grant),checkNotNull(grantSource),checkNotNull(key),signal)
                }
                livingFamilies=withContext(Dispatchers.IO){NexusK07LivingIndex.families(applicationContext,signal)}
                message="K07 living index connected."
            }}){Text("Use selected K07 writer")}
            TextButton(enabled=!busy&&directWriter!=null,onClick={run{signal->
                livingFamilies=withContext(Dispatchers.IO){NexusK07LivingIndex.families(applicationContext,signal)}
                if(livingFamilies.none{it.optString("canonicalNamespace")==family})family=""
            }}){Text("Load tag families")}
            if(livingFamilies.isNotEmpty()){
                Box{
                    OutlinedButton(enabled=!busy,onClick={familyMenu=true}){Text(livingFamilies.firstOrNull{it.optString("canonicalNamespace")==family}?.let{
                        val names=it.optJSONObject("definition")?.optJSONArray("names")
                        names?.optString(0)?.takeIf{n->n.isNotBlank()}?.let{n->"$n · $family"}?:family
                    }?:"Choose tag family")}
                    DropdownMenu(expanded=familyMenu,onDismissRequest={familyMenu=false}){
                        for(row in livingFamilies){
                            val code=row.getString("canonicalNamespace")
                            val title=row.optJSONObject("definition")?.optJSONArray("names")?.optString(0).orEmpty().ifBlank{code}
                            DropdownMenuItem(text={Text("$title · $code")},onClick={family=code;importedBroader=null;tagBroader="";refineTag=null;refineBroader="";familyMenu=false})
                        }
                    }
                }
                OutlinedTextField(newTag,{newTag=it},label={Text("New tag")},singleLine=true)
                OutlinedTextField(tagDefinition,{tagDefinition=it},label={Text("Definition (optional)")})
                OutlinedTextField(tagAliases,{tagAliases=it;importedAliases=null},label={Text("Aliases (optional, comma separated)")})
                val subjectFamily=livingFamilies.firstOrNull{it.optString("canonicalNamespace")==family}
                    ?.optJSONObject("definition")?.optJSONObject("authorityContract")?.optJSONObject("recognitionFamily")?.optString("scope")=="subject"
                if(subjectFamily)OutlinedTextField(tagBroader,{tagBroader=it;importedBroader=null},label={Text("Broader subject tags (optional)")},
                    supportingText={Text("Existing tag names, comma separated")})
                Button(enabled=!busy&&family.isNotBlank()&&newTag.isNotBlank(),onClick={run{signal->
                    val response=withContext(Dispatchers.IO){NexusK07LivingIndex.addTag(applicationContext,family,newTag,tagDefinition,
                        importedAliases?:tagAliases.split(",").map(String::trim).filter(String::isNotEmpty),signal,
                        if(subjectFamily)importedBroader?:tagBroader.split(",").map(String::trim).filter(String::isNotEmpty) else emptyList())}
                    val receipt=response.optJSONObject("canonicalMaintenance")?:response
                    message=when(receipt.optString("state")){
                        "added"->"Tag added · "+receipt.optString("canonicalId")
                        "existing"->"This tag already exists; no duplicate added."
                        "broader-tag-review-required"->"Choose an exact existing broader tag: "+receipt.optString("name")
                        else->"Tag not changed · "+receipt.optString("state")
                    }
                    if(receipt.optString("state")=="added"){newTag="";tagDefinition="";tagAliases="";tagBroader="";importedAliases=null;importedBroader=null}
                }}){Text("Add tag")}
                if(subjectFamily){
                    Text("Refine existing tag relationships",style=MaterialTheme.typography.titleSmall)
                    OutlinedTextField(refineTagId,{refineTagId=it;refineTag=null;refineBroader=""},label={Text("Existing tag code")},singleLine=true)
                    TextButton(enabled=!busy&&directWriter!=null&&refineTagId.isNotBlank(),onClick={run{signal->
                        refineTag=withContext(Dispatchers.IO){NexusK07LivingIndex.getTag(applicationContext,family,refineTagId.trim(),signal)}
                        val tag=refineTag
                        val parents=tag?.optJSONArray("recognitionBroader")?:tag?.optJSONObject("attributes")?.optJSONArray("recognitionBroader")
                        refineBroader=if(parents==null)"" else (0 until parents.length()).mapNotNull{parents.optJSONObject(it)?.optString("term")}.joinToString(", ")
                        message=tag?.optString("canonicalName")?.let{"Editing relationships for $it"}?:"No active tag matches that code."
                    }}){Text("Load tag relationships")}
                    refineTag?.let{current->
                        OutlinedTextField(refineBroader,{refineBroader=it},label={Text("Broader subject tags (names or codes)")},
                            supportingText={Text("Empty removes the current broader links. Other tag facts remain unchanged.")})
                        Button(enabled=!busy,onClick={run{signal->
                            val names=refineBroader.split(",").map(String::trim).filter(String::isNotEmpty).distinct()
                            val result=withContext(Dispatchers.IO){NexusK07LivingIndex.refineTagRelationships(applicationContext,family,
                                current.getString("canonicalId"),current.getString("entryDigest"),names,signal)}
                            val receipt=result.optJSONObject("canonicalMaintenance")?:result
                            message="Tag relationships · "+receipt.optString("state")
                            refineTag=null
                        }}){Text("Save relationships")}
                    }
                    Text("Character attributes · selected family",style=MaterialTheme.typography.titleSmall)
                    OutlinedTextField(attributeCharacter,{attributeCharacter=it},label={Text("Character CH code")},singleLine=true)
                    OutlinedTextField(attributeTerms,{attributeTerms=it},label={Text("Existing tag codes, comma separated")})
                    Button(enabled=!busy&&attributeCharacter.isNotBlank()&&attributeTerms.isNotBlank()&&directWriter!=null,onClick={run{signal->
                        val terms=attributeTerms.split(",").map(String::trim).filter(String::isNotEmpty).distinct()
                        val response=withContext(Dispatchers.IO){NexusK07LivingIndex.setCharacterAttribute(applicationContext,attributeCharacter.trim(),family,terms,false,signal)}
                        val receipt=response.optJSONObject("canonicalMaintenance")?:response
                        message="Character attribute · "+receipt.optString("state")
                    }}){Text("Save independent attribute")}
                    TextButton(enabled=!busy&&attributeCharacter.isNotBlank()&&directWriter!=null,onClick={
                        android.app.AlertDialog.Builder(this@NexusNativeMigrationActivity).setTitle("Clear independent attribute?")
                            .setMessage("Only this Character's independent $family observation is removed. Linked Character evidence is retained.")
                            .setNegativeButton("Cancel",null).setPositiveButton("Clear"){_,_->run{signal->
                                val response=withContext(Dispatchers.IO){NexusK07LivingIndex.setCharacterAttribute(applicationContext,attributeCharacter.trim(),family,emptyList(),true,signal)}
                                val receipt=response.optJSONObject("canonicalMaintenance")?:response
                                message="Character attribute · "+receipt.optString("state")
                            }}.show()
                    }){Text("Clear independent attribute")}
                }
            }
            OutlinedTextField(watchedSeries,{watchedSeries=it},label={Text("Series name or SE code")},singleLine=true)
            OutlinedTextField(watchHours,{watchHours=it.filter(Char::isDigit)},label={Text("Check every (hours)")},singleLine=true)
            OutlinedTextField(sourceItem,{sourceItem=it},label={Text("Exact Wikidata item (only if ambiguous)")},singleLine=true)
            Text("Uses exact public Wikidata work statements and reverse roster evidence. Signed K01 registrations remain independent; missing source coverage is reported, not guessed.",
                style=MaterialTheme.typography.bodySmall)
            Row{
                Switch(checked=autoRoster,enabled=!busy&&directWriter!=null&&(watchHours.toLongOrNull()?:0)>0,onCheckedChange={enabled->run{signal->
                    withContext(Dispatchers.IO){
                        signal.throwIfCanceled()
                        NexusK07RosterWatch.automatic(applicationContext,enabled,watchHours.toLong())
                    }
                    autoRoster=enabled
                    message=if(enabled)"Newly registered public-source series will automatically keep their verified rosters updated." else "Automatic enrollment paused. Existing series can be paused individually."
                }})
                Text("Automatically watch new public-source series",style=MaterialTheme.typography.bodySmall)
            }
            Button(enabled=!busy&&directWriter!=null&&watchedSeries.isNotBlank()&&(watchHours.toLongOrNull()?:0)>0,onClick={run{signal->
                withContext(Dispatchers.IO){
                    signal.throwIfCanceled()
                    NexusK07RosterWatch.start(applicationContext,watchedSeries,"en",watchHours.toLong(),sourceItem.takeIf{it.isNotBlank()})
                }
                watchRows=NexusK07RosterWatch.rows(applicationContext);message="Series watch started. New supported entries are added automatically."
            }}){Text("Add series & keep updated")}
            LaunchedEffect(directWriter?.optString("grantHash")){
                if(directWriter!=null)withContext(Dispatchers.IO){runCatching{NexusK07RosterWatch.recoverSchedules(applicationContext)}}
                autoRoster=NexusK07RosterWatch.automatic(applicationContext)
                while(true){watchRows=withContext(Dispatchers.IO){NexusK07RosterWatch.rows(applicationContext)};kotlinx.coroutines.delay(2000)}
            }
            for(row in watchRows){
                Text(row.optString("series")+" · "+row.optString("state"),style=MaterialTheme.typography.bodySmall)
                if(row.optBoolean("enabled"))Row{
                    TextButton(enabled=!busy&&row.has("writer"),onClick={NexusK07RosterWatch.runNow(applicationContext,row.getString("id"))}){Text("Check now")}
                    TextButton(enabled=!busy,onClick={NexusK07RosterWatch.stop(applicationContext,row.getString("id"));watchRows=NexusK07RosterWatch.rows(applicationContext)}){Text("Pause")}
                }
            }
            HorizontalDivider()
            Text("Character intake",style=MaterialTheme.typography.titleMedium)
            Text(characterIntake.size.toString()+" independently created K01 files await Identification registration.")
            val automatic=NexusK07IntakeQueue.current(applicationContext)?.optBoolean("enabled")==true
            Text(if(automatic)"Automatic K01 registration enabled · "+NexusK07IntakeQueue.report(applicationContext) else "K01 registration can run automatically after K07 has become the active writer.")
            if(automatic)TextButton(enabled=!busy,onClick={NexusK07IntakeQueue.disable(applicationContext);message="Automatic registration paused."}){Text("Pause automatic registration")}
            else TextButton(enabled=!busy&&local!=null&&grant!=null&&key!=null&&grantSource!=null,onClick={run{signal->
                val f=checkNotNull(local);val g=checkNotNull(grant);val k=checkNotNull(key);val uri=checkNotNull(grantSource)
                withContext(Dispatchers.IO){NexusK07IntakeQueue.enable(applicationContext,f,uri,k,g,signal)}
                message="Automatic registration enabled. Exact K01 sources are queued downstream."
            }}){Text("Enable automatic K01 registration")}

            // Creation no longer waits for this writer. Inspect the exact
            // queued source before any future canonical association.
            characterIntake.getOrNull(intakePosition)?.let{source->
                Text(source.getString("title")+" · "+source.getString("localIdentity"))
                Text("Revision "+source.getString("revision").take(16),style=MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    TextButton(enabled=!busy&&intakePosition>0,onClick={intakePosition--;verifiedIntake=null;intakePreview=null;intakeSeries=""}){Text("Previous")}
                    TextButton(enabled=!busy&&intakePosition+1<characterIntake.size,onClick={intakePosition++;verifiedIntake=null;intakePreview=null;intakeSeries=""}){Text("Next")}
                    TextButton(enabled=!busy,onClick={run{signal->
                        verifiedIntake=withContext(Dispatchers.IO){NexusK01IdentificationIntake.read(applicationContext,source,signal)}
                    }}){Text("Inspect source")}
                }
                verifiedIntake?.takeIf{it.optJSONObject("source")?.optString("sha256")==source.getString("sha256")}?.let{
                    Text("Exact signed Character source verified. The native K07 writer can now resolve or allocate its canonical identity.")
                    OutlinedTextField(value=intakeSeries,onValueChange={intakeSeries=it;intakePreview=null},label={Text("Series (optional if stored in K01)")},singleLine=true)
                    TextButton(enabled=!busy&&local!=null&&grant!=null&&key!=null,onClick={run{signal->
                        val f=checkNotNull(local);val g=checkNotNull(grant);val k=checkNotNull(key)
                        intakePreview=withContext(Dispatchers.IO){NexusK07Transfer.independentIntake(applicationContext,f,g,k,source,intakeSeries,null,signal)}
                    }}){Text("Resolve canonical association")}
                    intakePreview?.let{review->
                        Text(when(review.optString("state")){
                            "ready"->{val selection=review.getJSONObject("selection");"${selection.getString("name")} · ${selection.getString("series")} · "+(if(selection.isNull("candidate"))"Allocate new CH" else selection.getString("candidate"))}
                            "ready-series"->"Register the exact signed local series “${review.getJSONObject("selection").getString("series")}”, then resolve its Character."
                            "already-associated"->"Already associated with ${review.optString("canonicalId")}"
                            else->review.optString("state")
                        })
                        if(review.optString("state") in setOf("ready","ready-series"))Button(enabled=!busy,onClick={run{signal->
                            val f=checkNotNull(local);val g=checkNotNull(grant);val k=checkNotNull(key)
                            val result=withContext(Dispatchers.IO){
                                NexusK07Transfer.completeIndependentIntake(applicationContext,f,g,k,source,intakeSeries,signal,review).also{
                                    require(NexusK07Transfer.associated(applicationContext,source,signal)){"Association not yet verified in the canonical head"}
                                }
                            }
                            message="Canonical registration verified: "+(result.optJSONObject("canonicalMaintenance")?.optString("canonicalId")?:result.optString("canonicalId"))
                            characterIntake=withContext(Dispatchers.IO){NexusK01IdentificationIntake.pending(applicationContext,signal)}
                            intakePosition=0;verifiedIntake=null;intakePreview=null;intakeSeries=""
                        }}){Text(if(review.optString("state")=="ready-series")"Register signed Series and Character" else "Register exact Character")}
                    }
                    TextButton(enabled=!busy,onClick={run{signal->
                        val opening=withContext(Dispatchers.IO){
                            signal.throwIfCanceled()
                            val row=NexusKnowledgeFiles.resolve(applicationContext,source.getString("namespace"),source.getString("sha256"))
                            NexusKnowledgeFiles.opening(applicationContext,row)
                        }
                        signal.throwIfCanceled();startActivity(opening)
                    }}){Text("Open K01")}
                }
            }

            if(characterIntake.isNotEmpty()&&local!=null&&grant!=null&&key!=null)OutlinedButton(enabled=!busy,onClick={run{signal->
                val f=checkNotNull(local);val g=checkNotNull(grant);val k=checkNotNull(key)
                val results=withContext(Dispatchers.IO){
                    var done=0;val unresolved=ArrayList<String>()
                    for(source in characterIntake){signal.throwIfCanceled()
                        try{
                            val outcome=NexusK07Transfer.completeIndependentIntake(applicationContext,f,g,k,source,null,signal)
                            if(NexusK07Transfer.associated(applicationContext,source,signal))done++ else unresolved.add(source.optString("title")+": "+outcome.optString("state"))
                        }catch(e:android.os.OperationCanceledException){throw e}catch(e:Exception){unresolved.add(source.optString("title")+": "+e.message)}
                    }
                    done to unresolved
                }
                message="Verified ${results.first} registrations. "+results.second.joinToString("; ")
                characterIntake=withContext(Dispatchers.IO){NexusK01IdentificationIntake.pending(applicationContext,signal)}
                intakePosition=0;verifiedIntake=null;intakePreview=null;intakeSeries=""
            }}){Text("Populate K07 from pending Characters")}
            Button(enabled=!busy,onClick={planPicker.launch(arrayOf("application/json","text/plain"))}){Text("Select owner migration grant")}
            grant?.let{selected->
                Text("Declared canonical population: "+selected.source.getLong("entryCount"))
                NexusNativeReceiptDetails(JSONObject().put("namespace",selected.namespace).put("baseline",selected.baseline)
                    .put("source",selected.source),"Owner grant identity")
            }
            Text("Writable native working package",style=MaterialTheme.typography.titleMedium)
            if(files.isEmpty())Text("No local native working package selected.")
            files.forEach{f->Row{
                RadioButton(selected=local==f,enabled=!busy,onClick={local=f;authorized=false;status=null})
                Text(f.name,Modifier.padding(top=14.dp))
            }}
            TextButton(enabled=!busy,onClick={refreshFiles()}){Text("Refresh working packages")}
            TextButton(enabled=!busy&&grant!=null,onClick={packagePicker.launch(arrayOf("*/*"))}){Text("Adopt verified portable K07 as working package")}
            if(grant!=null&&local!=null)TextButton(enabled=!busy,onClick={originalPicker.launch(arrayOf("*/*"))}){
                Text("Verify linked K07 original · read only")
            }
            Button(enabled=!busy,onClick={keyPicker.launch(arrayOf("*/*"))}){Text(if(key==null)"Select owner signing key" else "Change selected signing key")}
            if(archive==null&&grant?.let(NexusNativeMigration::bundledOriginal)==true)Text("Your original Jsons.zip is included and already matches this grant. No ZIP selection is needed.")
            Button(enabled=!busy,onClick={archivePicker.launch(arrayOf("*/*"))}){Text(if(archive==null)"Select a different original Fusion ZIP" else "Change selected Fusion ZIP")}
            Text("Independent source reconciliation",style=MaterialTheme.typography.titleMedium)
            Text("Read the exact original ZIP, separately selected corrections and installed Fusion/Knowledge databases without writing to any source. Keep identity differences and raw typed records, not an inferred canonical merge.")
            val auditNames=grant?.let{NexusMigrationSourceAudit.correctionNames(it)}.orEmpty()
            if(auditNames.isNotEmpty()){
                Text("Declared separate corrections")
                for(name in auditNames){
                    Row{
                        RadioButton(selected=auditMember==name,enabled=!busy,onClick={auditMember=name})
                        Column(Modifier.padding(top=12.dp).weight(1f)){
                            Text(name)
                            Text(if(auditCorrections.containsKey(name))"Selected for verification" else "Reuse verified prior capture if present",style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                OutlinedButton(enabled=!busy&&auditMember in auditNames,onClick={auditCorrectionPicker.launch(arrayOf("application/json","text/plain","*/*"))}){
                    Text("Select exact correction for comparison")
                }
            }
            OutlinedButton(enabled=!busy&&grant!=null&&(archive!=null||grant?.let(NexusNativeMigration::bundledOriginal)==true),onClick={
                val admitted=grant?:return@OutlinedButton
                val source=archive
                val corrections=auditCorrections.toMap()
                run{signal->
                    comparison=withContext(Dispatchers.IO){NexusMigrationSourceAudit.capture(applicationContext,admitted,source,signal,corrections)}
                    message="Independent source evidence retained; native K07 authority remains unchanged."
                }
            }){Text("Capture and compare independent source populations")}
            comparison?.let{result->
                NexusNativeReceiptDetails(result,"Independent source evidence")
                Text("Original ZIP records: "+result.getLong("archivePopulationRows")+" · separate correction records: "+result.optLong("correctionPopulationRows")+" · exact installed typed records: "+result.getLong("installedRecords"))
                val counts=result.getJSONObject("identityComparison")
                Text("Declared source-only IDs: "+counts.getLong("archiveOnly")+" · installed-only IDs: "+counts.getLong("installedOnly")+" · in both: "+counts.getLong("both"))
                Text("Fusion-only IDs: "+counts.getLong("fusionOnly")+" · ImportedKnowledge-only IDs: "+counts.getLong("knowledgeOnly"))
                Text("Separate correction files pending: "+result.getJSONArray("uninspectedCorrectionFiles").length())
                Text("Historical structural comparison only. Revalidate exact source revisions and semantic fields before any cutover.")
            }
            Text("Complete installed evidence capture",style=MaterialTheme.typography.titleMedium)
            Text("Retain exact installed canonical and artwork rows, ratings, review corrections, source bindings, relationships and native review history. This private owner-only stream does not replace the original archive or the legacy authority.")
            OutlinedButton(enabled=!busy&&grant!=null,onClick={
                val admitted=grant?:return@OutlinedButton
                run{signal->
                    installedEvidence=withContext(Dispatchers.IO){NexusInstalledEvidenceAudit.capture(applicationContext,admitted,signal)}
                    installedVerification=null;fieldPage=null
                    message="Installed evidence capture retained. No canonical migration was activated."
                }
            }){Text("Capture exact installed source evidence")}
            installedEvidence?.let{receipt->
                val evidence=receipt.getJSONObject("evidence")
                NexusNativeReceiptDetails(receipt,"Installed evidence identity")
                Text("Typed rows: "+evidence.getLong("rows")+" · records: "+evidence.getLong("records")+" · tables: "+evidence.getJSONArray("tables").length())
                Text("Missing databases or required tables: "+evidence.getInt("missingSourceOrRequiredTableCount"))
                Text("Exact evidence retained separately",style=MaterialTheme.typography.bodySmall)
                receipt.optJSONObject("fieldComparison")?.let{proof->
                    Text("Corresponding installed identities/relations: "+proof.getLong("paired")+" · differing fields: "+proof.getLong("fieldConflicts"))
                    Text("Unpaired source records: "+proof.getLong("unpaired")+" · unresolved comparisons: "+proof.getLong("unresolved"))
                    fun loadFields(offset:Long){
                        val admitted=grant?:return
                        run{signal->fieldPage=withContext(Dispatchers.IO){NexusInstalledEvidenceAudit.fieldPage(applicationContext,admitted,receipt,offset,signal)}}
                    }
                    OutlinedButton(enabled=!busy&&proof.getLong("discrepancies")>0,onClick={loadFields(0L)}){Text("Inspect retained source discrepancies")}
                    fieldPage?.takeIf{it.optString("captureId")==receipt.getString("captureId")}?.let{page->
                        val rows=page.getJSONArray("rows");val start=page.getLong("offset");val total=page.getLong("total")
                        Text("Discrepancies "+(start+1)+"–"+(start+rows.length())+" / "+total)
                        for(i in 0 until rows.length()){
                            val row=rows.getJSONObject(i)
                            NexusInstalledDiscrepancyCard(row)
                        }
                        Row{TextButton(enabled=!busy&&start>0,onClick={loadFields(maxOf(0L,start-32))}){Text("Previous")}
                            TextButton(enabled=!busy&&start+rows.length()<total,onClick={loadFields(start+rows.length())}){Text("Next")}}
                    }
                }
                OutlinedButton(enabled=!busy&&grant!=null,onClick={
                    val admitted=grant?:return@OutlinedButton
                    run{signal->
                        installedVerification=withContext(Dispatchers.IO){NexusInstalledEvidenceAudit.revalidate(applicationContext,admitted,receipt,signal)}
                    }
                }){Text("Revalidate current installed source revisions")}
                installedVerification?.let{verified->
                    Text(if(verified.getBoolean("exactEvidenceMatches"))"Current exact installed evidence matches the retained capture." else "Installed evidence changed; do not use the historical capture as current.")
                    Text("Changed tables: "+verified.getJSONArray("changedTables").length()+" · source manifest matches: "+verified.getBoolean("sourceManifestMatches"))
                    val changed=verified.getJSONArray("changedTables")
                    for(i in 0 until minOf(changed.length(),32)){
                        val item=changed.getJSONObject(i);Text(item.getString("source")+"/"+item.getString("table"),style=MaterialTheme.typography.bodySmall)
                    }
                    if(changed.length()>32)Text("All remaining changed tables are retained in the exact verification receipt.")
                }
                Text("This is independent installed evidence, not native admission, semantic reconciliation, a writer freeze or activation.")
            }
            Button(enabled=!busy&&grant!=null&&key!=null&&local!=null&&!authorized,onClick={confirmation=true}){Text("Authorize this staging session")}
            if(authorized){
                TextButton(enabled=!busy,onClick={
                    operation{f,g,k,s->NexusNativeMigration.status(applicationContext,f,g,k,s)}
                }){Text("Read signed migration status")}
                val pending=status?.optJSONObject("pending")
                val phase=pending?.optString("phase")
                if(status!=null&&pending==null&&status?.isNull("nativeMigration")==true)
                    Button(enabled=!busy,onClick={operation{f,g,k,s->NexusNativeMigration.begin(applicationContext,f,g,k,s)}}){Text("Begin exact migration stage")}
                if(pending!=null){
                    Text(NexusNativeReviewPresentation.label(phase.orEmpty()),style=MaterialTheme.typography.titleMedium)
                    val selectedGrant=grant
                    if(selectedGrant!=null){
                        val total=selectedGrant.source.getLong("entryCount")
                        val memberTotal=selectedGrant.header.getJSONObject("legacyMembers").length()
                        Text(pending.getLong("legacySourceCount").toString()+" / "+memberTotal+" exact original members")
                        Text(pending.getLong("nextOrdinal").toString()+" / "+total+" projected canonical entries")
                        LinearProgressIndicator(progress={ (pending.getLong("nextOrdinal").toDouble()/total).toFloat().coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                        Text(pending.getLong("legacyConsumedRowCount").toString()+" / "+pending.getLong("legacyRawRowCount")+" retained source rows reconciled")
                        Text(pending.getLong("verified").toString()+" native objects verified")
                    }
                    status?.let{NexusNativeReceiptDetails(it,"Signed staging evidence")}
                    if(phase=="receiving"&&pending.optLong("nextOrdinal")==0L){
                        Button(enabled=!busy&&(archive!=null||grant?.let(NexusNativeMigration::bundledOriginal)==true),onClick={continueStage="archive"}){Text("Retain complete original ZIP")}
                        TextButton(enabled=!busy&&(archive!=null||grant?.let(NexusNativeMigration::bundledOriginal)==true),onClick={val input=archive
                            operation{f,g,k,s->NexusNativeMigration.retainArchive(applicationContext,f,g,k,input,s)}
                        }){Text("Retain one bounded archive slice")}
                        val manifest=grant?.header?.getJSONObject("legacyMembers")
                        val corrections=manifest?.let{inventory->inventory.keys().asSequence().filter{
                            inventory.getJSONObject(it).optString("container")=="correction-file"
                        }.sorted().toList()}?:emptyList()
                        corrections.forEach{name->Row{
                            RadioButton(selected=member==name,enabled=!busy,onClick={member=name})
                            Text(name,Modifier.padding(top=14.dp))
                        }}
                        if(corrections.isNotEmpty()){
                            Button(enabled=!busy&&member in corrections,
                                onClick={correctionPicker.launch(arrayOf("application/json","text/plain"))}){Text("Retain selected exact correction")}
                            TextButton(enabled=!busy&&auditCorrections.isNotEmpty(),onClick={continueStage="corrections"}){
                                Text("Retain "+auditCorrections.size+" separately selected corrections")
                            }
                        }
                    }
                    if(phase=="receiving")Button(enabled=!busy&&pending.optLong("legacySourceCount")==grant?.header?.getJSONObject("legacyMembers")?.length()?.toLong(),onClick={pagePicker.launch(arrayOf("application/json","text/plain"))}){
                        Text("Supply projection page at ordinal "+pending.optLong("nextOrdinal"))
                    }
                    if(phase in setOf("receiving","verifying")){
                        val canVerify=selectedGrant?.let{g->status?.let{NexusMigrationFrontier.canVerify(it,g.source,g.header.getJSONObject("legacyMembers").length().toLong())}}==true
                        Button(enabled=!busy&&canVerify,onClick={continueStage="verification"}){Text("Verify complete native staging")}
                        TextButton(enabled=!busy&&canVerify,onClick={
                            operation{f,g,k,s->NexusNativeMigration.verify(applicationContext,f,g,k,s)}
                        }){Text("Verify one native slice")}
                        if(!canVerify)Text("Verification requires the complete exact source and projection population.",style=MaterialTheme.typography.bodySmall)
                    }
                    if(status?.isNull("nativeMigration")==true)OutlinedButton(enabled=!busy,onClick={rejection=true}){Text("Reject unactivated stage")}
                }
                val target=local;val admitted=grant;val signing=key;val live=status
                if(target!=null&&admitted!=null&&signing!=null&&live!=null)
                    NexusK07TransferControls(target,admitted,signing,live,busy,comparison,installedEvidence,::run,::operation)
            }
            if(busy){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={running?.cancel()}){Text("Cancel current operation")}}
            if(message.isNotBlank())Text(message)
        }
    }
}
