package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.text.format.Formatter
import com.azrael.pixivdumpsync.AppPower
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object NexusRetentionActions{
    private val worker=Executors.newSingleThreadExecutor()
    private fun alive(a:Activity)=!a.isDestroyed&&!a.isFinishing
    private fun notice(a:Activity,title:String,message:String){
        if(alive(a))AlertDialog.Builder(a).setTitle(title).setMessage(message).setPositiveButton("Close",null).show()
    }
    fun show(a:Activity,uri:Uri){
        if(!NexusArchiveOperation.available(a,uri))return
        choose(a,uri)
    }
    private fun choose(a:Activity,uri:Uri,previous:NexusCloudRetention.Choices?=null,backwards:Boolean=false){
        val context=a.applicationContext
        worker.execute{
            val result=runCatching{NexusCloudRetention.choices(context,uri,previous,backwards)}
            a.runOnUiThread{
                if(!alive(a))return@runOnUiThread
                result.onFailure{
                    notice(a,"Storage status unavailable","The selected original or account changed. Reopen Storage and integrity.")
                }.onSuccess{page->
                    val item=page.item
                    if(page.rows.isEmpty()){
                        if(page.release)notice(a,"Local copy retained",
                            "There is no eligible cloud copy on a connected account. Pinned files and independent originals stay on this device.")
                        else notice(a,"Offline copy unavailable",
                            "No matching verified location is connected. Reconnect TeraBox and check this original again.")
                        return@onSuccess
                    }
                    val labels=page.rows.map{remote->
                        checkNotNull(page.labels[remote.account])+" · "+remote.path
                    }
                    fun selected(index:Int){
                        val remote=page.rows[index]
                        val title=if(page.release)"Verify cloud copy" else "Restore offline?"
                        val size=Formatter.formatFileSize(a,item.length)
                        val details=if(page.release)
                            "Read back all $size from this location and compare SHA-256. No local bytes are removed during verification."
                        else "Verify and pin $size from this location on your device. The cloud original is not removed."
                        AlertDialog.Builder(a).setTitle(title)
                            .setMessage(item.displayName+"\n"+labels[index]+"\n\n"+details)
                            .setPositiveButton(if(page.release)"Verify" else "Restore offline"){_,_->
                                if(page.release)verify(a,item,remote) else restore(a,item,remote)
                            }.setNegativeButton("Cancel",null).show()
                    }
                    if(page.rows.size==1 && !page.next && !page.previous){
                        selected(0)
                        return@onSuccess
                    }
                    val chooser=AlertDialog.Builder(a)
                        .setTitle(if(page.release)"Choose surviving cloud copy" else "Choose copy to restore")
                        .setItems(labels.toTypedArray()){_,index->selected(index)}
                        .setNegativeButton("Close",null)
                    if(page.previous)chooser.setNeutralButton("Previous"){_,_->choose(a,uri,page,true)}
                    if(page.next)chooser.setPositiveButton("Next"){_,_->choose(a,uri,page)}
                    chooser.show()
                }
            }
        }
    }

    /** Bind the owner's action before it enters the serial worker. An
     * intervening OFF/ON cannot reactivate it, even on the same account. */
    private fun powerGate(a:Activity):()->Boolean {
        val ctx=a.applicationContext
        val ticket=AppPower.ticket()
        return {AppPower.current(ctx,ticket)}
    }
    private fun paused(a:Activity){
        notice(a,"Nexus paused or restarted","Turn Nexus on and reopen Storage and integrity to review this copy again.")
    }

    private fun restore(a:Activity,item:NexusRegistry.Item,remote:NexusRegistry.RemoteLocation){
        val active=powerGate(a)
        if(!active())return paused(a)
        val stop=AtomicBoolean(false)
        val progress=AlertDialog.Builder(a).setTitle("Restoring offline")
            .setMessage("Checking the selected location and reading the complete original.")
            .setNegativeButton("Stop",null).setCancelable(false).show()
        val future=worker.submit{
            val result=runCatching{NexusCloudRetention.restore(a.applicationContext,item,remote){stop.get()||!active()}}
            a.runOnUiThread {
                if(!alive(a) || stop.get())return@runOnUiThread
                progress.dismiss()
                if(result.isFailure&&!active())return@runOnUiThread paused(a)
                notice(a,"Offline restoration",if(result.isSuccess)"Verified original restored and pinned."
                    else "Restoration incomplete. The cloud copy was not removed.")
            }
        }
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            stop.set(true)
            future.cancel(true)
            progress.dismiss()
            notice(a,"Stop requested","Reopen Storage and integrity to check whether the copy had already finished.")
        }
    }
    private fun verify(a:Activity,item:NexusRegistry.Item,remote:NexusRegistry.RemoteLocation){
        val active=powerGate(a)
        if(!active())return paused(a)
        val stop=AtomicBoolean(false)
        val progress=AlertDialog.Builder(a).setTitle("Verify remote original").setMessage("Reading complete remote file and checking exact bytes.")
            .setNegativeButton("Cancel"){_,_->stop.set(true)}.setCancelable(false).show()
        val future=worker.submit{
            val ctx=a.applicationContext
            val outcome=runCatching{NexusCloudRetention.verify(ctx,remote){stop.get()||!active()}}
            a.runOnUiThread{
                if(!alive(a)||stop.get())return@runOnUiThread
                progress.dismiss()
                if(!active())return@runOnUiThread paused(a)
                outcome.onFailure{notice(a,"Cleanup unavailable","Remote verification failed; local original retained.")}
                outcome.onSuccess{proof->
                    AlertDialog.Builder(a).setTitle("Release local staging copy?")
                        .setMessage("SHA-256 and length match the remote original. Free "+Formatter.formatFileSize(a,item.length)+" from Nexus private storage. The cloud original, catalog, ratings and related metadata remain. This is not a cloud deletion.")
                        .setNegativeButton("Keep local copy",null)
                        .setPositiveButton("Release local copy"){_,_->
                            release(a,proof,active)
                        }.show()
                }
            }
        }
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{stop.set(true);future.cancel(true);progress.dismiss()}
    }

    private fun release(a:Activity,proof:NexusCloudRetention.Proof,active:()->Boolean){
        // Keep the ticket from verification, including the time spent
        // reading the confirmation. Stop also reaches the final local rehash.
        if(!active())return paused(a)
        val ctx=a.applicationContext
        val stop=AtomicBoolean(false)
        val progress=AlertDialog.Builder(a).setTitle("Rechecking both copies")
            .setMessage("Checking the cloud revision and local bytes before releasing Nexus storage.")
            .setNegativeButton("Stop",null).setCancelable(false).show()
        val future=worker.submit{
            val result=runCatching{NexusCloudRetention.evict(ctx,proof){stop.get()||!active()}}
            a.runOnUiThread{
                if(!alive(a)||stop.get())return@runOnUiThread
                progress.dismiss()
                if(result.isFailure&&!active())return@runOnUiThread paused(a)
                notice(a,"Local storage",if(result.isSuccess)"Local staging released; verified cloud-only original retained."
                    else "Cleanup did not complete. Reopen Storage and integrity to check both copies.")
            }
        }
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
            stop.set(true)
            future.cancel(true)
            progress.dismiss()
            notice(a,"Stop requested","Reopen Storage and integrity to check whether the copy had already been released.")
        }
    }
}
