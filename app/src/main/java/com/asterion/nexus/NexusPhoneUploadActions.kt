package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.asterion.videoflow.MainActivity
import com.azrael.pixivdumpsync.AppPower
import com.azrael.pixivdumpsync.NduCloudQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private class PhoneDocuments:ActivityResultContracts.OpenMultipleDocuments(){
    override fun createIntent(context:Context,input:Array<String>):Intent=
        super.createIntent(context,input).putExtra(Intent.EXTRA_LOCAL_ONLY,true)
}

/** The destination is captured before leaving for DocumentsUI. A restored
 * picker result must not inherit whichever folder happens to be open. */
@Composable
internal fun rememberPhoneUploadPicker(a:Activity,onEnqueued:(()->Unit)?=null):(String,String,Long?)->Unit{
    if(onEnqueued!=null&&a is ComponentActivity){
        val updated by rememberUpdatedState<()->Unit>(onEnqueued)
        // Only this current board can change its filters. The worker never
        // holds a callback or references an old Activity through rotation.
        LaunchedEffect(a){
            val session=ViewModelProvider(a)[NexusUploadPreparation::class.java]
            a.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
                session.state.map{it?.takeIf{frame->frame.report!=null}?.ticket}
                    .distinctUntilChanged().collect{if(it!=null)updated()}
            }
        }
    }
    var browser by rememberSaveable{mutableStateOf("")}
    var label by rememberSaveable{mutableStateOf("")}
    var upload by rememberSaveable{mutableStateOf("")}
    var path by rememberSaveable{mutableStateOf("")}
    var id by rememberSaveable{mutableLongStateOf(0L)}
    var policy by rememberSaveable{mutableLongStateOf(0L)}
    var deferred by rememberSaveable{mutableStateOf(false)}
    val launcher=rememberLauncherForActivityResult(PhoneDocuments()){selection->
        val folder=NexusPhoneUpload.Folder(browser,label,upload,path,id,policy,deferred)
        browser="";label="";upload="";path="";id=0L
        if(selection.isNotEmpty()){
            if(folder.id>0)NexusPhoneUploadActions.selected(a,folder,selection.distinct(),onEnqueued)
            else NexusPhoneUploadActions.notice(a,"Reopen the destination and select the files again.")
        }
    }
    return {owner,target,expected->
        if(id<=0L)NexusPhoneUploadActions.destination(a,owner,target,expected){folder->
            browser=folder.browser;label=folder.label;upload=folder.upload;path=folder.path;id=folder.id;policy=folder.policy
            deferred=folder.deferred
            try{launcher.launch(arrayOf("*/*"))}
            catch(_:Exception){id=0L;NexusPhoneUploadActions.notice(a,"The system file picker is unavailable.")}
        }
    }
}

