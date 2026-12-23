package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Core's saved SHA fingerprints remain authoritative. When a new original
 * has not yet been analysed, the Library can independently find candidate
 * copies and confirm both complete originals without loading a model. */
internal object NexusCloudDuplicateCandidates {
    private val worker=Executors.newSingleThreadExecutor()
    fun show(a:Activity,uri:Uri,name:String,mime:String){
        val stop=AtomicBoolean(false)
        val dialog=AlertDialog.Builder(a).setTitle("Find exact copies").setMessage("Checking the Library")
            .setNegativeButton("Cancel",null).setCancelable(false).show()
        val future=worker.submit{
            val result=runCatching{
                val chosen=NexusCloudIdentity.selected(a.applicationContext,uri)
                val candidates=FgTeraboxSearchIndex(a.applicationContext,FgTeraboxClient.forScope(a,chosen.account),
                    chosen.account,null).use{it.exactImageCandidates(chosen.path,chosen.md5,chosen.bytes)}
                chosen to candidates
            }
            a.runOnUiThread{
                if(stop.get()||a.isFinishing||a.isDestroyed)return@runOnUiThread
                dialog.dismiss()
                result.onFailure{AlertDialog.Builder(a).setMessage(it.message?:"Could not check the Library")
                    .setPositiveButton("Close",null).show()}
                result.onSuccess{(chosen,candidates)->
                    if(candidates.isEmpty())AlertDialog.Builder(a).setTitle("No indexed copy")
                        .setMessage("No matching checksum and size are recorded in the current Library index.")
                        .setPositiveButton("Close",null).show()
                    else AlertDialog.Builder(a).setTitle("Possible exact copies")
                        .setItems(candidates.map{it.path}.toTypedArray()){_,which->
                            val peer=candidates[which]
                            verify(a,uri,name,mime,chosen,peer)
                        }.setNegativeButton("Close",null).show()
                }
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{stop.set(true);future.cancel(true);dialog.dismiss()}
    }
    private fun verify(a:Activity,uri:Uri,name:String,mime:String,chosen:NexusCloudOperations.Remote,
                       peer:FgTeraboxSearchIndex.HomeMedia){
        val stop=AtomicBoolean(false)
        val dialog=AlertDialog.Builder(a).setTitle("Confirming exact originals").setMessage("Verifying both files")
            .setNegativeButton("Cancel",null).setCancelable(false).show()
        val future=worker.submit{
            val c=a.applicationContext
            val result=runCatching{
                val first=NexusCloudIdentity.verifiedRegistration(c,chosen)?:
                    NexusCloudIdentity.verifySelected(c,uri,name,mime,chosen,stop::get){_,_->}
                val peerUri=peer.uri()
                val secondSelection=NexusCloudIdentity.selected(c,peerUri)
                check(secondSelection.account==chosen.account&&secondSelection.path==peer.path&&
                    secondSelection.bytes==chosen.bytes&&secondSelection.md5==chosen.md5)
                val second=NexusCloudIdentity.verifiedRegistration(c,secondSelection)?:
                    NexusCloudIdentity.verifySelected(c,peerUri,peer.name,FgTeraboxClient.mime(peer.name),secondSelection,stop::get){_,_->}
                check(first.sha256==second.sha256&&first.length==second.length){"The complete originals differ"}
                check(NexusCloudIdentity.selected(c,uri)==chosen&&NexusCloudIdentity.selected(c,peerUri)==secondSelection){
                    "A selected original changed while the copies were compared"
                }
                second
            }
            a.runOnUiThread{
                if(stop.get()||a.isFinishing||a.isDestroyed)return@runOnUiThread
                dialog.dismiss()
                result.onSuccess{item->
                    AlertDialog.Builder(a).setTitle("Exact copy confirmed").setMessage(peer.path)
                        .setPositiveButton("Open"){_,_->NexusFileOpen.open(a,NexusLibraryProvider.uriForItem(a,item),item.mime,item.displayName)}
                        .setNegativeButton("Close",null).show()
                }.onFailure{AlertDialog.Builder(a).setMessage(it.message?:"The selected original could not be verified")
                    .setPositiveButton("Close",null).show()}
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{stop.set(true);future.cancel(true);dialog.dismiss()}
    }
}
