package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.azrael.pixivdumpsync.AppPower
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
                    AlertDialog.Builder(a).setTitle("Organization unavailable").setMessage(it.message.orEmpty().take(180)).setPositiveButton("Close",null).show()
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
            val options=sources.map{
                val status=when{it.enabled->"Enabled";it.needsVerification->"Verify folder";else->"Paused"}
                it.name+" · "+status+(if(it.recursive)" · Nested folders" else "")
            }.toMutableList()
            val routing=NexusArtworkOrganization.settings(a,scope)
            options.add("Run enabled sources now");options.add("Move history and rollback");options.add("Last cycle status")
            options.add("Artwork identity routing · "+when{
                !routing.enabled->"Paused"
                !routing.identified->"Verify folders"
                else->"Enabled"
            })
            AlertDialog.Builder(a).setTitle(literal(label))
                .setItems(options.toTypedArray()){_,i->
                    when(i){
                        sources.size->if(sources.any{it.enabled})cycle(a,scope,label)
                            else AlertDialog.Builder(a).setTitle("No automatic sources enabled")
                                .setMessage("Choose an ingress folder and review its destination rules first.")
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
    private fun artwork(a:Activity,scope:String,label:String){
        val config=NexusArtworkOrganization.settings(a,scope)
        val layout=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;val p=(18*resources.displayMetrics.density).toInt();setPadding(p,p,p,p)}
        if(config.enabled&&!config.identified)layout.addView(TextView(a).apply{
            text="Routing on hold. Check the saved paths below and tap Enable to verify these two folders."
        })
        layout.addView(TextView(a).apply{text="Use Core's verified character and content routing for this ingress folder. Nexus moves files into existing folders and suggests missing destinations for review."})
        val source=EditText(a).apply{hint="Existing artwork ingress folder";setText(config.source);setSingleLine()}
        val destination=EditText(a).apply{hint="Existing organized artwork root";setText(config.destination);setSingleLine()}
        layout.addView(source);layout.addView(destination)
        val d=AlertDialog.Builder(a).setTitle("Artwork identity routing").setView(layout)
            .setNegativeButton("Cancel",null)
            .setNeutralButton("Pause"){_,_->run(a,"Pause artwork routing",{NexusArtworkOrganization.configure(a,scope,config.source,config.destination,false)}){account(a,scope,label)}}
            .setPositiveButton("Enable",null).create()
        d.setOnShowListener{
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val src=source.text.toString().trim();val dest=destination.text.toString().trim()
                val checked=runCatching{NexusArtworkOrganization.validateRoots(src,dest)}
                if(checked.isFailure){destination.error=checked.exceptionOrNull()?.message;return@setOnClickListener}
                d.dismiss()
                AlertDialog.Builder(a).setTitle("Enable verified artwork moves?")
                    .setMessage(literal(src)+"\n→ "+literal(dest)+"\n\nOnly high-confidence Core routes; exact byte verification and reversible receipts.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Enable"){_,_->
                        val power=AppPower.ticket()
                        run(a,"Enable artwork routing",{NexusArtworkOrganization.configure(a,scope,src,dest,true,power)}){account(a,scope,label)}
                    }.show()
            }
        }
        d.show()
    }
    private fun edit(a:Activity,scope:String,label:String,source:NexusAutomaticOrganization.Source){
        val layout=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;val p=(18*resources.displayMetrics.density).toInt();setPadding(p,p,p,p)}
        if(source.needsVerification)layout.addView(TextView(a).apply{
            text="On hold. Check the saved folder and tap Enable to verify its current identity."
        })
        layout.addView(TextView(a).apply{text="Select a dedicated folder of independent, complete media. Existing destination rules are retained. Complete standalone documents and media are routed by existing rules. Confirmed model and cosplay identities are reused; packages with unresolved dependencies and unidentified artwork remain for review."})
        val root=EditText(a).apply{hint="Existing cloud ingress folder";setText(source.root);setSingleLine()}
        layout.addView(root)
        val recursive=CheckBox(a).apply{text="Include nested folders";isChecked=source.recursive||source.root.isBlank()}
        layout.addView(recursive)
        val d=AlertDialog.Builder(a).setTitle(source.name).setView(layout)
            .setNegativeButton("Cancel",null)
            .setNeutralButton("Pause"){_,_->run(a,"Pause automatic source",{NexusAutomaticOrganization.configure(a,scope,source.id,source.root,false)}){account(a,scope,label)}}
            .setPositiveButton("Enable",null).create()
        d.setOnShowListener{
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val path=root.text.toString().trim()
                if(path.isBlank()){root.error="Choose the actual standalone-file folder";return@setOnClickListener}
                val nested=recursive.isChecked
                d.dismiss()
                AlertDialog.Builder(a).setTitle("Enable this source?")
                    .setMessage(literal(path)+"\n"+(if(nested)"Include nested folders; move only independent book/document containers from nested folders. Dependency-sensitive groups stay intact." else "Direct standalone files only.")+"\nOnly this account. No overwrites or deletions. Verified moves can be undone in history.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Enable"){_,_->
                        val power=AppPower.ticket()
                        run(a,"Enable automatic source",{NexusAutomaticOrganization.configure(a,scope,source.id,path,true,nested,power)}){account(a,scope,label)}
                    }.show()
            }
        }
        d.show()
    }
    fun runNow(a:Activity,scope:String,label:String)=cycle(a,scope,label)
    fun configureAccount(a:Activity,scope:String,label:String)=account(a,scope,label)
    private fun cycle(a:Activity,scope:String,label:String){
        val stop=AtomicBoolean(false)
        val power=AppPower.ticket()
        val progress=AlertDialog.Builder(a).setTitle("Organizing "+literal(label)).setMessage("Checking approved ingress files and remote identities")
            .setCancelable(false).setNegativeButton("Stop this run"){_,_->stop.set(true)}.show()
        worker.execute{
            val result=runCatching{
                val context=a.applicationContext
                val cycle=NexusAutomaticOrganization.run(context,scope){stop.get()||!AppPower.current(context,power)}
                val note=when{
                    !AppPower.current(context,power)->"\nPower changed. Start a fresh run after resuming Nexus."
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
