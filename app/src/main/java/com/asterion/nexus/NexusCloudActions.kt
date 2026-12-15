package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.widget.*
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.asterion.nexus.NexusCloudTreeActions.literal
import java.util.concurrent.Executors

object NexusCloudActions {
    private val worker=Executors.newSingleThreadExecutor()
    private fun active(a:Activity)=!a.isFinishing&&!a.isDestroyed
    private fun error(a:Activity,message:String){
        if(active(a))AlertDialog.Builder(a).setTitle("Cloud operation incomplete").setMessage(message.take(200))
            .setPositiveButton("Close",null).show()
    }
    private fun <T> run(a:Activity,title:String,action:()->T,success:(T)->Unit){
        val progress=AlertDialog.Builder(a).setTitle(title).setMessage("Checking account and file identity")
            .setCancelable(false).show()
        worker.execute{
            val result=runCatching(action)
            a.runOnUiThread{
                if(!active(a))return@runOnUiThread
                progress.dismiss()
                result.onSuccess(success).onFailure{error(a,it.message.orEmpty().ifBlank{it.javaClass.simpleName})}
            }
        }
    }
    fun pin(a:Activity,uri:Uri,title:String,mime:String){
        run(a,"Pin offline",{NexusCloudOperations.pin(a.applicationContext,uri,title,mime)}){item->
            AlertDialog.Builder(a).setTitle("Pinned offline").setMessage(literal(item.displayName)+"\nVerified local copy retained.")
                .setPositiveButton("Open"){_,_->NexusFileOpen.open(a,NexusLibraryProvider.uriFor(a,item.sha256),item.mime,item.displayName)}
                .setNegativeButton("Close",null).show()
        }
    }
    fun verifyIdentity(a:Activity,uri:Uri,title:String,mime:String,complete:()->Unit){
        val selected=runCatching{FgTeraboxDocumentsProvider.scopedFile(uri)}.getOrElse{error(a,"Scoped cloud file required");return}
        AlertDialog.Builder(a).setTitle("Verify file identity")
            .setMessage("Read all "+android.text.format.Formatter.formatFileSize(a,selected.size)+" to establish the exact SHA-256 identity. No permanent local copy is created.")
            .setNegativeButton("Cancel",null).setPositiveButton("Verify"){_,_->
                val stop=java.util.concurrent.atomic.AtomicBoolean(false)
                val progress=AlertDialog.Builder(a).setTitle("Verifying cloud original")
                    .setMessage("Checking the selected cloud object").setCancelable(false)
                    .setNegativeButton("Stop",null).show()
                val future=worker.submit{
                    val result=runCatching{NexusCloudIdentity.verify(a.applicationContext,uri,title,mime,{stop.get()||a.isDestroyed||a.isFinishing}){read,total->
                        a.runOnUiThread{if(active(a)&&progress.isShowing)progress.setMessage(android.text.format.Formatter.formatFileSize(a,read)+" / "+android.text.format.Formatter.formatFileSize(a,total))}
                    }}
                    a.runOnUiThread{
                        if(!active(a)||stop.get())return@runOnUiThread
                        progress.dismiss()
                        result.onSuccess{complete()}.onFailure{error(a,it.message.orEmpty().take(180))}
                    }
                }
                progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{stop.set(true);future.cancel(true);progress.dismiss()}
            }.show()
    }
    /** Open the same existing processing tools for an exact cloud original.
     * Hashing is streamed and cancellable; the file is not pinned or exported. */
    fun withVerifiedOriginal(a:Activity,uri:Uri,title:String,mime:String,complete:(NexusRegistry.Item)->Unit){
        val stop=java.util.concurrent.atomic.AtomicBoolean(false)
        val progress=AlertDialog.Builder(a).setTitle("Preparing cloud original")
            .setMessage("Checking existing file identity").setCancelable(false)
            .setNegativeButton("Stop",null).show()
        val future=worker.submit{
            val result=runCatching{
                val context=a.applicationContext
                // Content equality is not permission to process a different
                // location. Reuse only this exact verified account and fs_id.
                val requested=NexusCloudIdentity.selected(context,uri)
                val existing=NexusCloudIdentity.verifiedRegistration(context,requested)
                val item=existing?:NexusCloudIdentity.verifySelected(context,uri,title,mime,requested,
                    {stop.get()||a.isDestroyed||a.isFinishing}){read,total->
                    a.runOnUiThread{
                        if(active(a)&&progress.isShowing)progress.setMessage(
                            android.text.format.Formatter.formatFileSize(a,read)+" / "+
                            android.text.format.Formatter.formatFileSize(a,total))
                    }
                }
                check(!stop.get()&&!Thread.currentThread().isInterrupted){"Operation stopped"}
                if(NexusBookIndex.supported(item.mime))NexusBookIndex(context).enqueue(item)
                item
            }
            a.runOnUiThread{
                if(!active(a)||stop.get())return@runOnUiThread
                progress.dismiss()
                result.onSuccess(complete).onFailure{error(a,it.message.orEmpty().ifBlank{it.javaClass.simpleName})}
            }
        }
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
            stop.set(true);future.cancel(true);progress.dismiss()
        }
    }

    fun move(a:Activity,uri:Uri){
        val file=runCatching{FgTeraboxDocumentsProvider.scopedFile(uri)}.getOrElse{error(a,"Scoped cloud file required");return}
        run(a,"Inspect selected cloud file",{NexusCloudOperations.inspectSelected(a.applicationContext,uri)}){remote->
            if(remote.bytes!=file.size){error(a,"The selected file changed; reload Library");return@run}
            val layout=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;val p=(20*resources.displayMetrics.density).toInt();setPadding(p,p,p,p)}
            val directory=EditText(a).apply{hint="Existing destination folder";setText(remote.path.substringBeforeLast('/').ifEmpty{"/"});setSingleLine()}
            val name=EditText(a).apply{hint="Filename";setText(remote.path.substringAfterLast('/'));setSingleLine()}
            layout.addView(TextView(a).apply{text="Same account only. The original extension and source identity must be preserved."})
            layout.addView(directory);layout.addView(name)
            val dialog=AlertDialog.Builder(a).setTitle("Move or rename").setView(layout).setNegativeButton("Cancel",null)
                .setPositiveButton("Review",null).create()
            dialog.setOnShowListener{
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                    val folder=directory.text.toString().trim();val label=name.text.toString()
                    val target=runCatching{NexusCloudOperations.target(folder,label)}.getOrElse{name.error="Invalid destination";return@setOnClickListener}
                    val oldExt=remote.path.substringAfterLast('/').substringAfterLast('.', "")
                    val newExt=label.substringAfterLast('.', "")
                    if(!oldExt.equals(newExt,true)){name.error="Keep the original file extension";return@setOnClickListener}
                    if(target==remote.path){name.error="Choose a different destination";return@setOnClickListener}
                    dialog.dismiss()
                    AlertDialog.Builder(a).setTitle("Confirm cloud move")
                        .setMessage(literal(remote.path)+"\n→ "+literal(target)+"\n\nNo overwrite. Nexus records a rollback receipt.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Move"){_,_->
                            run(a,"Move verified file",{NexusCloudOperations.move(a.applicationContext,remote,folder,label)}){receipt->
                                showMove(a,receipt)
                            }
                        }.show()
                }
            }
            dialog.show()
        }
    }
    fun delete(a:Activity,uri:Uri){
        if(FgTeraboxDocumentsProvider.revisionForUri(uri)==null){error(a,"Reopen the versioned cloud folder before deleting");return}
        run(a,"Inspect selected cloud file",{NexusCloudOperations.inspectSelected(a.applicationContext,uri)}){remote->
            if(remote.md5.isEmpty()){error(a,"Provider did not expose a verifiable checksum");return@run}
            AlertDialog.Builder(a).setTitle("Delete selected cloud original?")
                .setMessage(literal(remote.path)+"\n"+android.text.format.Formatter.formatFileSize(a,remote.bytes)+
                    "\n\nOnly this exact object in its authorized account is submitted. Recovery depends on the provider. Other originals and ratings are retained.")
                .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->
                    run(a,"Delete selected cloud original",{NexusCloudOperations.deleteSelected(a.applicationContext,uri,remote)}){showMove(a,it)}
                }.show()
        }
    }
    private fun showMove(a:Activity,receipt:NexusCloudOperations.Move,back:(()->Unit)?=null){
        val d=AlertDialog.Builder(a).setTitle(when(receipt.state){
            "DELETED"->"Deletion verified"
            "ABSENT_UNCONFIRMED"->"Original absent; deletion unconfirmed"
            "MOVED"->"Move verified"
            "ROLLED_BACK"->"Rollback verified"
            "CANCELLED"->"Move cancelled before dispatch"
            "PREPARED"->"Move interrupted before dispatch"
            else->if(receipt.kind=="DELETE")"Deletion outcome unresolved" else "Move outcome unresolved"
        }).setMessage(literal(receipt.original.path)+(if(receipt.kind=="DELETE")"" else "\n→ "+literal(receipt.target))+"\n\n"+receipt.state+
            if(receipt.error.isEmpty())"" else "\n"+literal(receipt.error)).setPositiveButton(if(back==null)"Close" else "Back"){_,_->back?.invoke()}
        if(receipt.state=="MOVED")d.setNeutralButton("Undo"){_,_->
            AlertDialog.Builder(a).setTitle("Restore original location?")
                .setMessage("The exact moved file will be returned without overwriting an existing file.")
                .setNegativeButton("Cancel",null).setPositiveButton("Undo"){_,_->
                    run(a,"Verify rollback",{NexusCloudOperations.undo(a.applicationContext,receipt.id)}){showMove(a,it,back)}
                }.show()
        }else if(receipt.state in setOf("PREPARED","UNKNOWN","REQUESTED","UNDO_UNKNOWN","UNDO_REQUESTED")){
            d.setNeutralButton(if(receipt.state=="PREPARED")"Clear interruption" else "Recheck"){_,_->
                run(a,"Reconcile operation",{NexusCloudOperations.reconcile(a.applicationContext,receipt.id)}){showMove(a,it,back)}
            }
        }
        d.show()
    }
    fun history(a:Activity,scope:String?=null)=historyPage(a,scope,"",false,null,false)
    private fun historyPage(a:Activity,scope:String?,query:String,needsReview:Boolean,
                            anchor:NexusCloudOperations.Move?,newer:Boolean){
        if(!active(a))return
        val stop=java.util.concurrent.atomic.AtomicBoolean(false)
        val progress=AlertDialog.Builder(a).setTitle("Cloud activity").setMessage("Checking saved operations")
            .setOnCancelListener{stop.set(true)}.setNegativeButton("Stop"){_,_->stop.set(true)}.show()
        worker.execute{
            val result=runCatching{NexusCloudOperations.history(a.applicationContext,scope,query,needsReview,anchor,newer){stop.get()}}
            a.runOnUiThread{
                if(!active(a)||stop.get())return@runOnUiThread
                progress.dismiss()
                val page=result.getOrElse{error(a,it.message.orEmpty().ifBlank{"History unavailable"});return@runOnUiThread}
                val options=page.rows.map{row->
                    val label=page.labels[row.original.account].orEmpty()
                    val time=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT)
                        .format(java.util.Date(row.updated))
                    val action=if(row.kind=="DELETE")"Delete" else "Move"
                    literal(row.original.path)+"\n"+action+" · "+row.state.lowercase().replace('_',' ')+" · "+time+
                        (if(page.labels.size>1)" · "+literal(label) else "")
                }.toMutableList()
                if(page.previous&&page.rows.isNotEmpty())options.add("Newer operations")
                if(page.next&&page.rows.isNotEmpty())options.add("Older operations")
                if(anchor!=null)options.add("Return to newest")
                val title=if(needsReview)"Cloud activity · Needs attention" else "Cloud activity"
                val dialog=AlertDialog.Builder(a).setTitle(title+
                    (if(query.isEmpty())"" else "\nContains “"+literal(query)+"”")+
                    (if(page.unavailable==0)"" else "\n"+page.unavailable+" receipts unreadable"))
                    .setPositiveButton("Close",null)
                    .setNegativeButton(if(needsReview)"Show all" else "Needs attention"){_,_->
                        historyPage(a,scope,query,!needsReview,null,false)
                    }
                    .setNeutralButton("Filter"){_,_->
                        val input=EditText(a).apply{hint="Source or destination contains";setText(query);setSingleLine()}
                        AlertDialog.Builder(a).setTitle("Find an operation").setView(input)
                            .setPositiveButton("Find"){_,_->historyPage(a,scope,input.text.toString().trim().take(256),needsReview,null,false)}
                            .setNegativeButton("Cancel"){_,_->historyPage(a,scope,query,needsReview,anchor,newer)}
                            .setNeutralButton("Clear"){_,_->historyPage(a,scope,"",needsReview,null,false)}.show()
                    }
                if(page.rows.isEmpty()){
                    dialog.setMessage(if(anchor!=null)"Operations changed. Return to the newest results."
                        else if(needsReview||query.isNotEmpty())"No matching operations." else "No saved moves or deletions.")
                    if(anchor!=null)dialog.setNeutralButton("Newest"){_,_->historyPage(a,scope,query,needsReview,null,false)}
                }else dialog.setItems(options.toTypedArray()){_,index->
                    if(index<page.rows.size){
                        run(a,"Open saved operation",{NexusCloudOperations.checked(a.applicationContext,page.rows[index])}){receipt->
                            showMove(a,receipt){historyPage(a,scope,query,needsReview,anchor,newer)}
                        }
                    }else when(options[index]){
                        "Newer operations"->historyPage(a,scope,query,needsReview,page.rows.first(),true)
                        "Older operations"->historyPage(a,scope,query,needsReview,page.rows.last(),false)
                        else->historyPage(a,scope,query,needsReview,null,false)
                    }
                }
                dialog.show()
            }
        }
    }
    fun pins(a:Activity,offset:Int=0){
        run(a,"Read offline pins",{NexusRegistry(a).pinned(80,offset)}){rows->
            val options=rows.map{literal(it.path.substringAfterLast('/'))+" · "+android.text.format.Formatter.formatFileSize(a,it.length)}.toMutableList()
            if(rows.size==80)options.add("Next page")
            if(offset>0)options.add("Previous page")
            if(options.isEmpty()){
                AlertDialog.Builder(a).setTitle("Offline pins").setMessage("No pinned files.").setPositiveButton("Close",null).show();return@run
            }
            AlertDialog.Builder(a).setTitle("Offline pins").setItems(options.toTypedArray()){_,index->
                if(index>=rows.size){
                    pins(a,if(options[index]=="Next page")offset+80 else maxOf(0,offset-80));return@setItems
                }
                val remote=rows[index]
                run(a,"Verify pinned original",{
                    val registry=NexusRegistry(a);val item=registry.find(remote.sha256)?:error("Original missing")
                    check(registry.verifyOriginal(item)){"Pinned bytes missing or changed"};item
                }){item->
                    AlertDialog.Builder(a).setTitle(literal(item.displayName)).setMessage(literal(remote.path))
                        .setPositiveButton("Open"){_,_->NexusFileOpen.open(a,NexusLibraryProvider.uriFor(a,item.sha256),item.mime,item.displayName)}
                        .setNeutralButton("Unpin"){_,_->
                            run(a,"Remove pin",{NexusRegistry(a).unpin(remote.account,remote.fsId)}){pins(a,offset)}
                        }.setNegativeButton("Close",null).show()
                }
            }.setPositiveButton("Close",null).show()
        }
    }
}
