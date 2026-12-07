package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import com.openlocal.office.core.FgTeraboxDocumentsProvider

object NexusVideoCloudEdit{
    fun open(a:Activity,uri:Uri,title:String,mime:String)=open(
        a,listOf(NexusFileOpen.PlaybackItem(uri,mime,title,uri.toString())),false)

    fun openAssembly(a:Activity,selected:List<NexusFileOpen.PlaybackItem>){
        if(selected.size>=2)open(a,selected,true)
    }

    private fun open(a:Activity,files:List<NexusFileOpen.PlaybackItem>,assemble:Boolean){
        val valid=files.all{item->
            item.mime().startsWith("video/")&&runCatching{
                FgTeraboxDocumentsProvider.scopedFile(item.uri()).size>0
            }.getOrDefault(false)
        }
        if(!valid){
            AlertDialog.Builder(a).setMessage("Choose readable TeraBox videos.")
                .setPositiveButton("Close",null).show()
            return
        }
        val inferred=if(assemble)NexusEpisodeOrder.plan(files.map{it.name()}) else null
        val ordered=if(inferred?.recognized==true)inferred.indices.map{files[it]} else files
        val title=if(assemble)inferred?.title?:"Assembled episodes" else files.first().name()
        fun prepare(autoExport:Boolean){
            NexusVideoEditActivity.openCloud(a,ordered,title,assemble,autoExport)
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
