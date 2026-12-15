package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.asterion.videoflow.MainActivity
import com.azrael.pixivdumpsync.NduCloudQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private class PhoneDocuments:ActivityResultContracts.OpenMultipleDocuments(){
    override fun createIntent(context:Context,input:Array<String>):Intent=
        super.createIntent(context,input).putExtra(Intent.EXTRA_LOCAL_ONLY,true)
}

/** The destination is captured before leaving for DocumentsUI. A restored
 * picker result must not inherit whichever folder happens to be open. */
@Composable
internal fun rememberPhoneUploadPicker(a:Activity):(String,String,Long?)->Unit{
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
            if(folder.id>0)NexusPhoneUploadActions.selected(a,folder,selection.distinct())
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
    fun notice(a:Activity,reason:String){
        if(active(a))AlertDialog.Builder(a).setTitle("TeraBox upload").setMessage(reason)
            .setPositiveButton("Close",null).show()
    }

    private fun <T> task(a:Activity,title:String,message:String,problem:String,
                         action:(()->Boolean,(String)->Unit)->T,success:(T)->Unit){
        val stop=AtomicBoolean(false)
        val dialog=AlertDialog.Builder(a).setTitle(title).setMessage(message).setCancelable(false)
            .setNegativeButton("Stop",null).show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
            stop.set(true);it.isEnabled=false;dialog.setMessage("Stopping preparation. Any already queued uploads remain in Upload history.")
        }
        worker.execute{
            fun stopped()=stop.get()||!active(a)
            val result=runCatching{action(::stopped){text->
                a.runOnUiThread{if(dialog.isShowing&&!stopped())dialog.setMessage(text)}
            }}
            a.runOnUiThread{
                if(!active(a))return@runOnUiThread
                dialog.dismiss()
                if(stop.get())notice(a,"Preparation stopped. Check Upload history for any requests already queued.")
                else result.onSuccess(success).onFailure{
                    notice(a,(it as? NexusPhoneUpload.Refused)?.reason?:problem)
                }
            }
        }
    }

    fun destination(a:Activity,browser:String,path:String,expected:Long?,done:(NexusPhoneUpload.Folder)->Unit){
        task(a,"Upload to TeraBox","Checking the selected account and folder…",
            "The destination could not be verified. Reconnect this account or refresh the folder.",{_,_->
            NexusPhoneUpload.folder(a.applicationContext,browser,path,expected)
        },done)
    }

    fun selected(a:Activity,folder:NexusPhoneUpload.Folder,uris:List<Uri>){
        task(a,"Review files","Checking selected phone files. Nothing has been sent.",
            "Could not read the complete selection. Choose non-empty local documents and try again.",{stop,status->
            val items=uris.mapIndexed{index,uri->
                status("Checking file ${index+1} of ${uris.size} on this phone…")
                NexusPhoneUpload.inspect(a.applicationContext,uri,stop)
            }
            NexusPhoneUpload.review(a.applicationContext,folder,items)
        }){review(a,it)}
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

    fun offerLibrary(a:Activity,uri:Uri){
        task(a,"Upload to TeraBox","Checking the selected local original…",
            "The selected original changed. Reopen this file from the Library.",{_,_->
            NexusPhoneUpload.library(a.applicationContext,uri)
        }){item->chooseName(a,item)}
    }

    fun offerEdition(a:Activity,uri:Uri){
        task(a,"Upload to TeraBox","Checking the finished edition…",
            "Reopen the completed local MP4 or the accepted English book. Drafts cannot be uploaded here.",{_,_->
            NexusPhoneUpload.edition(a.applicationContext,uri)
        }){item->chooseName(a,item)}
    }

    /** Name edits affect only the reviewed remote copy, never the source,
     * extension, byte commitment, or filename of a prior request. */
    private fun chooseName(a:Activity,item:NexusPhoneUpload.Original){
        val dot=item.name.lastIndexOf('.')
        val suffix=if(dot in 1 until item.name.lastIndex)item.name.substring(dot) else ""
        val field=android.widget.EditText(a).apply{
            setSingleLine()
            setText(item.name.removeSuffix(suffix));setSelection(text.length)
            hint="Remote filename"
        }
        val dialog=AlertDialog.Builder(a).setTitle("TeraBox filename")
            .setMessage(if(suffix.isEmpty())"Only the new remote copy uses this name."
                else "Enter the name without $suffix. Nexus keeps the extension and the original file.")
            .setView(field).setPositiveButton("Choose folder",null).setNegativeButton("Cancel",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val base=field.text.toString()
            val name=base+suffix
            if(base.isBlank()||!NexusPhoneUpload.legalName(name)){
                field.error="Use a name without slashes, repeated dots or control characters, up to 180 characters including the extension."
                return@setOnClickListener
            }
            dialog.dismiss()
            NexusMixedStorageActions.chooseCloudFolder(a){browser,path,id->
                destination(a,browser,path,id){folder->
                    task(a,"Upload to TeraBox","Checking private storage…","Cannot prepare this original.",{_,_->
                        NexusPhoneUpload.review(a.applicationContext,folder,listOf(item.copy(name=name)))
                    }){review(a,it)}
                }
            }
        }
    }

    private fun review(a:Activity,request:NexusPhoneUpload.Request){
        val folder=request.folder
        val files=request.originals
        val total=NexusDownloadMeter.size(files.sumOf{it.bytes})
        val detail=buildString{
            append(folder.label).append(" · ").append(folder.path).append("\n\n")
            if(folder.deferred)append("Offline. Nexus will verify this exact folder when you reconnect. A replacement with the same name will not be used.\n\n")
            for(file in files)append(file.name).append(" · ").append(NexusDownloadMeter.size(file.bytes)).append('\n')
            append(if(files.all{it.libraryId!=null})"\nNexus verifies the Library original in place before sending it. "
                else "\nNexus checks a private copy of each file before sending it. The original stays in place. ")
            if(files.any{it.edition&&it.mime in setOf("application/epub+zip",NexusDocxEdition.MIME)})
                append("Sends the whole document, including embedded resources, comments and metadata. ")
            append("Only these files may be sent and retried in the background. Automatic saving settings stay unchanged. ")
            append("No overwrites. Saved means the remote bytes were verified.")
        }
        AlertDialog.Builder(a).setTitle("Upload ${files.size} · $total?").setMessage(detail)
            .setNegativeButton("Cancel",null).setPositiveButton("Queue upload"){_,_->enqueue(a,request)}.show()
    }

    internal fun summary(row:NduCloudQueue.NexusPublication):String=when{
        row.state=="CANCELLED"->"Previously cancelled · not restarted"
        row.state=="PAUSED"->"Paused · resume in Upload history"
        row.state=="VERIFIED"&&row.receiptValid->"Existing verified receipt"
        row.state=="VERIFIED"||row.state=="VERIFY_PENDING"->"Needs verification"
        row.state=="PENDING"->"In upload queue"
        else->"Review in Upload history"
    }

    private fun enqueue(a:Activity,request:NexusPhoneUpload.Request){
        task(a,"Preparing uploads","Keeping your originals in place…",
            "Preparation stopped. Check Upload history before retrying.",{stop,status->
            val items=request.originals
            buildList{
                for((index,item) in items.withIndex()){
                    if(stop())break
                    try{
                        val result=NexusPhoneUpload.prepare(a.applicationContext,request.folder,item,stop){bytes->
                            status("Preparing ${index+1} of ${items.size} · ${item.name}\n"+
                                NexusDownloadMeter.size(bytes)+" / "+NexusDownloadMeter.size(item.bytes))
                        }
                        add(item.name+"\n"+summary(result))
                    }catch(e:Exception){
                        add(item.name+"\n"+((e as? NexusPhoneUpload.Refused)?.reason?:
                            "Could not confirm admission. Check Upload history before retrying."))
                        if(stop())break
                    }
                }
            }
        }){results->
            AlertDialog.Builder(a).setTitle("Upload requests")
                .setMessage(request.folder.label+" · "+request.folder.path+"\n\n"+results.joinToString("\n\n"))
                .setNegativeButton("Close",null).setPositiveButton("Upload history"){_,_->
                    a.startActivity(MainActivity.savingHistory(a))
                }.show()
        }
    }
}