internal object NexusPhoneUploadActions {
    private val worker=Executors.newSingleThreadExecutor()
    private fun active(a:Activity)=!a.isFinishing&&!a.isDestroyed
    private const val PREPARATION_MARKER="nexus.phone-upload.outcome"
    /** Install once after super.onCreate. The saved bit is evidence that
     * a check was on screen, never permission to prepare another upload. */
    @JvmStatic fun attach(owner:ComponentActivity,history:Boolean=false){
        val session=ViewModelProvider(owner)[NexusUploadPreparation::class.java]
        val restored=owner.savedStateRegistry.consumeRestoredStateForKey(PREPARATION_MARKER)
        session.attach(restored?.getBoolean("unfinished")==true)
        owner.savedStateRegistry.registerSavedStateProvider(PREPARATION_MARKER){
            Bundle().apply{if(session.state.value!=null)putBoolean("unfinished",true)}
        }
        owner.lifecycleScope.launch{
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
                var dialog:AlertDialog?=null
                var showing:NexusUploadPreparation.Ticket?=null
                try{
                    session.state.collect{frame->
                        if(!active(owner))return@collect
                        when{
                            frame==null->{
                                dialog?.dismiss()
                                dialog=null
                                showing=null
                            }
                            frame.report!=null->{
                                dialog?.dismiss()
                                dialog=outcome(owner,frame.report,history){session.acknowledge(frame)}
                            }
                            else->{
                                val ticket=frame.ticket
                                if(showing!==ticket){
                                    dialog?.dismiss()
                                    val progress=AlertDialog.Builder(owner).setTitle("Preparing uploads")
                                        .setMessage(frame.progress).setCancelable(false)
                                        .setNegativeButton("Stop",null).show()
                                    showing=ticket
                                    progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
                                        it.isEnabled=false
                                        session.stop(ticket)
                                    }
                                    dialog=progress
                                }
                                dialog?.setMessage(frame.progress)
                                dialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled=!ticket.stopped()
                            }
                        }
                    }
                }finally{
                    // Losing the window is not an owner Stop or response.
                    dialog?.dismiss()
                }
            }
        }
    }
    fun notice(a:Activity,reason:String){
        if(active(a))AlertDialog.Builder(a).setTitle("TeraBox upload").setMessage(reason)
            .setPositiveButton("Close",null).show()
    }

    private fun <T> task(a:Activity,title:String,message:String,problem:String,
                         action:(()->Boolean,(String)->Unit)->T,finished:(()->Unit)?=null,success:(T)->Unit){
        if(!active(a))return
        val stop=AtomicBoolean(false)
        val dialog=AlertDialog.Builder(a).setTitle(title).setMessage(message).setCancelable(false)
            .setNegativeButton("Stop",null).show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
            stop.set(true);it.isEnabled=false;dialog.setMessage("Stopping preparation. Any already queued uploads remain in Upload history.")
        }
        worker.execute{
            fun stopped()=stop.get()||!active(a)
            // A fast local hash can report several times per frame. Keep
            // Stop responsive without queuing a Runnable for each sample.
            val pending=java.util.concurrent.atomic.AtomicReference<String?>(null)
            val result=runCatching{action(::stopped){text->
                if(pending.getAndSet(text)==null)a.runOnUiThread{
                    val latest=pending.getAndSet(null)
                    if(latest!=null&&dialog.isShowing&&!stopped())dialog.setMessage(latest)
                }
            }}
            a.runOnUiThread{
                if(!active(a))return@runOnUiThread
                dialog.dismiss()
                finished?.invoke()
                if(stop.get())notice(a,"Preparation stopped. Check Upload history for any requests already queued.")
                else result.onSuccess(success).onFailure{
                    notice(a,(it as? NexusPhoneUpload.Refused)?.reason?:problem)
                }
            }
        }
    }

    fun destination(a:Activity,browser:String,path:String,expected:Long?,done:(NexusPhoneUpload.Folder)->Unit){
        task(a,"Upload to TeraBox","Checking the selected account and folder…",
            "The destination could not be verified. Check this account or refresh the folder.",{stop,_->
            val context=a.applicationContext
            if(!com.azrael.pixivdumpsync.NduSettings.hasAccount(context,browser)){
                val shown=NexusCloudAccess(context,true).read()
                if(shown.reusableSingleBrowser()&&shown.accounts.single().scope==browser){
                    check(!stop())
                    NexusCloudPublication.reuseSingleBrowserForUpload(context,shown,stop)
                    check(!stop())
                }
            }
            NexusPhoneUpload.folder(context,browser,path,expected)
        },success=done)
    }

    fun selected(a:Activity,folder:NexusPhoneUpload.Folder,uris:List<Uri>,onEnqueued:(()->Unit)?){
        task(a,"Review files","Checking selected phone files. Nothing has been sent.",
            "The selection or access changed. Reopen the folder and choose the files again. Nothing was queued.",{stop,status->
            val c=a.applicationContext
            val guard=NexusPhoneUpload.batchGuard(c,folder,stop)
            NexusPhoneUpload.inspectPicked(uris.size,guard){index->
                val heading="Checking file ${index+1} of ${uris.size} on this phone"
                status(heading+"…")
                NexusPhoneUpload.inspect(c,uris[index],folder,stop){bytes,total->
                    guard()
                    val extent=if(total>0L)" / "+NexusDownloadMeter.size(total) else " checked"
                    status(heading+"\n"+NexusDownloadMeter.size(bytes)+extent)
                }
            }.also{NexusPhoneUpload.requireSelectionGrants(c,uris);guard()}
        }){checked->
            reviewedSelection(a,folder,uris.size,checked,onEnqueued){"File $it"}
        }
    }

    private fun reviewedSelection(a:Activity,folder:NexusPhoneUpload.Folder,selected:Int,
                                  checked:NexusPhoneUpload.Inspection<NexusPhoneUpload.Original>,
                                  onEnqueued:(()->Unit)?,label:(Int)->String){
        val unavailable=checked.unavailable.entries.toList()
        if(unavailable.isEmpty()){namedFiles(a,folder,checked.ready,onEnqueued);return}
        val count=checked.ready.size
        val dialog=AlertDialog.Builder(a).setTitle("$count of $selected available")
            .fileList("Nothing has been queued. These selections cannot be included:",unavailable.size){index->
                val (ordinal,reason)=unavailable[index]
                label(ordinal)+"\n"+reason
            }.setNegativeButton(if(count==0)"Close" else "Cancel",null)
        if(count>0)dialog.setPositiveButton("Review $count available"){_,_->
            namedFiles(a,folder,checked.ready,onEnqueued)
        }
        dialog.show()
    }

    /** Caller passes an owned final publication, not an arbitrary content
     * URI, a learning manifest or an unchecked file under its directory. */
    fun offerVerified(activity:Activity,uri:Uri,name:String,mime:String,bytes:Long,sha256:String){
        val a=activity
        task(a,"Upload to TeraBox","Checking the finished output…",
            "This output is unavailable or changed. Reopen the finished result.",{_,_->
            val (saved,file)=NexusIntegratedResults.resolve(a.applicationContext,uri)
            val ext=saved.file.substringAfterLast('.')
            check(ext in setOf("png","apng","wav","glb","txt")&&saved.bytes==bytes&&saved.sha==sha256&&
                saved.mime==mime&&name==saved.name+"."+ext)
            NexusIntegratedResults.verify(file,saved)
            NexusPhoneUpload.Original(uri,name,mime,bytes,sha256)
        }){item->chooseName(a,item)}
    }

    fun offerLibrary(a:Activity,uri:Uri,expected:NexusRegistry.Item){
        task(a,"Upload to TeraBox","Checking the selected local original…",
            "The selected original changed. Reopen this file from the Library.",{_,_->
            NexusPhoneUpload.library(a.applicationContext,uri).also{item->
                check(NexusRegistry.sameDeviceChoice(expected,checkNotNull(item.registered)))
            }
        }){item->chooseName(a,item)}
    }

    /** Library originals are private locations, not system-picker documents.
     * Preserve owner selection order (including same-byte aliases), and use
     * the same exact destination and one-time outbox as Upload from phone. */
    fun offerLibraryBatch(a:Activity,selection:List<NexusRegistry.Item>){
        if(selection.isEmpty())return
        val chosen=selection.toList()
        NexusMixedStorageActions.chooseCloudFolder(a){browser,path,id->
            destination(a,browser,path,id){folder->
                task(a,"Review Library files","Checking selected originals. Nothing has been sent.",
                    "The selection or access changed. Reopen this Library folder and try again. Nothing was queued.",{stop,status->
                    val c=a.applicationContext
                    val guard=NexusPhoneUpload.batchGuard(c,folder,stop)
                    NexusPhoneUpload.inspectPicked(chosen.size,guard){index->
                        val item=chosen[index]
                        if(index%16==0||index==chosen.lastIndex)
                            status("Checking original "+(index+1)+" of "+chosen.size+"…")
                        if(!NexusPhoneUpload.libraryCandidate(item))
                            throw NexusPhoneUpload.Refused("Only independent local originals can be sent here. Use the finished result for an edition.")
                        NexusPhoneUpload.library(c,NexusLibraryProvider.uriForItem(c,item)).also{reviewed->
                            if(!NexusRegistry.sameDeviceChoice(item,checkNotNull(reviewed.registered)))
                                throw NexusPhoneUpload.Refused("This original changed. Select it from the Library again.")
                        }
                    }
                }){checked->
                    reviewedSelection(a,folder,chosen.size,checked,null){ordinal->
                        val item=chosen[ordinal-1]
                        "$ordinal · "+NexusCloudTreeActions.literal(item.displayName)
                    }
                }
            }
        }
    }

    fun offerEdition(a:Activity,uri:Uri){
        task(a,"Upload to TeraBox","Checking the finished edition…",
            "Reopen the completed MP4, accepted English book or clean comic release. Drafts cannot be uploaded here.",{_,_->
            NexusPhoneUpload.edition(a.applicationContext,uri)
        }){item->chooseName(a,item)}
    }

    /** Name edits affect only the reviewed remote copy, never the source,
     * extension, byte commitment, or filename of a prior request. */
    private fun chooseName(a:Activity,item:NexusPhoneUpload.Original){
        edit(a,item,"TeraBox filename","Choose folder"){edited->
            NexusMixedStorageActions.chooseCloudFolder(a){browser,path,id->
                destination(a,browser,path,id){folder->namedFiles(a,folder,listOf(edited))}
            }
        }
    }

    private fun edit(a:Activity,item:NexusPhoneUpload.Original,title:String,confirm:String,
                     back:(()->Unit)?=null,
                     done:(NexusPhoneUpload.Original)->Unit){
        val initial=item.name.takeIf(NexusPhoneUpload::displayable).orEmpty()
        val dot=item.name.lastIndexOf('.')
        val suffix=if(dot in 1 until item.name.lastIndex)
            item.name.substring(dot).takeIf{NexusPhoneUpload.legalName("a"+it)}.orEmpty() else ""
        val field=android.widget.EditText(a).apply{
            setSingleLine()
            setText(initial.removeSuffix(suffix));setSelection(text.length)
            hint="Remote filename"
        }
        val source=(item.pickedName?:item.registered?.displayName)?.let{NexusCloudTreeActions.literal(it)+" · "+NexusDownloadMeter.size(item.bytes)+" · SHA-256 "+item.sha.take(10)+"…\n\n"}.orEmpty()
        val help=if(suffix.isEmpty())"Only the new remote copy uses this name."
            else "Enter the name without $suffix. Nexus keeps the extension and the original file."
        val dialog=AlertDialog.Builder(a).setTitle(title)
            .setMessage(source+help)
            .setView(field).setPositiveButton(confirm,null)
            .setNegativeButton(if(back==null)"Cancel" else "Back"){_,_->back?.invoke()}
            .setOnCancelListener{back?.invoke()}.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val base=field.text.toString()
            val name=base+suffix
            if(base.isBlank()||!NexusPhoneUpload.legalName(name)){
                field.error="Use a distinct name without slashes, repeated dots, hidden controls or a reserved staging name. Limit: 180 characters including the extension."
                return@setOnClickListener
            }
            dialog.dismiss()
            done(item.copy(name=name))
        }
    }

    private fun editAt(a:Activity,folder:NexusPhoneUpload.Folder,items:List<NexusPhoneUpload.Original>,index:Int,title:String,
                       onEnqueued:(()->Unit)?,back:(()->Unit)?=null){
        edit(a,items[index],title,"Review",back){edited->
            namedFiles(a,folder,items.toMutableList().apply{set(index,edited)},onEnqueued)
        }
    }

    /** A rename is a new, explicit request, not a mutation of a held row.
     * Reopen only an exact in-place source. A picker upload instead needs
     * the owner's fresh device selection; its private stage is not a grant. */
    fun renameHeld(a:Activity,row:NduCloudQueue.NexusPublication,browser:String,shown:NexusCloudAccess.Snapshot){
        val c=a.applicationContext
        task(a,"Choose new name","Checking the original and destination…",
            "The original, request or destination changed. Refresh Upload history or reselect the file.",{stop,_->
            val directory=NexusCloudAccess(c,true)
            val power=AppPower.ticket(c)
            fun current(){
                check(!stop()&&AppPower.current(c,power)&&shown.sameDownloadSettings(directory.read()))
                check(shown.uploadScopes[browser]==row.scope&&browser in shown.available)
                check(row.obligationKey.startsWith("phone-upload:")&&row.error==NduCloudQueue.PHONE_NAME_HOLD&&
                    row.providerHold<=System.currentTimeMillis()&&row.state in setOf("PENDING","VERIFY_PENDING"))
                NduCloudQueue(c).use{check(it.publication(row.ledgerId)==row)}
            }
            current()
            val sha=checkNotNull(Uri.parse(row.uri).lastPathSegment)
            check(NexusLibraryProvider.uriFor(c,sha).toString()==row.uri)
            val saved=checkNotNull(NexusRegistry(c).findLocation(checkNotNull(row.editionLocation),sha))
            val uri=NexusLibraryProvider.uriForItem(c,saved)
            val item=when(saved.sourceKind){
                "document","torrent-local","device-direct"->NexusPhoneUpload.library(c,uri)
                else->NexusPhoneUpload.edition(c,uri)
            }
            check(NexusRegistry.sameDeviceChoice(saved,checkNotNull(item.registered)))
            val folder=NexusPhoneUpload.folder(c,browser,checkNotNull(row.destination),checkNotNull(row.folderId))
            check(folder.upload==row.scope&&folder.policy==shown.epoch)
            current()
            folder to item.copy(name=row.name)
        }){(folder,item)->editAt(a,folder,listOf(item),0,"New TeraBox filename",null)}
    }

    private data class Prepared(val request:NexusPhoneUpload.Request?=null,
        val names:NexusUploadBatchNames.Plan?=null,val reduce:String?=null)

    private fun namedFiles(a:Activity,folder:NexusPhoneUpload.Folder,items:List<NexusPhoneUpload.Original>,onEnqueued:(()->Unit)?=null){
        task<Prepared>(a,"Upload to TeraBox","Checking filenames, access and storage…",
            "Cannot prepare this selection. Reopen the folder and try again.",{stop,_->
            val guard=NexusPhoneUpload.batchGuard(a.applicationContext,folder,stop)
            guard()
            val local=NexusUploadBatchNames.propose(items.map{it.name},stop)
            val names=if(local.issue>=0)local else NduCloudQueue(a.applicationContext).use{queue->
                val selected=items.indices.associateBy{index->
                    if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                    val item=items[index]
                    val uri=NexusLibraryProvider.uriFor(a.applicationContext,item.sha)
                    NduCloudQueue.PhoneSubject(item.name,uri.toString(),item.libraryId)
                }
                val held=queue.firstHeldPhoneName(folder.upload,folder.path,folder.id,selected,stop)
                if(held>=0)NexusUploadBatchNames.Plan(held,held=true) else local
            }
            guard()
            if(names.issue>=0)Prepared(names=names)
            else try{
                Prepared(request=NexusPhoneUpload.review(a.applicationContext,folder,items,stop))
            }catch(refused:NexusPhoneUpload.Refused){
                if(!refused.canReduce)throw refused
                Prepared(reduce=refused.reason)
            }
        }){prepared->
            when{
                prepared.request!=null->review(a,prepared.request,onEnqueued)
                prepared.reduce!=null->AlertDialog.Builder(a).setTitle("Choose a smaller upload")
                    .setMessage(prepared.reduce+"\n\nNothing was queued.")
                    .setPositiveButton("Choose files"){_,_->editBatch(a,folder,items,onEnqueued)}
                    .setNegativeButton("Cancel",null).show()
                else->reviewNames(a,folder,items,checkNotNull(prepared.names),onEnqueued)
            }
        }
    }

    private fun reviewNames(a:Activity,folder:NexusPhoneUpload.Folder,items:List<NexusPhoneUpload.Original>,
                            names:NexusUploadBatchNames.Plan,onEnqueued:(()->Unit)?){
        val index=names.issue
        val changes=names.changes.entries.toList()
        if(names.held){
            val title="TeraBox name in use"
            val dialog=AlertDialog.Builder(a).setTitle(title)
                .setMessage(NexusCloudTreeActions.literal(folder.path)+"\n"+describe(items[index],index,items.size)+
                    "\n\nAn earlier upload found a different file under this name in the selected folder. "+
                    "Choose a new remote name, or retry the earlier request in Upload history if you moved the other file. Nothing was queued.")
                .setPositiveButton("Edit name"){_,_->editAt(a,folder,items,index,title,onEnqueued){
                    reviewNames(a,folder,items,names,onEnqueued)
                }}.setNegativeButton("Cancel",null)
            if(items.size>1)dialog.setNeutralButton("Choose files"){_,_->editBatch(a,folder,items,onEnqueued,index)}
            dialog.show()
            return
        }
        if(changes.isEmpty()){
            val title=if(NexusPhoneUpload.legalName(items[index].name))"Duplicate TeraBox name" else "Choose a valid TeraBox name"
            if(items.size==1)editAt(a,folder,items,index,title,onEnqueued)
            else AlertDialog.Builder(a).setTitle(title).setMessage(describe(items[index],index,items.size)+
                "\n\nRename this remote copy or leave it out. Nothing was queued.")
                .setPositiveButton("Rename"){_,_->editAt(a,folder,items,index,title,onEnqueued){
                    reviewNames(a,folder,items,names,onEnqueued)
                }}.setNeutralButton("Choose files"){_,_->editBatch(a,folder,items,onEnqueued,index)}
                .setNegativeButton("Cancel",null).show()
            return
        }
        AlertDialog.Builder(a).setTitle("Matching filenames")
            .fileList("Keep each first name and number these remote copies? Local files stay unchanged. Review the full upload next.",
                changes.size){i->
                val (position,replacement)=changes[i]
                describe(items[position].copy(name=replacement),position,items.size)
            }
            .setPositiveButton("Use for review"){_,_->
                namedFiles(a,folder,items.mapIndexed{i,item->
                    names.changes[i]?.let{item.copy(name=it)}?:item
                },onEnqueued)
            }.setNeutralButton("Edit files"){_,_->editBatch(a,folder,items,onEnqueued,index)}
            .setNegativeButton("Cancel",null).show()
    }

    private fun describe(file:NexusPhoneUpload.Original,index:Int,count:Int)=buildString{
        if(count>1)append(index+1).append(" · ")
        (file.pickedName?:file.registered?.displayName)?.takeIf{it!=file.name}?.let{
            append(NexusCloudTreeActions.literal(it)).append(" → ")
        }
        append(NexusCloudTreeActions.literal(file.name)).append(" · ").append(NexusDownloadMeter.size(file.bytes))
    }

    /** Keep all edits private to this dialog. Its only forward action
     * repeats the account, folder, grant, name and space checks. */
    private fun editBatch(a:Activity,folder:NexusPhoneUpload.Folder,files:List<NexusPhoneUpload.Original>,
                          onEnqueued:(()->Unit)?,focus:Int=0,back:(()->Unit)?=null){
        if(!active(a))return
        val edited=files.toMutableList()
        val included=BooleanArray(files.size){true}
        var selectedCount=files.size
        var bytes=files.sumOf{it.bytes}
        lateinit var dialog:AlertDialog
        fun refresh(){
            dialog.setTitle("Selected "+selectedCount+" / "+files.size+" · "+NexusDownloadMeter.size(bytes))
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=selectedCount>0
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).text=if(selectedCount>0)"Clear" else "Select all"
        }
        val rows=object:android.widget.BaseAdapter(){
            override fun getCount()=edited.size
            override fun getItem(position:Int)=edited[position]
            override fun getItemId(position:Int)=position.toLong()
            override fun getView(position:Int,convertView:android.view.View?,parent:android.view.ViewGroup):android.view.View{
                val row=convertView as? android.widget.LinearLayout?:android.widget.LinearLayout(a).apply{
                    orientation=android.widget.LinearLayout.HORIZONTAL
                    gravity=android.view.Gravity.CENTER_VERTICAL
                    val pad=com.azrael.pixivdumpsync.NocturneDesign.px(a,8)
                    setPaddingRelative(pad,pad,pad,pad)
                    addView(android.widget.CheckBox(a).apply{setSingleLine(false)},
                        android.widget.LinearLayout.LayoutParams(0,-2,1f))
                    addView(android.widget.Button(a).apply{text="Rename"})
                }
                val file=getItem(position)
                val include=row.getChildAt(0) as android.widget.CheckBox
                include.setOnCheckedChangeListener(null)
                include.text=describe(file,position,edited.size)
                include.isChecked=included[position]
                include.setOnCheckedChangeListener{_,selected->
                    if(included[position]!=selected){
                        included[position]=selected
                        selectedCount+=if(selected)1 else -1
                        bytes+=if(selected)file.bytes else -file.bytes
                        refresh()
                    }
                }
                val rename=row.getChildAt(1)
                rename.contentDescription="Rename remote copy "+(position+1)+" of "+edited.size
                rename.setOnClickListener{
                    edit(a,file,"Remote filename · "+(position+1)+" of "+edited.size,"Done"){next->
                        edited[position]=next
                        notifyDataSetChanged()
                    }
                }
                return row
            }
        }
        dialog=AlertDialog.Builder(a).setTitle("Choose files and names").setAdapter(rows,null)
            .setNeutralButton("Clear",null)
            .setPositiveButton("Review",null)
            .setNegativeButton(if(back==null)"Cancel" else "Back"){_,_->back?.invoke()}
            .setOnCancelListener{back?.invoke()}.show()
        dialog.listView.setSelection(focus)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener{
            val all=selectedCount==0
            included.fill(all)
            selectedCount=if(all)edited.size else 0
            bytes=if(all)edited.sumOf{it.bytes} else 0L
            rows.notifyDataSetChanged()
            refresh()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            if(selectedCount>0){
                dialog.dismiss()
                namedFiles(a,folder,edited.filterIndexed{i,_->included[i]},onEnqueued)
            }
        }
        refresh()
    }

    private fun review(a:Activity,request:NexusPhoneUpload.Request,onEnqueued:(()->Unit)?){
        if(!active(a))return
        val folder=request.folder
        val files=request.originals
        val total=NexusDownloadMeter.size(files.sumOf{it.bytes})
        val detail=buildString{
            append(NexusCloudTreeActions.literal(folder.label)).append(" · ")
                .append(NexusCloudTreeActions.literal(folder.path)).append("\n\n")
            if(folder.deferred)append("No connection. Nexus will verify this exact folder when you reconnect. A replacement with the same name will not be used.\n\n")
            append(if(files.all{it.libraryId!=null})"Nexus verifies the Library original in place before sending it. "
                else "Nexus checks a private copy of each file before sending it. The original stays in place. ")
            if(files.any{it.edition&&it.mime in setOf("application/epub+zip",NexusDocxEdition.MIME)})
                append("Sends the whole document, including embedded resources, comments and metadata. ")
            if(files.any{it.edition&&it.mime=="application/vnd.comicbook+zip"})
                append("Sends the clean CBZ release, not the lettering draft or its private review records. ")
            append("Only these files may be sent and retried in the background. Automatic saving stays unchanged. ")
            append("No overwrites. Saved means TeraBox bytes matched the original.")
        }
        AlertDialog.Builder(a).setTitle("Upload "+files.size+" · $total?").fileList(detail,files.size){index->
            describe(files[index],index,files.size)
        }.setNeutralButton(if(files.size==1)"Edit name" else "Edit files"){_,_->
                if(files.size==1)editAt(a,folder,files,0,"TeraBox filename",onEnqueued){review(a,request,onEnqueued)}
                else editBatch(a,folder,files,onEnqueued){review(a,request,onEnqueued)}
            }
            .setNegativeButton("Cancel",null).setPositiveButton("Queue upload"){_,_->enqueue(a,request,onEnqueued)}.show()
    }

    /** File batches can run to thousands of rows. Ask Android to measure
     * only the visible rows; never lay out one TextView for an entire list.
     * Edit choices deliberately share the same source and destination labels. */
    private class Lines(private val size:Int,private val selectable:((Int)->Boolean)?=null,
                        private val line:(Int)->String):android.widget.BaseAdapter(){
        override fun getCount()=size
        override fun getItem(position:Int)=line(position)
        override fun getItemId(position:Int)=position.toLong()
        override fun areAllItemsEnabled()=selectable==null
        override fun isEnabled(position:Int)=selectable?.invoke(position)?:true
        override fun getView(position:Int,convertView:android.view.View?,parent:android.view.ViewGroup):android.view.View{
            val row=convertView as? android.widget.TextView?:android.widget.TextView(parent.context).apply{
                val design=com.azrael.pixivdumpsync.NocturneDesign
                val side=design.px(context,22)
                val top=design.px(context,12)
                setPaddingRelative(side,top,side,top)
                minHeight=design.px(context,48)
                textSize=16f
                gravity=android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                setSingleLine(false)
                importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
            }
            row.text=getItem(position)
            return row
        }
    }

    private fun AlertDialog.Builder.fileList(header:String,count:Int,line:(Int)->String):AlertDialog.Builder{
        if(count==1)return setMessage(header+"\n\n"+line(0))
        return setAdapter(Lines(count+1){index->if(index==0)header else line(index-1)},null)
    }

    internal fun summary(row:NduCloudQueue.NexusPublication):String=when{
        row.state=="CANCELLED"->"Previously cancelled · not restarted. Choose a new remote name or folder to send a separate copy."
        row.state=="PAUSED"->"Paused · resume in Upload history"
        row.error==NduCloudQueue.PHONE_NAME_HOLD->"Name in use · choose another name or retry in Upload history after moving the other file"
        row.error==NduCloudQueue.EDITION_HOLD->"Held · reopen the selected original or approved edition before retrying"
        row.state=="VERIFIED"&&row.receiptValid->"Existing verified receipt"
        row.state=="VERIFIED"||row.state=="VERIFY_PENDING"->"Needs verification"
        row.state=="PENDING"->"In upload queue"
        else->"Review in Upload history"
    }

    private fun prepare(c:Context,request:NexusPhoneUpload.Request,power:Any,stop:()->Boolean,
                        status:(String)->Unit):NexusUploadPreparation.Report{
        val items=request.originals
        val rows=ArrayList<String>(items.size)
        val requests=mutableMapOf<Int,NexusUploadRequestLink>()
        try{
            if(stop())throw java.io.InterruptedIOException()
            if(AppPower.requestGeneration()!==power||!AppPower.enabled(c))throw SecurityException()
            // A short off/on sequence must not restart work approved before
            // the power change, even between two read callbacks.
            val interrupted={
                if(AppPower.requestGeneration()!==power)throw SecurityException()
                stop()
            }
            val guard=NexusPhoneUpload.batchGuard(c,request.folder,interrupted)
            guard()
            NexusPhoneUpload.requirePickedGrants(c,items)
            for((index,item) in items.withIndex()){
                guard()
                val display=NexusCloudTreeActions.literal(item.name)
                try{
                    val result=NexusPhoneUpload.prepare(c,request.folder,item,interrupted){bytes,checkingCopy->
                        guard()
                        val phase=if(checkingCopy)"Verifying private copy " else "Preparing "
                        status(phase+(index+1)+" of "+items.size+" · "+display+"\n"+
                            NexusDownloadMeter.size(bytes)+" / "+NexusDownloadMeter.size(item.bytes))
                    }
                    NexusUploadRequestLink.capture(result,request.folder.browser)?.let{requests[rows.size]=it}
                    rows.add(display+"\n"+summary(result))
                }catch(e:Exception){
                    if(e is SecurityException||e is java.io.InterruptedIOException)throw e
                    guard()
                    NexusPhoneUpload.requirePickedGrants(c,items)
                    rows.add(display+"\n"+((e as? NexusPhoneUpload.Refused)?.reason?:
                        "Could not confirm admission. Check Upload history before retrying."))
                }
            }
            guard()
            return NexusUploadPreparation.Report(NexusUploadPreparation.End.COMPLETE,
                NexusCloudTreeActions.literal(request.folder.label)+" · "+NexusCloudTreeActions.literal(request.folder.path),rows,requests)
        }catch(problem:Exception){
            val known="Received "+rows.size+" of "+items.size+" results. Check Upload history before retrying."
            return when{
                problem is SecurityException||problem is NexusPhoneUpload.Refused->
                    NexusUploadPreparation.Report(NexusUploadPreparation.End.ACCESS_CHANGED,
                        "Check the file permissions, app power and TeraBox account before selecting again. "+known)
                stop()->NexusUploadPreparation.Report(NexusUploadPreparation.End.STOPPED,
                    "Already queued requests were not cancelled. "+known,rows,requests)
                else->NexusUploadPreparation.Report(NexusUploadPreparation.End.INTERRUPTED,known,rows,requests)
            }
        }
    }

    private fun outcome(a:Activity,report:NexusUploadPreparation.Report,history:Boolean,close:()->Unit):AlertDialog{
        val title=when(report.end){
            NexusUploadPreparation.End.COMPLETE->"Upload requests"
            NexusUploadPreparation.End.STOPPED->"Preparation stopped"
            NexusUploadPreparation.End.ACCESS_CHANGED->"Upload access unavailable"
            NexusUploadPreparation.End.INTERRUPTED->"Preparation interrupted"
            NexusUploadPreparation.End.RESTARTED->"Review previous uploads"
        }
        val builder=AlertDialog.Builder(a).setTitle(title)
            .setNegativeButton("Close"){_,_->close()}.setOnCancelListener{close()}
        if(report.rows.isEmpty())builder.setMessage(report.detail)
        else if(report.requests.isEmpty())builder.fileList(report.detail,report.rows.size){report.rows[it]}
        else builder.setAdapter(Lines(report.rows.size+1,{it-1 in report.requests}){index->
            if(index==0)report.detail
            else report.rows[index-1]+if(index-1 in report.requests)"\nView request" else ""
        },null)
        if(!history)builder.setPositiveButton("Upload history"){_,_->
            close()
            runCatching{a.startActivity(MainActivity.savingHistory(a))}
                .onFailure{notice(a,"Open Upload history from Downloads.")}
        }
        val dialog=builder.show()
        if(report.requests.isNotEmpty()){
            // Leave the batch open. Its current host reattaches the same
            // outcome when this private request view returns.
            val list=dialog.listView
            if(report.lastViewed>0)list.setSelection(report.lastViewed)
            list.setOnItemClickListener{_,_,position,_->
                val link=report.requests[position-1]?:return@setOnItemClickListener
                if(!active(a)||!dialog.isShowing)return@setOnItemClickListener
                report.lastViewed=position
                runCatching{a.startActivity(MainActivity.savingRequest(a,link.marker()))}
                    .onFailure{notice(a,"Could not open this request. Check Upload history.")}
            }
        }
        return dialog
    }

    private fun enqueue(a:Activity,request:NexusPhoneUpload.Request,onEnqueued:(()->Unit)?){
        if(!active(a))return
        val c=a.applicationContext
        val power=AppPower.requestGeneration()
        val session=(a as? ComponentActivity)?.let{ViewModelProvider(it)[NexusUploadPreparation::class.java]}
        if(session!=null&&session.attached){
            val ticket=session.begin()?:return notice(a,"Finish the previous upload review first. This selection was not queued.")
            try{
                worker.execute{
                    val report=prepare(c,request,power,{ticket.stopped()}){session.progress(ticket,it)}
                    session.finish(ticket,report)
                }
            }catch(_:java.util.concurrent.RejectedExecutionException){
                session.finish(ticket,NexusUploadPreparation.Report(NexusUploadPreparation.End.INTERRUPTED,
                    "The phone could not start preparation. Nothing from this selection was queued."))
            }
            return
        }
        // Plain Activity hosts have no retained store. Do not transfer
        // authority to another screen or to an application-wide singleton.
        task(a,"Preparing uploads","Keeping your originals in place…",
            "Preparation stopped. Check Upload history before retrying.",
            {stop,status->prepare(c,request,power,stop,status)},finished=onEnqueued){report->
            outcome(a,report,onEnqueued!=null){}
        }
    }
}
