package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.widget.CheckBox
import android.widget.Button
import android.widget.ScrollView
import com.azrael.pixivdumpsync.AppPower
import com.asterion.nexus.NexusOrganizationFolders.Folder
import android.widget.LinearLayout
import android.widget.TextView
import com.openlocal.office.core.FgTeraboxClient
import com.asterion.nexus.NexusCloudTreeActions.literal
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object NexusOrganizationActions{
    private val worker=Executors.newSingleThreadExecutor()
    private fun active(a:Activity)=!a.isDestroyed&&!a.isFinishing
    private fun <T> run(a:Activity,title:String,action:()->T,done:(T)->Unit){
        val dialog=AlertDialog.Builder(a).setTitle(title).setMessage("Checking the selected account").setCancelable(false).show()
        worker.execute{
            val result=runCatching(action)
            a.runOnUiThread{
                if(!active(a))return@runOnUiThread
                dialog.dismiss()
                result.onSuccess(done).onFailure{
                    val reason=when{
                        (it as? FgTeraboxClient.MetadataFailure)?.sessionExpired==true->
                            "Reconnect this account in TeraBox, then choose the folders again."
                        it is java.io.IOException->"TeraBox could not verify this request. Check the connection and reopen settings."
                        it is IllegalArgumentException||it is IllegalStateException->it.message.orEmpty().take(180)
                        else->"Could not confirm these settings. Check TeraBox and try again."
                    }
                    AlertDialog.Builder(a).setTitle("Organization unavailable").setMessage(reason).setPositiveButton("Close",null).show()
                }
            }
        }
    }
    fun show(a:Activity){
        run(a,"Open cloud organization",{FgTeraboxClient.accounts(a.applicationContext)}){accounts->
            when(accounts.size){
                0->AlertDialog.Builder(a).setMessage("Connect a TeraBox account in Library first.").setPositiveButton("Close",null).show()
                1->account(a,accounts[0].scope,accounts[0].label)
                else->AlertDialog.Builder(a).setTitle("Automatic cloud organization")
                    .setItems(accounts.map{literal(it.label)}.toTypedArray()){_,i->account(a,accounts[i].scope,accounts[i].label)}
                    .setNegativeButton("Close",null).show()
            }
        }
    }
    private fun account(a:Activity,scope:String,label:String){
        run(a,"Load organization settings",{NexusAutomaticOrganization.sources(a,scope)}){sources->
            val options=sources.map{it.name+" · "+(if(it.enabled)"Enabled" else "Paused")+(if(it.recursive)" · Nested folders" else "")}.toMutableList()
            options.add("Run file sources now");options.add("Move history and rollback");options.add("Last file cycle");options.add("Artwork folders · "+if(NexusArtworkOrganization.settings(a,scope).enabled)"Enabled" else "Paused")
            AlertDialog.Builder(a).setTitle(literal(label))
                .setItems(options.toTypedArray()){_,i->
                    when(i){
                        sources.size->if(sources.any{it.enabled})cycle(a,scope,label)
                            else AlertDialog.Builder(a).setTitle("No file sources enabled")
                                .setMessage("Choose an incoming folder and review its rules first.")
                                .setPositiveButton("Manage sources"){_,_->account(a,scope,label)}
                                .setNegativeButton("Close",null).show()
                        sources.size+1->NexusCloudActions.history(a,scope)
                        sources.size+2->AlertDialog.Builder(a).setTitle("Last organization cycle").setMessage(NexusAutomaticOrganization.lastStatus(a,scope)).setPositiveButton("Close",null).show()
                        sources.size+3->artwork(a,scope,label)
                        else->edit(a,scope,label,sources[i])
                    }
                }
                .setNegativeButton("Close",null).show()
        }
    }
    private fun folderButton(a:Activity,scope:String,title:String,initial:Folder?,picked:(Folder)->Unit)=Button(a).apply{
        isAllCaps=false
        fun caption(folder:Folder?)=title+"\n"+(folder?.let{literal(it.path)}?:"Choose a TeraBox folder")
        text=caption(initial)
        setOnClickListener{
            NexusOrganizationFolders.choose(a,scope,title){selection->
                text=caption(selection)
                picked(selection)
            }
        }
    }
    private fun editor(a:Activity)=LinearLayout(a).apply{
        orientation=LinearLayout.VERTICAL
        val p=(18*resources.displayMetrics.density).toInt()
        setPadding(p,p,p,p)
    }
    private fun retained(scope:String,path:String,id:Long)=Folder(scope,path,id).takeIf{it.matches(scope,path,id)}
    internal fun artwork(a:Activity,scope:String,label:String){
        val config=NexusArtworkOrganization.settings(a,scope)
        var source=retained(scope,config.source,config.sourceId)
        var destination=retained(scope,config.destination,config.destinationId)
        val layout=editor(a)
        val note=TextView(a).apply{
            text=if(config.enabled&&(source==null||destination==null))"Choose both folders again to verify the saved locations."
            else "Organise artwork moves verified matches into existing folders. Missing destinations stay for review."
        }
        layout.addView(note)
        layout.addView(folderButton(a,scope,"Artwork arrives in",source){source=it})
        layout.addView(folderButton(a,scope,"Organise into",destination){destination=it})
        fun save(from:Folder?,to:Folder?,power:AppPower.Ticket){
            run(a,if(from==null)"Pause artwork moves" else "Verify artwork folders",{
                NexusArtworkOrganization.configure(a,scope,config,from,to,power)
            }){account(a,scope,label)}
        }
        val builder=AlertDialog.Builder(a).setTitle("Artwork folders").setView(ScrollView(a).apply{addView(layout)})
            .setNegativeButton("Cancel",null).setPositiveButton("Review",null)
        if(config.enabled)builder.setNeutralButton("Pause"){_,_->save(null,null,AppPower.ticket(a))}
        val d=builder.create()
        d.setOnShowListener{
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val src=source
                val dest=destination
                if(src==null||dest==null){note.text="Choose both folders before continuing.";return@setOnClickListener}
                val checked=runCatching{NexusArtworkOrganization.validateRoots(src.path,dest.path)}
                if(checked.isFailure){note.text=checked.exceptionOrNull()?.message;return@setOnClickListener}
                val power=AppPower.ticket(a)
                if(!AppPower.current(a,power)){note.text="Resume Nexus before enabling artwork moves.";return@setOnClickListener}
                AlertDialog.Builder(a).setTitle("Enable verified artwork moves?")
                    .setMessage(literal(label)+"\n"+literal(src.path)+"\n→ "+literal(dest.path)+
                        "\n\nOnly when Organise artwork runs. You can undo verified moves in Move history.")
                    .setNegativeButton("Back",null)
                    .setPositiveButton("Enable"){_,_->d.dismiss();save(src,dest,power)}.show()
            }
        }
        d.show()
    }
    private fun edit(a:Activity,scope:String,label:String,source:NexusAutomaticOrganization.Source){
        val layout=editor(a)
        var chosen=retained(scope,source.root,source.sourceId)
        val note=TextView(a).apply{
            text=if(source.root.isNotBlank()&&chosen==null)"Confirm the saved folder by choosing it again:\n"+literal(source.root)
            else "Choose a dedicated incoming folder. Nexus moves complete files using your existing destination rules."
        }
        layout.addView(note)
        layout.addView(folderButton(a,scope,"Incoming files",chosen){chosen=it})
        val recursive=CheckBox(a).apply{text="Include nested folders";isChecked=source.recursive}
        layout.addView(recursive)
        fun save(choice:Folder?,nested:Boolean,power:AppPower.Ticket){
            run(a,if(choice==null)"Pause automatic source" else "Verify incoming folder",{
                NexusAutomaticOrganization.configure(a,scope,source,choice,nested,power)
            }){account(a,scope,label)}
        }
        val builder=AlertDialog.Builder(a).setTitle(source.name).setView(ScrollView(a).apply{addView(layout)})
            .setNegativeButton("Cancel",null).setPositiveButton("Review",null)
        if(source.enabled)builder.setNeutralButton("Pause"){_,_->save(null,false,AppPower.ticket(a))}
        val d=builder.create()
        d.setOnShowListener{
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val folder=chosen
                if(folder==null){note.text="Choose the incoming folder before continuing.";return@setOnClickListener}
                val nested=recursive.isChecked
                val power=AppPower.ticket(a)
                if(!AppPower.current(a,power)){note.text="Resume Nexus before enabling this source.";return@setOnClickListener}
                AlertDialog.Builder(a).setTitle("Enable automatic file moves?")
                    .setMessage(literal(label)+" · "+source.name+"\n"+literal(folder.path)+"\n\n"+
                        (if(nested)"Also check nested folders for independent book and comic archives or PDFs." else "Direct standalone files only.")+
                        "\nNo overwrites or deletions. You can undo verified moves in Move history.")
                    .setNegativeButton("Back",null)
                    .setPositiveButton("Enable"){_,_->d.dismiss();save(folder,nested,power)}.show()
            }
        }
        d.show()
    }
    fun runNow(a:Activity,scope:String,label:String)=cycle(a,scope,label)
    fun configureAccount(a:Activity,scope:String,label:String)=account(a,scope,label)
    private fun cycle(a:Activity,scope:String,label:String){
        val stop=AtomicBoolean(false)
        val progress=AlertDialog.Builder(a).setTitle("Organizing "+label).setMessage("Checking approved ingress files and remote identities")
            .setCancelable(false).setNegativeButton("Stop this run"){_,_->stop.set(true)}.show()
        worker.execute{
            val result=runCatching{
                val context=a.applicationContext
                val cycle=NexusAutomaticOrganization.run(context,scope){stop.get()}
                val note=when{
                    stop.get()->"\nRun stopped. Automatic source settings are unchanged."
                    !cycle.moreWork->""
                    runCatching{NexusOrganizationJob.requestContinuation(context)}.getOrDefault(false)->
                        "\nMore approved files remain. The next batch is queued."
                    else->"\nMore files remain. Progress is saved; resume from Run now."
                }
                cycle.message+note
            }
            a.runOnUiThread{
                if(!active(a))return@runOnUiThread
                progress.dismiss()
                AlertDialog.Builder(a).setTitle("Organization cycle")
                    .setMessage(result.getOrNull()?:("Cycle incomplete: "+result.exceptionOrNull()?.javaClass?.simpleName))
                    .setPositiveButton("Close",null).setNeutralButton("Move history"){_,_->NexusCloudActions.history(a,scope)}.show()
            }
        }
    }
}
