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
        val inferred=if(assemble)NexusEpisodeOrder.plan(files.map{it.name()}) else null
        val ordered=if(inferred?.recognized==true)inferred.indices.map{files[it]} else files
        val title=if(assemble)inferred?.title?:files.first().name().substringBeforeLast('.')+" — compilation" else files.first().name()
        fun prepare(autoExport:Boolean){
                val stop=AtomicBoolean(false)
                val dialog=AlertDialog.Builder(a).setTitle("Verifying video").setMessage("Checking cloud identity…").setCancelable(false).setNegativeButton("Stop",null).show()
                val worker=Thread{
                    val result=runCatching{
                        ordered.mapIndexed{index,item->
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
                            NexusVideoEditActivity.open(a,ids,title,assemble,autoExport)
                        }.onFailure{AlertDialog.Builder(a).setMessage(it.message?:"Cloud verification failed")
                            .setPositiveButton("Close",null).show()}
                    }
                }
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{stop.set(true);worker.interrupt();dialog.dismiss()}
                worker.start()
        }
        val orderText=if(assemble)ordered.take(12).mapIndexed{index,item->"${index+1}. ${item.name()}"}.joinToString("\n")+
            if(ordered.size>12)"\n… ${ordered.size-12} more; review complete order in the timeline." else "" else ""
        val choices=AlertDialog.Builder(a).setTitle(if(assemble)title else "Edit cloud original")
            .setMessage(if(assemble)(if(inferred?.recognized==true)"Suggested episode order" else "Selected playback order")+
                "\n\n"+orderText+"\n\nVerify each source. Only confirmed repeated edges may be removed; originals remain unchanged."
                else "Verify the original and open the editing timeline.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton(if(assemble)"Edit timeline" else "Continue"){_,_->prepare(false)}
        if(assemble)choices.setNeutralButton("Assemble now"){_,_->prepare(true)}
        choices.show()
    }
}
