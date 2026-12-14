package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.graphics.Typeface
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
        val selection=files.toList()
        if(!assemble){
            AlertDialog.Builder(a).setTitle("Edit cloud original")
                .setMessage("Verify the original and open the editing timeline.")
                .setNegativeButton("Cancel",null).setPositiveButton("Continue"){_,_->
                    NexusVideoEditActivity.openCloud(a,selection,selection.first().name(),false,false)
                }.show()
            return
        }
        if(selection.size !in 2..100){
            AlertDialog.Builder(a).setMessage("Choose 2–100 originals for one assembly.")
                .setPositiveButton("Close",null).show()
            return
        }
        val plan=NexusEpisodeOrder.plan(selection.map{it.name()})
        val title=plan.title?.takeIf{it.length in 1..150&&it.none{c->c=='/'||c=='\\'||c.isISOControl()}}
            ?:"Assembled episodes"
        var ordered=selection
        val inset=(16*a.resources.displayMetrics.density).toInt()
        val content=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;setPadding(inset,inset/2,inset,inset)}
        val scroll=ScrollView(a).apply{addView(content)}
        fun label(value:String,bold:Boolean=false)=TextView(a).apply{
            text=value;textSize=if(bold)16f else 14f
            if(bold)setTypeface(typeface,Typeface.BOLD)
            setPadding(0,inset/3,0,inset/3)
            content.addView(this)
        }
        val heading=label("Selected order · "+selection.size+" episodes",true)
        for(note in plan.notes)label(note)
        label(NexusEpisodeOrder.mp4Policy)
        val toggle=Button(a).apply{text="Use episode numbers";isAllCaps=false}
        if(plan.changesOrder)content.addView(toggle)
        val lines=label("")
        fun refresh(){
            lines.text=ordered.mapIndexed{index,item->(index+1).toString()+". "+item.name()}.joinToString("\n\n")
        }
        toggle.setOnClickListener{
            val numeric=ordered===selection
            ordered=if(numeric)plan.indices.map{selection[it]} else selection
            toggle.text=if(numeric)"Restore selected order" else "Use episode numbers"
            heading.text=(if(numeric)"Episode number order" else "Selected order")+" · "+selection.size+" episodes"
            refresh()
        }
        refresh()
        AlertDialog.Builder(a).setTitle(title).setView(scroll)
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Edit timeline"){_,_->NexusVideoEditActivity.openCloud(a,ordered,title,true,false)}
            .setNeutralButton("Assemble now"){_,_->NexusVideoEditActivity.openCloud(a,ordered,title,true,true)}
            .show()
    }
}
