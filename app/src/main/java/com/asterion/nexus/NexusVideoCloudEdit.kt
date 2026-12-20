package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.graphics.Typeface
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

object NexusVideoCloudEdit{
    fun open(a:Activity,uri:Uri,title:String,mime:String)=open(
        a,listOf(NexusFileOpen.PlaybackItem(uri,mime,title,uri.toString())),false)

    fun openAssembly(a:Activity,selected:List<NexusFileOpen.PlaybackItem>)=openAssembly(a,selected,emptyList())
    internal fun openAssembly(a:Activity,selected:List<NexusFileOpen.PlaybackItem>,locations:List<String>,stillSelected:()->Boolean={true}){
        require(locations.isEmpty()||locations.size==selected.size)
        if(selected.size>=2&&stillSelected())open(a,selected,true,locations.toList(),stillSelected)
    }

    private fun open(a:Activity,files:List<NexusFileOpen.PlaybackItem>,assemble:Boolean,locations:List<String> = emptyList(),stillSelected:()->Boolean={true}){
        val selection=runCatching{
            files.map{item->
                require(item.mime().startsWith("video/"))
                val exact=NexusVideoInputs.selectedCloudUri(item.uri(),item.identity())
                NexusFileOpen.PlaybackItem(exact,item.mime(),item.name(),item.identity())
            }
        }.getOrElse{
            AlertDialog.Builder(a).setMessage("Refresh the TeraBox folder and choose the exact videos again. No timeline was opened.")
                .setPositiveButton("Close",null).show()
            return
        }
        if(!assemble){
            AlertDialog.Builder(a).setTitle("Edit cloud original")
                .setMessage("Verify the original and open the editing timeline.")
                .setNegativeButton("Cancel",null).setPositiveButton("Continue"){_,_->
                    NexusVideoEditActivity.openCloud(a,selection,selection.first().name(),false,false)
                }.show()
            return
        }
        chooseOrder(a,selection.map{it.name()},locations){indices,title,export->
            NexusVideoEditActivity.openCloud(a,indices.map{selection[it]},title,true,export,stillSelected)
        }
    }

    /** Library and TeraBox use the same order/track confirmation. A folder
     * may contain many more than 100 videos, but an export is one subset. */
    internal fun openRegisteredAssembly(a:Activity,files:List<NexusRegistry.Item>){
        val selection=files.toList()
        if(selection.any{it.locationId<=0 || !it.mime.startsWith("video/")} ||
            selection.distinctBy{it.sha256}.size!=selection.size){
            AlertDialog.Builder(a).setMessage("Choose one current copy of each different episode.")
                .setPositiveButton("Close",null).show()
            return
        }
        chooseOrder(a,selection.map{it.displayName}){indices,title,export->
            NexusVideoEditActivity.openSelection(a,indices.map{selection[it].sha256},title,
                indices.map{selection[it].locationId},automatic=true,autoExport=export)
        }
    }

    private fun chooseOrder(a:Activity,names:List<String>,locations:List<String> = emptyList(),commit:(List<Int>,String,Boolean)->Unit){
        if(names.size !in 2..100){
            AlertDialog.Builder(a).setMessage("Choose 2–100 originals for one assembly.")
                .setPositiveButton("Close",null).show()
            return
        }
        val selection=names.indices.toList()
        val plan=NexusEpisodeOrder.plan(names)
        val title=plan.outputTitle?:"Assembled episodes"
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
            lines.text=ordered.mapIndexed{index,item->(index+1).toString()+". "+names[item]+
                (locations.getOrNull(item)?.let{"\n"+it}?:"")}.joinToString("\n\n")
        }
        toggle.setOnClickListener{
            val numeric=ordered===selection
            ordered=if(numeric)plan.indices else selection
            toggle.text=if(numeric)"Restore selected order" else "Use episode numbers"
            heading.text=(if(numeric)"Episode number order" else "Selected order")+" · "+selection.size+" episodes"
            refresh()
        }
        refresh()
        AlertDialog.Builder(a).setTitle(title).setView(scroll)
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Edit timeline"){_,_->commit(ordered,title,false)}
            .setNeutralButton("Assemble now"){_,_->commit(ordered,title,true)}
            .show()
    }
}
