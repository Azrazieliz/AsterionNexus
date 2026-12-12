package com.asterion.nexus

import android.content.Intent
import android.text.InputFilter
import android.text.format.Formatter
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.core.widget.doAfterTextChanged
import com.azrael.pixivdumpsync.NocturneDesign as UI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** A native browser, not a separate package interpreter or job engine. Only
 * metadata is paged here. Selection goes back through the actual wire reader,
 * edit surface, independently authorized control or retained job journal. */
internal class NexusAsterionShelf(
    private val host:NexusAsterionWorkspaceActivity,
    pick:()->Unit,
    create:()->Unit,
    working:()->Unit
):LinearLayout(host){
    private val pageSize=20
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val tabs=LinearLayout(host)
    private val commands=LinearLayout(host).apply{orientation=VERTICAL}
    private val search=EditText(host)
    private val rows=LinearLayout(host).apply{orientation=VERTICAL}
    private var operations=false
    private var offset=0
    private var pending:Job?=null
    private data class Row(val title:String,val source:String,val identity:String,val select:()->Unit)

    init{
        orientation=VERTICAL
        val more=UI.chip(host,"More"){}
        more.setOnClickListener{anchor->
            android.widget.PopupMenu(host,anchor).apply{
                fun entry(name:String,action:()->Unit){
                    menu.add(name).setOnMenuItemClickListener{action();true}
                }
                entry("New indexed document",create)
                entry("Working documents · indexed editor",working)
                entry("Acquisition and recovery"){host.startActivity(Intent(host,NexusNativeAcquisitionActivity::class.java))}
                entry("Research and evidence"){host.startActivity(Intent(host,NexusNativeResearchActivity::class.java))}
                entry("Reference review"){host.startActivity(Intent(host,NexusNativeReferenceActivity::class.java))}
                entry("Embedded Library sources"){host.startActivity(Intent(host,NexusEmbeddedDataActivity::class.java))}
                entry("K07 migration and status"){host.startActivity(Intent(host,NexusNativeMigrationActivity::class.java))}
                entry("Refresh"){refresh()}
            }.show()
        }
        addView(UI.row(host).apply{
            addView(UI.action(host,"Open",true,pick),LinearLayout.LayoutParams(0,-2,1f))
            addView(UI.action(host,"First editions"){
                host.startActivity(Intent(host,NexusFirstFilesActivity::class.java))
            },LinearLayout.LayoutParams(0,-2,1.65f).apply{marginStart=UI.px(host,6);marginEnd=UI.px(host,6)})
            addView(more)
        })
        addView(UI.action(host,"File Creator",true){
            host.startActivity(Intent(host,NexusCreatorActivity::class.java))
        },UI.lp(host,8))
        addView(UI.action(host,"Executable packs"){
            host.startActivity(Intent(host,NexusExecutablePackActivity::class.java))
        },UI.lp(host,8))
        addView(UI.space(host,12))
        addView(HorizontalScrollView(host).apply{isHorizontalScrollBarEnabled=false;addView(tabs)})
        addView(commands)
        search.apply{
            setSingleLine(true)
            setTextColor(UI.white)
            setHintTextColor(UI.secondary)
            minHeight=UI.px(host,52)
            filters=arrayOf(InputFilter.LengthFilter(256))
            doAfterTextChanged{offset=0;load(true)}
        }
        addView(search)
        addView(rows)
        sections()
    }
    private fun sections(){
        tabs.removeAllViews()
        fun tab(label:String,value:Boolean){
            tabs.addView(UI.chip(host,label,operations==value){
                if(operations!=value){
                    operations=value
                    offset=0
                    search.text.clear()
                    sections()
                }
                refresh()
            })
        }
        tab("Library",false)
        tab("Operations",true)
        commands.removeAllViews()
        commands.addView(UI.space(host,8))
        search.hint=if(operations)"Find by role, target, job or status" else "Find registered files"
        commands.addView(UI.text(host,if(operations)"Private jobs · select a target to reopen its receipt"
            else "Registered originals · read-only",13f,UI.secondary))
    }
    fun close(){scope.cancel()}
    fun refresh()=load(false)
    private fun load(debounce:Boolean){
        pending?.cancel()
        val term=search.text.toString().trim()
        val start=offset
        val jobs=operations
        rows.removeAllViews()
        rows.addView(ProgressBar(host))
        pending=scope.launch{
            if(debounce)delay(220)
            val result=try{
                runInterruptible(Dispatchers.IO){
                    if(jobs)journals(term,start) else originals(term,start)
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                rows.removeAllViews()
                rows.addView(UI.text(host,e.message?:"Could not read the selected source",14f,UI.danger))
                rows.addView(UI.action(host,"Retry"){refresh()})
                return@launch
            }
            rows.removeAllViews()
            if(result.isEmpty()){
                rows.addView(UI.text(host,when{
                    term.isNotEmpty()->"No matches on this page."
                    start>0->"No further entries."
                    jobs->"No retained operations."
                    else->"No Asterion files registered on this device."
                },15f,UI.secondary))
            }else{
                rows.addView(UI.eyebrow(host,"Showing "+(start+1)+" to "+(start+minOf(pageSize,result.size))))
                for(row in result.take(pageSize)){
                    rows.addView(UI.space(host,8))
                    rows.addView(UI.card(host,14).apply{
                        background=UI.touch(host)
                        addView(UI.eyebrow(host,row.source))
                        addView(UI.space(host,4))
                        addView(UI.text(host,row.title,16f,UI.white,true).apply{
                            maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
                        })
                        addView(UI.text(host,row.identity,13f,UI.secondary))
                        contentDescription=row.title+". "+row.source+". "+row.identity+
                            if(jobs)". Open retained operation" else ". Open original read-only"
                        isFocusable=true
                        setOnClickListener{row.select()}
                    })
                }
            }
            fun page(label:String,next:Int){
                rows.addView(UI.action(host,label){
                    offset=next;refresh()
                    requestRectangleOnScreen(android.graphics.Rect(0,0,width,1),true)
                })
            }
            if(start>0)page("Previous page",start-pageSize)
            if(result.size>pageSize&&start<=1_000_000-pageSize)page("Next page",start+pageSize)
        }
    }

    private fun originals(term:String,start:Int):List<Row>{
        val app=host.applicationContext
        return NexusRegistry(app).searchDevicePage(term,start,pageSize+1,"Asterion").map{item->
            val uri=NexusLibraryProvider.uriForItem(app,item)
            Row(item.displayName,item.sourceKind+" · "+Formatter.formatFileSize(app,item.length),
                "SHA-256 "+item.sha256.take(16)+" · location "+item.locationId){
                host.startActivity(Intent(host,NexusAsterionPackageActivity::class.java)
                    .setData(uri).putExtra("title",item.displayName))
            }
        }
    }

    private fun journals(term:String,start:Int):List<Row> =
        NexusNativeAcquisitionJobs.records(host.applicationContext).asSequence().mapNotNull{record->
            val id=record.getString("id")
            val target=record.optString("targetNamespace").ifBlank{record.optString("namespace","Unavailable")}
            val role=record.optString("targetDerivative").ifBlank{"Native file"}
            val state=record.optString("kind","Native operation")+" · "+record.optString("state","Unknown")
            val revision=record.optString("revision")
            if(term.isNotBlank()&&listOf(target,role,state,id,revision).none{it.contains(term,true)})return@mapNotNull null
            val source=if(revision.isNotBlank())"Source "+revision.take(12)+" · " else ""
            Row(role+" · "+target,state,source+"job "+id.take(12)){
                host.startActivity(Intent(host,NexusNativeAcquisitionActivity::class.java)
                    .putExtra(NexusNativeAcquisitionActivity.EXTRA_FOCUS_JOB,id))
            }
        }.drop(start).take(pageSize+1).toList()
}
