package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.util.concurrent.atomic.AtomicBoolean

object NexusVideoCloudEdit{
    fun open(a:Activity,uri:Uri,title:String,mime:String)=open(
        a,listOf(NexusFileOpen.PlaybackItem(uri,mime,title,uri.toString())),false)

    fun openAssembly(a:Activity,selected:List<NexusFileOpen.PlaybackItem>){
        if(selected.size>=2)open(a,selected,true)
    }

    private fun open(a:Activity,files:List<NexusFileOpen.PlaybackItem>,assemble:Boolean){
        val valid=files.all{item->
            item.mime().startsWith("video/")&&runCatching{
                FgTeraboxDocumentsProvider.scopedFile(item.uri()).size in 1..NexusVideoInputs.LIMIT
            }.getOrDefault(false)
        }
        if(!valid){
            AlertDialog.Builder(a).setMessage("Choose readable TeraBox videos within the temporary editing limit.")
                .setPositiveButton("Close",null).show()
            return
        }
        fun prepare(autoExport:Boolean){
                val stop=AtomicBoolean(false)
                val dialog=AlertDialog.Builder(a).setTitle("Verifying video").setMessage("Checking cloud identity…").setCancelable(false).setNegativeButton("Stop",null).show()
                val worker=Thread{
                    val result=runCatching{
                        files.mapIndexed{index,item->
                            val cancelled={stop.get()||a.isDestroyed||a.isFinishing}
                            check(!cancelled())
                            NexusCloudIdentity.known(a.applicationContext,item.uri())
                                ?:NexusCloudIdentity.verify(a.applicationContext,item.uri(),item.name(),item.mime(),cancelled){read,total->
                                    a.runOnUiThread{if(dialog.isShowing)
                                        dialog.setMessage("File ${index+1} of ${files.size} · ${read/1048576} / ${total/1048576} MiB")}
                                }.sha256
                        }
                    }
                    a.runOnUiThread{
                        if(stop.get()||a.isDestroyed||a.isFinishing)return@runOnUiThread
                        dialog.dismiss()
                        result.onSuccess{ids->
                            val title=if(assemble)files.first().name().substringBeforeLast('.')+" — compilation" else files.first().name()
                            NexusVideoEditActivity.open(a,ids,title,assemble,autoExport)
                        }.onFailure{AlertDialog.Builder(a).setMessage(it.message?:"Cloud verification failed")
                            .setPositiveButton("Close",null).show()}
                    }
                }
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{stop.set(true);worker.interrupt();dialog.dismiss()}
                worker.start()
        }
        val choices=AlertDialog.Builder(a).setTitle(if(assemble)"Assemble selected episodes" else "Edit cloud original")
            .setMessage(if(assemble)"Use the selected episode order. Remove only verified redundant edges; keep uncertain footage and original files."
                else "Verify the original and open the editing timeline.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton(if(assemble)"Assemble" else "Continue"){_,_->prepare(assemble)}
        if(assemble)choices.setNeutralButton("Edit timeline"){_,_->prepare(false)}
        choices.show()
    }
}
