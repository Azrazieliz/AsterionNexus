package com.asterion.nexus

import android.app.AlertDialog
import android.content.Intent
import android.content.Context
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.RadioButton
import org.json.JSONObject
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import org.asterion.runtime.PackageView
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors
import com.asterion.nexus.NexusNativeResearchContinuation.ConstructionRequest

/** Owner entry to the upstream native research pane, with a bounded opening
 * and distinct source authorization. Explicit Start schedules the existing
 * durable native continuation; review remains in the genuine native pane. */
class NexusNativeResearchActivity:ComponentActivity(){
    private val worker=Executors.newSingleThreadExecutor()
    companion object {
        const val EXTRA_JOB="nexus.research.retained-job"
        private const val EXTRA_SETUP="nexus.research.retained-setup"
        private const val EXTRA_COLLECTION="nexus.research.collection-parent"
        private const val CHARACTER_REFERENCES="nexus.research.character-references"
        private const val CHARACTER_NAME="nexus.research.initial-character"
        private const val CHARACTER_SERIES="nexus.research.initial-series"
        fun characterReferences(c:Context,setup:String,name:String,series:String):Intent=
            characterReferences(c).putExtra(EXTRA_SETUP,setup).putExtra(CHARACTER_NAME,name).putExtra(CHARACTER_SERIES,series)

        /** A landing hint only. It never contains an authority, URI, job or command. */
        fun characterReferences(c:Context):Intent=
            Intent(c,NexusNativeResearchActivity::class.java).putExtra(CHARACTER_REFERENCES,true)
    }
    private val isCharacterEntry:Boolean get()=intent.getBooleanExtra(CHARACTER_REFERENCES,false)
    private fun characterAuthority(g:NexusNativeResearch.Grant):Boolean=
        NexusNativeResearchContinuation.characterWebOnly(g.sources.isEmpty(),g.research)
    private var setupId:String?=null
    private var pendingCollectionParent:ConstructionRequest?=null
    private var advancedSetup=false
    private var grant:NexusNativeResearch.Grant?=null
    private var grantUri:Uri?=null
    private var calibrationUri:Uri?=null
    private var retainedJob:JSONObject?=null
    private var target:File?=null
    private var packageKey:Uri?=null
    private var hostKey:Uri?=null
    private var dependencies=emptyList<Uri>()
    private var calibration:JSONArray?=null
    private var operation:CancellationSignal?=null
    private var session:NexusNativeResearch.Session?=null
    private var nativeView:PackageView?=null
    private var status:TextView?=null
    private val collectionPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val parent=pendingCollectionParent;pendingCollectionParent=null
        if(uri!=null){
            if(parent!=null)confirmCollection(parent,uri)
            else showForm("Reopen the signed admission and select the construction policy again.")
        }
    }
    private val grantPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)runOwner("Read owner research opening",{signal->
            val g=NexusNativeResearch.parse(NexusNativeMigration.readText(this,uri,signal))
            if(isCharacterEntry)require(characterAuthority(g)){"Choose the owner’s HTTPS-only research approval, without Library sources."}
            val baseline=NexusNativeMigration.retainedBaseline(this,"E09",g.namespace,g.revision,g.trust,signal)
            g to baseline
        }){(g,baseline)->
            grant=g;grantUri=uri;target=baseline;retainedJob=null;setupId=null;advancedSetup=true;packageKey=null;hostKey=null
            dependencies=emptyList();calibration=null;calibrationUri=null
            showForm(if(baseline==null)"Opening selected; adopt the exact E09 baseline" else "Exact signed E09 recovered; no source access authorized yet")
        }
    }
    private val packagePicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val g=grant
        if(uri!=null&&g!=null)runOwner("Verify and adopt selected E09",{s->NexusNativeResearch.importWorking(this,uri,g,s)}){
            target=it;setupId=null;showForm("Exact signed E09 adopted as a local working package")
        }
    }
    private val packageKeyPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null){packageKey=uri;setupId=null;showForm("Package signing key selected")}}
    private val hostKeyPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null){hostKey=uri;setupId=null;showForm("Research host key selected")}}
    private val dependencyPicker=registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.size<=256){dependencies=uris.distinct();setupId=null;showForm("Cooperating native dependencies selected")}
        else showForm("Select at most 256 exact cooperating native files.")
    }
    private val calibrationPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)runOwner("Read separately signed calibration rights",{signal->
            JSONArray(NexusNativeMigration.readText(this,uri,signal,2*1024*1024))
        }){calibration=it;calibrationUri=uri;setupId=null;showForm("Calibration rights selected; native verification still required")}
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        pendingCollectionParent=savedInstanceState?.getString(EXTRA_COLLECTION)?.let{ConstructionRequest.restore(it)}
        showForm()
        val id=savedInstanceState?.getString(EXTRA_JOB)?:intent.getStringExtra(EXTRA_JOB)
        val setup=savedInstanceState?.getString(EXTRA_SETUP)?:intent.getStringExtra(EXTRA_SETUP)
        if(id!=null)restoreJob(id)
        else if(setup!=null)restoreSetup(setup,enterCharacter=isCharacterEntry)
        else chooseSetup(automatic=true)
    }
    override fun onSaveInstanceState(outState:Bundle){
        retainedJob?.optString("id")?.let{outState.putString(EXTRA_JOB,it)}
        setupId?.let{outState.putString(EXTRA_SETUP,it)}
        pendingCollectionParent?.let{outState.putString(EXTRA_COLLECTION,it.save())}
        super.onSaveInstanceState(outState)
    }
    private fun showJobs(){
        startActivity(Intent(this,NexusNativeAcquisitionActivity::class.java).putExtra(NexusNativeAcquisitionActivity.EXTRA_RESEARCH_ONLY,true))
    }
    private fun restoreJob(id:String){
        runOwner("Recover exact research opening",{signal->
            val record=checkNotNull(NexusNativeAcquisitionJobs.read(this,id)){"Retained research job unavailable"}
            require(record.getString("kind")=="research")
            require(record.getString("state") !in setOf("queued","running","waiting")){"Pause the background investigation before opening its native review"}
            record to NexusNativeAcquisitionJobs.researchOpening(this,record,signal)
        }){(record,opening)->
            retainedJob=record;grant=opening.grant;grantUri=opening.grantUri;target=opening.file
            packageKey=opening.packageKey;hostKey=opening.hostKey;dependencies=opening.dependencies
            calibration=opening.calibration;calibrationUri=opening.calibrationUri
            showForm("Exact retained opening recovered. Current signed state is verified on opening.")
        }
    }
    private fun confirmCollection(choice:ConstructionRequest,uri:Uri){
        AlertDialog.Builder(this).setTitle("Construct the approved Characters?")
            .setMessage("Checkpoint "+choice.sequence+" · queue "+choice.queuePin.take(12)+"\n\nUse the exact signed roster and separately granted native Creator, independent review, publication and canonical association. Missing original evidence remains incomplete. Existing identities are preserved.")
            .setNegativeButton("Cancel",null).setPositiveButton("Start"){_,_->
                runOwner("Schedule approved Character construction",{signal->
                    signal.throwIfCanceled();NexusNativeAcquisitionJobs.enqueueCharacterCollection(this,choice,uri)
                }){child->showForm("Character construction retained: "+child.take(12));showJobs()}
            }.show()
    }
    private fun selectCollectionPolicy(choice:ConstructionRequest){
        pendingCollectionParent=choice
        collectionPicker.launch(arrayOf("application/json","text/*","application/octet-stream"))
    }
    private fun startCollection(choice:ConstructionRequest){
        runOwner("Recover retained construction authority",{signal->
            signal.throwIfCanceled();NexusNativeAcquisitionJobs.collectionAuthorities(this,choice.id)
        }){choices->
            showForm()
            when(choices.size){
                0->selectCollectionPolicy(choice)
                1->confirmCollection(choice,choices.single())
                else->AlertDialog.Builder(this).setTitle("Select existing construction authority")
                    .setItems(choices.map{it.lastPathSegment?:it.toString()}.toTypedArray()){_,index->confirmCollection(choice,choices[index])}
                    .setNeutralButton("Select another authorized policy"){_,_->selectCollectionPolicy(choice)}
                    .setNegativeButton("Cancel",null).show()
            }
        }
    }
    private fun applySetup(opening:NexusNativeAcquisitionJobs.ResearchSetup){
        grant=opening.grant;grantUri=opening.grantUri;target=opening.file
        packageKey=opening.packageKey;hostKey=opening.hostKey;dependencies=opening.dependencies
        calibration=opening.calibration;calibrationUri=opening.calibrationUri
    }
    private fun restoreSetup(id:String,enterCharacter:Boolean=false){
        runOwner("Recover previously authorized research setup",{signal->
            val row=checkNotNull(NexusNativeResearchSetups.read(this,id)?:NexusNativeAcquisitionJobs.read(this,id)){"Retained research setup unavailable"}
            NexusNativeAcquisitionJobs.researchSetupOpening(this,row,signal).also{
                if(isCharacterEntry)require(characterAuthority(it.grant)){"This setup is not approved for HTTPS-only Character research."}
            }
        }){opening->
            applySetup(opening);setupId=id;retainedJob=null;advancedSetup=false
            intent.removeExtra(EXTRA_JOB)
            showForm("Retained setup recovered. Start verifies current source authority; no authorization has been added.")
            if(enterCharacter&&isCharacterEntry&&hasWindowFocus())startInvestigation()
        }
    }
    private fun chooseSetup(automatic:Boolean=false){
        runOwner("Find retained research setups",{signal->
            val rows=NexusNativeResearchSetups.distinct(NexusNativeResearchSetups.records(this)+NexusNativeAcquisitionJobs.records(this))
            // Do not probe all large native files or access their key contents.
            // Reopen only the chosen exact authorization.
            signal.throwIfCanceled()
            if(isCharacterEntry)NexusNativeAcquisitionJobs.characterResearchSetups(this,rows,signal) else rows
        }){rows->
            if(rows.isEmpty()){
                showForm(if(automatic)"" else "No retained research setup. Configure the original authority once.")
            }else if(rows.size==1){
                restoreSetup(rows.single().getString("id"),enterCharacter=isCharacterEntry)
            }else{
                showForm("Choose a previously authorized setup.")
                if(!automatic){
                    val labels=rows.map{it.optString("targetNamespace").ifBlank{"Saved source opening"}+" · E09 "+it.optString("revision").take(12)+" · "+it.getString("id").take(12)}.toTypedArray()
                    AlertDialog.Builder(this).setTitle("Choose retained research setup")
                        .setItems(labels){_,index->restoreSetup(rows[index].getString("id"),enterCharacter=isCharacterEntry)}
                        .setNegativeButton("Cancel",null).show()
                }
            }
        }
    }
    private fun evidence(g:NexusNativeResearch.Grant):String{
        val providers=g.research.optJSONObject("webOriginalCapture")?.getJSONArray("providers")
        return "Evidence: "+g.sources.size+" Library sources · "+(providers?.length()?:0)+" HTTPS providers"
    }
    private fun startInvestigation(){
        val g=grant?:return;val uri=grantUri?:return;val file=target?:return
        val pk=packageKey?:return;val hk=hostKey?:return
        val deps=dependencies.toList();val cal=calibration?.let{JSONArray(it.toString())};val calUri=calibrationUri
        val body=column()
        if(!isCharacterEntry)text(body,"Operation")
        val group=RadioGroup(this).apply{orientation=LinearLayout.VERTICAL}
        val add=RadioButton(this).apply{id=android.view.View.generateViewId();text="Add series"}
        val update=RadioButton(this).apply{id=android.view.View.generateViewId();text="Update Characters in existing series"}
        val subject=RadioButton(this).apply{id=android.view.View.generateViewId();text="Find a Character by name";isEnabled=characterAuthority(g)}
        group.addView(add);group.addView(update);group.addView(subject)
        group.check(if(isCharacterEntry)subject.id else add.id)
        if(!isCharacterEntry)body.addView(group)
        val reference=EditText(this).apply{hint=if(isCharacterEntry)"Character name" else "Series title";isSingleLine=true;setText(intent.getStringExtra(CHARACTER_NAME).orEmpty())}
        val series=EditText(this).apply{
            hint="Series title";isSingleLine=true;setText(intent.getStringExtra(CHARACTER_SERIES).orEmpty())
            visibility=if(isCharacterEntry)android.view.View.VISIBLE else android.view.View.GONE
        }
        val watch=android.widget.CheckBox(this).apply{text="Watch this series for new Characters";visibility=android.view.View.GONE}
        val hours=EditText(this).apply{hint="Check every N hours";inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText("24");visibility=android.view.View.GONE}
        watch.setOnCheckedChangeListener{_,checked->hours.visibility=if(checked)android.view.View.VISIBLE else android.view.View.GONE}
        group.setOnCheckedChangeListener{_,selected->
            reference.hint=when(selected){subject.id->"Character name";update.id->"Exact SE identifier";else->"Series title"}
            series.visibility=if(selected==subject.id)android.view.View.VISIBLE else android.view.View.GONE
            watch.visibility=if(selected==update.id)android.view.View.VISIBLE else android.view.View.GONE
            if(selected!=update.id)watch.isChecked=false
        }
        val locale=EditText(this).apply{hint="Evidence language";isSingleLine=true;setText(java.util.Locale.getDefault().toLanguageTag())}
        body.addView(reference);body.addView(series);if(!isCharacterEntry){body.addView(locale);body.addView(watch);body.addView(hours)}
        text(body,evidence(g)+" · "+deps.size+" cooperating native files")
        g.research.optJSONObject("webOriginalCapture")?.getJSONArray("providers")?.let{providers->
            for(i in 0 until providers.length()){
                val provider=providers.getJSONObject(i)
                text(body,provider.getString("id")+" · "+provider.getString("api")+
                    "\nResearch rights: "+provider.getString("researchRightsReference"))
            }
        }
        text(body,"Use only these exact authorized sources. Investigation stops at owner review; no canonical write or construction is inferred.")
        val dialog=AlertDialog.Builder(this).setTitle(if(isCharacterEntry)"Find Character references" else "Start native investigation").setView(ScrollView(this).apply{addView(body)})
            .setNegativeButton("Cancel",null).setPositiveButton(if(isCharacterEntry)"Find references" else "Authorize and start",null).create()
        dialog.setOnShowListener{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val isSubject=group.checkedRadioButtonId==subject.id
                val requestedSeries=series.text.toString().trim().takeIf{isSubject&&it.isNotBlank()}
                if(isCharacterEntry&&requestedSeries==null){series.error="Enter the Character’s series title";return@setOnClickListener}
                val objective=try{NexusNativeResearchContinuation.Objective(
                    when(group.checkedRadioButtonId){
                        subject.id->NexusNativeResearchContinuation.CHARACTER_SUBJECT
                        update.id->"update-characters"
                        else->"add-series"
                    },
                    reference.text.toString().trim(),locale.text.toString().trim(),requestedSeries)
                }catch(e:Exception){reference.error=e.message?:"Check the Character, series and language";return@setOnClickListener}
                val watchHours=if(watch.isChecked)hours.text.toString().toLongOrNull() else null
                if(watch.isChecked&&(watchHours==null||watchHours<1)){hours.error="Enter a positive interval in hours";return@setOnClickListener}
                dialog.dismiss()
                if(watchHours!=null){
                    runOwner("Save recurring K07 roster investigation",{signal->
                        signal.throwIfCanceled()
                        NexusK07RosterWatch.start(this,objective.reference,objective.locale,watchHours)
                    }){showForm("Independent K07 series watch scheduled. Results appear in Identification.")}
                    return@setOnClickListener
                }
                runOwner("Retain and schedule authorized investigation",{signal->
                    signal.throwIfCanceled()
                    NexusNativeAcquisitionJobs.enqueueResearch(this,file,g,uri,pk,hk,deps,calUri,cal,objective)
                }){id->setupId=id;showForm("Investigation retained: "+id.take(12));showJobs()}
            }
        };dialog.show()
    }
    private fun showContent(root:android.view.View){
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window,false)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root){view,insets->
            val bars=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom)
            insets
        }
        setContentView(root)
        androidx.core.view.ViewCompat.requestApplyInsets(root)
    }
    private fun column()=LinearLayout(this).apply{
        orientation=LinearLayout.VERTICAL
        val pad=(16*resources.displayMetrics.density).toInt();setPadding(pad,pad,pad,pad)
    }
    private fun text(root:LinearLayout,value:String)=TextView(this).also{it.text=value;it.setTextIsSelectable(true);root.addView(it)}
    private fun button(root:LinearLayout,label:String,enabled:Boolean=true,action:()->Unit){
        root.addView(Button(this).apply{text=label;isEnabled=enabled;isAllCaps=false;setOnClickListener{action()}})
    }
    private fun showForm(message:String=""){
        if(isFinishing||isDestroyed)return
        val root=column()
        text(root,if(isCharacterEntry)"Find Character references" else "Series and character research").textSize=22f
        text(root,if(isCharacterEntry)"Enter a Character name and series. File Creator searches only your approved HTTPS sources and checks the actual references. Review comes before creating a signed file."
            else "Series rosters are maintained independently in Identification (K07). The retained E09 workspace below is optional research or construction, not a requirement for registering or updating a series.")
        if(!isCharacterEntry)button(root,"Add series and keep its roster updated in K07"){
            startActivity(android.content.Intent(this,NexusNativeMigrationActivity::class.java))
        }
        button(root,"Retained research jobs"){showJobs()}
        if(!isCharacterEntry)for(watch in NexusK07RosterWatch.rows(this).filter{it.optBoolean("enabled")}){
            text(root,"Roster watch · ${watch.optString("series")} · every ${watch.optLong("hours")} h\n${watch.optString("state")}")
            button(root,"Stop ${watch.optString("series")} watch"){NexusK07RosterWatch.stop(this,watch.getString("id"));showForm()}
        }

        val restored=retainedJob
        if(restored!=null){
            text(root,"Retained investigation: "+restored.optString("targetNamespace")+"\nRun: "+restored.getString("job"))
            val matched=NexusNativeResearchContinuation.retainedSummary(restored)
            if(restored.has("receipt")&&matched==null)
                text(root,"Summary unavailable for this run. Reopen the signed workspace to refresh.")
            matched?.let{receipt->
                text(root,"Last observed native phase: "+receipt.optString("phase")+" · checkpoint "+receipt.optLong("sequence"))
                if(receipt.has("candidateCount"))text(root,receipt.optInt("candidateCount").toString()+" proposed identities; review the actual originals.")
                receipt.optJSONObject("rosterWatchDelta")?.let{delta->
                    if(delta.has("unavailable"))text(root,delta.getString("unavailable")) else{
                        val fresh=delta.getJSONArray("newCandidates")
                        text(root,"${fresh.length()} new candidates against current K07 · ${delta.getInt("known")} known · ${delta.getInt("ambiguous")} ambiguous")
                        for(i in 0 until fresh.length())text(root,fresh.getJSONObject(i).getString("name"))
                    }
                }
                if(receipt.optString("phase")=="admitted"&&receipt.optBoolean("constructionQueueRetained")){
                    val choice=NexusNativeResearchContinuation.constructionRequest(restored)
                    if(choice==null)text(root,"Reopen the signed admission to recover the exact construction queue.")
                    else button(root,"Construct approved Characters"){startCollection(choice)}
                }
            }
            button(root,"New independent investigation from this opening"){
                setupId=restored.getString("id");retainedJob=null;advancedSetup=false;intent.removeExtra(EXTRA_JOB);showForm("Choose a new target. Retained research is unchanged.")
            }
        }else{
            button(root,if(isCharacterEntry)"Use approved online sources" else "Use retained setup"){chooseSetup()}
            if(grant==null||advancedSetup)
                button(root,"Configure owner research authority"){grantPicker.launch(arrayOf("application/json","text/*","application/octet-stream"))}
        }
        val g=grant
        if(g!=null){
            val ready=target!=null&&packageKey!=null&&hostKey!=null&&grantUri!=null
            if(restored==null){
                text(root,evidence(g))
                if(isCharacterEntry&&!characterAuthority(g))text(root,"Choose an HTTPS-only research approval. This lookup will not browse your Library.")
                button(root,if(isCharacterEntry)"Enter name and series" else "Start",ready&&(!isCharacterEntry||characterAuthority(g))){startInvestigation()}
                if(ready&&setupId==null)button(root,"Save this setup for future Characters"){
                    val file=checkNotNull(target);val uri=checkNotNull(grantUri)
                    val packageSigner=checkNotNull(packageKey);val hostSigner=checkNotNull(hostKey)
                    val deps=dependencies.toList();val cal=calibration?.let{JSONArray(it.toString())};val calUri=calibrationUri
                    runOwner("Save the exact existing research opening",{signal->
                        NexusNativeAcquisitionJobs.saveResearchSetup(this,file,g,uri,packageSigner,hostSigner,deps,calUri,cal,signal)
                    }){id->setupId=id;advancedSetup=false;showForm("Setup saved. No research or construction has started.")}
                }
                button(root,if(advancedSetup)"Hide setup details" else "Setup details"){
                    advancedSetup=!advancedSetup;showForm()
                }
            }
            if(restored!=null||advancedSetup||!ready){
            text(root,"E09 namespace: "+g.namespace+"\nSigned revision: "+g.revision)
            text(root,"Library sources: "+g.sources.size+" · construction authorized: "+g.sources.count{it.constructionReceipt!=null})
            for(source in g.sources){
                text(root,"Collection "+source.query.getString("collectionId")+"\n"+source.purposes.toString()+
                    "\nExpires "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(source.expires)))
            }
            g.research.optJSONObject("webOriginalCapture")?.getJSONArray("providers")?.let{providers->
                text(root,"Authorized HTTPS evidence sources: "+providers.length())
                for(i in 0 until providers.length()){
                    val provider=providers.getJSONObject(i)
                    text(root,provider.getString("id")+" · "+provider.getString("api")+"\n"+
                        "Research rights: "+provider.getString("researchRightsReference")+"\n"+
                        "Construction separately authorized: "+provider.optBoolean("constructionAuthorized")+"\n"+
                        "Expires "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(provider.getLong("expiresAtEpochMs"))))
                }
            }
            text(root,"Canonical admission separately requested: "+g.research.optBoolean("canonicalAdmissionGrant")+
                " · native verification required")
            if(restored==null){
            button(root,"Authorize and prepare exact research sources"){
                AlertDialog.Builder(this).setTitle("Authorize these exact original uses?")
                    .setMessage("Prepare only the listed Library snapshots and HTTPS permissions. Construction rights remain separate. No research or learning is executed.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Authorize"){_,_->
                        runOwner("Prepare or recover exact research sources",{s->NexusNativeResearch.prepare(this,g,s)}){
                            showForm(evidence(g)+" · "+it.length()+" Library snapshots retained")
                        }
                    }.show()
            }
            button(root,"Revoke these research source grants"){
                AlertDialog.Builder(this).setTitle("Revoke selected original-use authority?")
                    .setMessage("Retained research history is not deleted. Further use of these exact grants will be denied.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Revoke"){_,_->
                        runOwner("Revoke selected research grants",{signal->
                            NexusNativeResearch.revoke(this,g,signal)
                        }){showForm("Research authorization revoked")}
                    }.show()
            }
            button(root,"Adopt E09 working package"){packagePicker.launch(arrayOf("*/*"))}
            button(root,"Recover exact signed working package"){
                runOwner("Verify retained E09 baseline",{signal->
                    NexusNativeMigration.retainedBaseline(this,"E09",g.namespace,g.revision,g.trust,signal)
                        ?:error("No exact E09 baseline; adopt the authorized portable file first")
                }){target=it;showForm("Exact signed E09 recovered")}
            }
            text(root,target?.name?:"No working E09 selected")
            button(root,if(packageKey==null)"Select package signing key" else "Change selected package signing key"){packageKeyPicker.launch(arrayOf("*/*"))}
            button(root,if(hostKey==null)"Select separate research host signing key" else "Change research host signing key"){hostKeyPicker.launch(arrayOf("*/*"))}
            button(root,"Select cooperating native files ("+dependencies.size+")"){dependencyPicker.launch(arrayOf("*/*"))}
            if(g.research.optJSONObject("portraitCalibrationCapture")?.optBoolean("enabled")==true)
                button(root,"Select separately signed calibration rights ("+(calibration?.length()?:0)+")"){
                    calibrationPicker.launch(arrayOf("application/json","text/*","application/octet-stream"))
                }
            }
            }
            button(root,if(restored==null)"Open authorized native research workspace" else "Open exact retained native review",
                target!=null&&packageKey!=null&&hostKey!=null){
                val file=checkNotNull(target);val pk=checkNotNull(packageKey);val hk=checkNotNull(hostKey)
                val deps=dependencies.toList();val rights=calibration?.let{JSONArray(it.toString())}
                AlertDialog.Builder(this).setTitle("Open exact E09 revision?")
                    .setMessage("This authorizes the selected native research opening. Native actions remain owner-controlled in the research pane.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Open"){_,_->
                        var atOpening:String?=null
                        runOwner("Open signed native research workspace",{s->
                            if(restored!=null){
                                val latest=checkNotNull(NexusNativeAcquisitionJobs.read(this,restored.getString("id")))
                                require(latest.getLong("generation")==restored.getLong("generation")&&
                                    latest.getString("state") !in setOf("queued","running","waiting")){"Research job changed; reopen its current record"}
                            }
                            val session=NexusNativeResearch.open(this,file,g,pk,hk,deps,rights,s)
                            try{
                                if(restored!=null){
                                    val exact=researchScope(restored,g)
                                    val report=JSONObject(session.runtime.request(exact.request("inspect").toString()))
                                    exact.check(report)
                                    atOpening=NexusNativeResearchContinuation.reviewAtOpening(report,
                                        g.research.opt("ownerSubmissionGrant")==true)
                                    NexusNativeAcquisitionJobs.observeResearch(this,restored,report)
                                }
                                s.throwIfCanceled();session
                            }catch(problem:Throwable){session.close();throw problem}
                        }){opened->showNative(opened,atOpening)}
                    }.show()
            }
        }
        status=text(root,message)
        button(root,"Done"){finish()}
        showContent(ScrollView(this).apply{addView(root)})
    }
    private fun <T> runOwner(label:String,work:(CancellationSignal)->T,done:(T)->Unit){
        if(operation!=null)return
        val signal=CancellationSignal();operation=signal
        val root=column()
        text(root,label)
        status=text(root,"Working on the selected operation")
        button(root,"Cancel"){signal.cancel();status?.text="Cancelling at a safe boundary"}
        showContent(root)
        worker.execute{
            try{
                val result=work(signal)
                runOnUiThread{
                    operation=null
                    if(isDestroyed||isFinishing||signal.isCanceled){
                        if(result is NexusNativeResearch.Session)runCatching{result.close()}
                        if(!isDestroyed&&!isFinishing)showForm("Operation cancelled")
                    }else done(result)
                }
            }catch(e:Exception){
                runOnUiThread{operation=null;if(!isDestroyed&&!isFinishing)showForm(
                    if(signal.isCanceled)"Operation cancelled" else e.message?:"Native research opening failed")}
            }
        }
    }
    private fun researchScope(record:JSONObject,g:NexusNativeResearch.Grant)=NexusNativeResearchContinuation.Scope(
        record.getString("job"),g.namespace,g.revision,NexusNativeResearchContinuation.Objective.parse(record.getJSONObject("researchObjective")))
    private fun showNative(opened:NexusNativeResearch.Session,atOpening:String?){
        session=opened
        val root=column()
        val view=PackageView(this,opened.runtime);nativeView=view
        val job=retainedJob
        if(job!=null){
            text(root,"Exact retained run: "+job.getString("job"))
            atOpening?.let{text(root,it)}
            button(root,"Open Character research review"){
                view.openResearchRun(job.getString("job"))
            }
        }else button(root,"Open series and character research"){view.openResearch()}
        button(root,"Close native workspace"){
            closeNative();showForm("Workspace closed. Native research journal retained.")
        }
        root.addView(view,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f))
        showContent(root);view.refresh()
    }
    private fun closeNative(){
        val view=nativeView;nativeView=null
        val opened=session;session=null
        val job=retainedJob;val g=grant
        if(view!=null)view.closeWithRelease{
            try{
                if(opened!=null&&job!=null&&g!=null){
                    val exact=researchScope(job,g)
                    val report=JSONObject(opened.runtime.request(exact.request("inspect").toString()))
                    exact.check(report)
                    val saved=NexusNativeAcquisitionJobs.observeResearch(applicationContext,job,report)
                    val fresh=NexusNativeAcquisitionJobs.read(applicationContext,job.getString("id"))
                    runOnUiThread{
                        if(!isFinishing&&!isDestroyed&&operation==null&&nativeView==null&&retainedJob===job){
                            retainedJob=fresh
                            showForm(when{
                                fresh==null->"Retained investigation unavailable. Reopen research jobs."
                                !saved->"The retained job changed. Reopen the current checkpoint before continuing."
                                else->"Signed observation retained at checkpoint "+report.getLong("sequence")+"."
                            })
                        }
                    }
                }
            }catch(e:Exception){
                android.util.Log.w("NexusNativeResearch","Signed review observation deferred",e)
                runOnUiThread{
                    if(!isFinishing&&!isDestroyed&&operation==null&&nativeView==null&&job!=null&&retainedJob===job)
                        showForm("Could not refresh the signed observation. Reopen the retained investigation to retry.")
                }
            }
            finally{runCatching{opened?.close()}.onFailure{
                android.util.Log.w("NexusNativeResearch","Native research resources could not all close",it)
            }}
        }else opened?.close()
    }
    override fun onStop(){operation?.cancel();session?.runtime?.cancel();super.onStop()}
    override fun onDestroy(){operation?.cancel();closeNative();worker.shutdown();super.onDestroy()}
}
