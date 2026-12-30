package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.widget.*
import com.azrael.pixivdumpsync.AppPower
import com.openlocal.office.core.FgCloudRevision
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
    private fun <T> offlineTask(a:Activity,title:String,action:(()->Boolean,(Long,Long)->Unit)->T,
                                success:(T)->Unit){
        val stop=java.util.concurrent.atomic.AtomicBoolean(false)
        val progress=AlertDialog.Builder(a).setTitle(title).setMessage("Checking the selected file")
            .setCancelable(false).setNegativeButton("Stop",null).show()
        val button=progress.getButton(AlertDialog.BUTTON_NEGATIVE)
        button.setOnClickListener{
            stop.set(true)
            button.isEnabled=false
            progress.setMessage("Stopping after the current read…")
        }
        worker.execute{
            val running={active(a)&&!stop.get()}
            val result=runCatching{action(running){read,total->
                a.runOnUiThread{
                    if(running()&&progress.isShowing){
                        val size=android.text.format.Formatter.formatFileSize(a,total)
                        val done=android.text.format.Formatter.formatFileSize(a,read)
                        progress.setMessage(if(read==total)"Checking the complete local copy · $size" else "$done / $size")
                    }
                }
            }}
            a.runOnUiThread{
                if(!active(a))return@runOnUiThread
                progress.dismiss()
                // If Stop races an already committed save, report the truth.
                result.onSuccess(success).onFailure{
                    if(!stop.get())error(a,it.message.orEmpty().ifBlank{"Could not verify the offline file"})
                }
            }
        }
    }

    private fun openOffline(a:Activity,item:NexusRegistry.Item){
        val uri=NexusLibraryProvider.uriForCollection(a,item.sha256,item.locationId,true)
        NexusFileOpen.open(a,uri,item.mime,item.displayName)
    }

    fun pin(a:Activity,uri:Uri,title:String,mime:String,complete:()->Unit={}){
        val app=a.applicationContext
        val ticket=AppPower.ticket(app)
        if(!AppPower.current(app,ticket)){error(a,"Turn Nexus on before starting an offline download.");return}
        offlineTask(a,"Pin offline",{active,progress->
            NexusCloudOperations.pin(app,uri,title,mime,{active()&&AppPower.current(app,ticket)},progress)
        }){item->
            complete()
            AlertDialog.Builder(a).setTitle("Pinned offline").setMessage(literal(item.displayName)+"\nVerified local copy retained.")
                .setPositiveButton("Open"){_,_->openOffline(a,item)}
                .setNegativeButton("Close",null).show()
        }
    }
    fun verifyIdentity(a:Activity,uri:Uri,title:String,mime:String,complete:()->Unit){
        verifyIdentity(a,uri,title,mime,null){complete()}
    }

    /** Verification is a separate choice before any collection membership.
     * A path-only capability cannot stand in for the display revision. */
    internal fun verifyForCollection(a:Activity,uri:Uri,title:String,mime:String,
                                     expected:NexusCloudOperations.Remote,complete:(NexusRegistry.Item)->Unit){
        val exact=runCatching{
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            val revision=FgTeraboxDocumentsProvider.revisionForUri(uri)?:return@runCatching false
            file.scope==expected.account&&file.path==expected.path&&file.size==expected.bytes&&
                revision.path==expected.path&&revision.objectId==expected.fsId&&revision.size==expected.bytes&&
                revision.matchesChecksum(expected.md5)
        }.getOrDefault(false)
        if(!exact){error(a,"Refresh the TeraBox folder and reopen this file before adding it.");return}
        verifyIdentity(a,uri,title,mime,expected,complete)
    }

    private fun verifyIdentity(a:Activity,uri:Uri,title:String,mime:String,
                               expected:NexusCloudOperations.Remote?,complete:(NexusRegistry.Item)->Unit){
        val selected=runCatching{FgTeraboxDocumentsProvider.scopedFile(uri)}.getOrElse{error(a,"Scoped cloud file required");return}
        val size=android.text.format.Formatter.formatFileSize(a,selected.size)
        AlertDialog.Builder(a).setTitle(if(expected==null)"Verify file identity" else "Verify before adding to a collection")
            .setMessage((if(expected==null)"" else literal(title)+"\n\n")+
                "Read all $size to establish the exact SHA-256 identity. No permanent local copy is created."+
                (if(expected==null)"" else " You’ll choose a collection after verification."))
            .setNegativeButton("Cancel",null).setPositiveButton(if(expected==null)"Verify" else "Verify and continue"){_,_->
                val stop=java.util.concurrent.atomic.AtomicBoolean(false)
                val progress=AlertDialog.Builder(a).setTitle("Verifying cloud original")
                    .setMessage("Checking the selected cloud object").setCancelable(false)
                    .setNegativeButton("Stop",null).show()
                val future=worker.submit{
                    val result=runCatching{NexusCloudIdentity.verifySelected(a.applicationContext,uri,title,mime,expected,
                        {stop.get()||a.isDestroyed||a.isFinishing}){read,total->
                        a.runOnUiThread{if(active(a)&&progress.isShowing)progress.setMessage(android.text.format.Formatter.formatFileSize(a,read)+" / "+android.text.format.Formatter.formatFileSize(a,total))}
                    }}
                    a.runOnUiThread{
                        if(!active(a)||stop.get())return@runOnUiThread
                        progress.dismiss()
                        result.onSuccess(complete).onFailure{error(a,it.message.orEmpty().take(180))}
                    }
                }
                progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{stop.set(true);future.cancel(true);progress.dismiss()}
            }.show()
    }
    /** File Details can also be opened from old path-and-size links. A fresh
     * lookup there would identify today's occupant, not the book the owner saw. */
    internal fun selectedBookRevision(uri:Uri):FgCloudRevision.Selection?=runCatching{
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        FgTeraboxDocumentsProvider.revisionForUri(uri)?.takeIf{
            it.path==file.path&&it.size>0L&&it.size==file.size
        }
    }.getOrNull()

    /** Open the same existing processing tools for an exact cloud original.
     * Hashing is streamed and cancellable; the file is not pinned or exported. */
    fun withVerifiedOriginal(a:Activity,uri:Uri,title:String,mime:String,complete:(NexusRegistry.Item)->Unit){
        if(!active(a))return
        if(selectedBookRevision(uri)==null){
            error(a,"Refresh the TeraBox folder and reopen this book. This selection has no exact file revision.")
            return
        }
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
                if(NexusBookIndex.privateTextSupported(item.mime,item.displayName))NexusBookIndex(context).enqueueAutomatic(item)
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

    fun move(a:Activity,uri:Uri,changed:()->Unit={}){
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
                                if(receipt.state=="MOVED")changed()
                                showMove(a,receipt)
                            }
                        }.show()
                }
            }
            dialog.show()
        }
    }
    fun delete(a:Activity,uri:Uri,changed:()->Unit={})=deleteReviewed(a,uri,{true},changed=changed)
    /** A Review can bind its learning decision to the explicit, ordinary
     * delete confirmation. No automatic path calls this method. */
    fun deleteReviewed(a:Activity,uri:Uri,beforeDelete:()->Boolean,
                       afterReceipt:((NexusCloudOperations.Move)->Unit)?=null,changed:()->Unit){
        if(FgTeraboxDocumentsProvider.revisionForUri(uri)==null){error(a,"Reopen the versioned cloud folder before deleting");return}
        run(a,"Inspect selected cloud file",{NexusCloudOperations.inspectSelected(a.applicationContext,uri)}){remote->
            if(remote.md5.isEmpty()){error(a,"Provider did not expose a verifiable checksum");return@run}
            AlertDialog.Builder(a).setTitle("Delete selected cloud original?")
                .setMessage(literal(remote.path)+"\n"+android.text.format.Formatter.formatFileSize(a,remote.bytes)+
                    "\n\nOnly this exact object in its authorized account is submitted. Recovery depends on the provider. Other originals and ratings are retained.")
                .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->
                    run(a,"Delete selected cloud original",{
                        check(beforeDelete()){"The reviewed original or decision changed. Reopen Review."}
                        NexusCloudOperations.deleteSelected(a.applicationContext,uri,remote).also { receipt ->
                            // Publish the actual readback outcome on the worker,
                            // even when the Review activity has been closed.
                            afterReceipt?.let { observer ->
                                runCatching { observer(receipt) }.onFailure {
                                    android.util.Log.w("NexusCloudActions","Delete receipt retained; Review reconciliation incomplete",it)
                                }
                            }
                        }
                    }){receipt->
                        if(receipt.state=="DELETED"||afterReceipt!=null)changed()
                        showMove(a,receipt,afterReceipt=afterReceipt,refresh=changed)
                    }
                }.show()
        }
    }
    private fun showMove(a:Activity,receipt:NexusCloudOperations.Move,
                         afterReceipt:((NexusCloudOperations.Move)->Unit)?=null,refresh:(()->Unit)?=null,back:(()->Unit)?=null){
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
                    run(a,"Verify rollback",{NexusCloudOperations.undo(a.applicationContext,receipt.id)}){showMove(a,it,back=back)}
                }.show()
        }else if(receipt.state in setOf("PREPARED","UNKNOWN","REQUESTED","UNDO_UNKNOWN","UNDO_REQUESTED")){
            d.setNeutralButton(if(receipt.state=="PREPARED")"Clear interruption" else "Recheck"){_,_->
                run(a,"Reconcile operation",{
                    NexusCloudOperations.reconcile(a.applicationContext,receipt.id).also{ result->
                        afterReceipt?.let{ observer -> runCatching{observer(result)}.onFailure{
                            android.util.Log.w("NexusCloudActions","Reconciled receipt retained; Review update incomplete",it)
                        }}
                    }
                }){result->
                    refresh?.invoke()
                    showMove(a,result,afterReceipt,refresh,back)
                }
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
                    val action=if(row.kind=="DELETE"){if(row.automatic)"Automatic low-rating deletion"else "Delete"}else "Move"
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
    fun pins(a:Activity)=pinPage(a,"",null,false)
    private fun pinPage(a:Activity,query:String,edge:NexusRegistry.RemoteLocation?,before:Boolean){
        run(a,"Offline pins",{NexusRegistry(a).pinned(query,edge,before)}){page->
            val options=page.rows.map{remote->
                literal(remote.path.substringAfterLast('/'))+" · "+android.text.format.Formatter.formatFileSize(a,remote.length)+
                    "\n"+literal(remote.path.substringBeforeLast('/').ifEmpty{"/"})
            }.toMutableList()
            val next=if(page.next&&page.rows.isNotEmpty())options.size.also{options.add("Next page")} else -1
            if(page.previous&&page.rows.isNotEmpty())options.add("Previous page")
            val title=if(query.isEmpty())"Offline pins" else "Offline pins · "+literal(query)
            val dialog=AlertDialog.Builder(a).setTitle(title).setNegativeButton("Close",null)
            if(options.isEmpty()){
                dialog.setMessage(when{
                    edge!=null->"The saved list changed. Reopen the first page."
                    query.isNotEmpty()->"No pinned paths match this search."
                    else->"No offline pins. Choose Pin offline from a TeraBox file’s details."
                })
            }else{
                dialog.setItems(options.toTypedArray()){_,index->
                    when{
                        index<page.rows.size->pinDetails(a,page.rows[index]){
                            pinPage(a,query,edge,before)
                        }
                        index==next->pinPage(a,query,page.rows.last(),false)
                        else->pinPage(a,query,page.rows.first(),true)
                    }
                }
            }
            if(edge!=null&&page.rows.isEmpty())dialog.setNeutralButton("First page"){_,_->pinPage(a,query,null,false)}
            else if(query.isNotEmpty())dialog.setNeutralButton("Clear"){_,_->pins(a)}
            dialog.setPositiveButton("Search"){_,_->
                val field=EditText(a).apply{hint="File name or folder";setSingleLine(true);setText(query)}
                AlertDialog.Builder(a).setTitle("Search offline pins").setView(field)
                    .setPositiveButton("Find"){_,_->pinPage(a,field.text.toString().trim(),null,false)}
                    .setNegativeButton("Back"){_,_->pinPage(a,query,edge,before)}.show()
            }.show()
        }
    }

    private fun pinDetails(a:Activity,remote:NexusRegistry.RemoteLocation,back:()->Unit){
        AlertDialog.Builder(a).setTitle(literal(remote.path.substringAfterLast('/')))
            .setMessage(literal(remote.path)+"\n"+android.text.format.Formatter.formatFileSize(a,remote.length)+
                " · Offline copy\nUnpin removes the offline hold. It does not delete the file.")
            .setNegativeButton("Back"){_,_->back()}
            .setNeutralButton("Unpin"){_,_->
                run(a,"Remove offline pin",{
                    check(NexusRegistry(a).unpin(remote)){"This pin changed. Select it again."}
                }){back()}
            }
            .setPositiveButton("Open"){_,_->
                offlineTask(a,"Verify pinned original",{active,progress->
                    val registry=NexusRegistry(a)
                    val item=checkNotNull(registry.pinnedOriginal(remote)){
                        "This exact offline copy is unavailable. Reopen its TeraBox details and pin it again."
                    }
                    var last=0L
                    check(NexusOriginalStore.matches(registry.original(item),item.length,item.sha256){read->
                        if(!active())throw java.io.InterruptedIOException("Stopped")
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(now-last>=500L){progress(read,item.length);last=now}
                    }){"Offline bytes are missing or changed"}
                    check(active()&&NexusOfflinePins.same(remote,registry.exactOfflinePin(item))){"This pin changed. Select it again."}
                    item
                }){item->openOffline(a,item)}
            }.show()
    }
}
