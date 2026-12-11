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
        val tools=LinearLayout(host)
        tools.addView(UI.action(host,"Open",true,pick),LinearLayout.LayoutParams(0,-2,1f))
        tools.addView(View(host),LinearLayout.LayoutParams(UI.px(host,8),1))
        tools.addView(UI.action(host,"New document",false,create),LinearLayout.LayoutParams(0,-2,1.5f))
        addView(tools)
        addView(UI.space(host,8))
        addView(UI.action(host,"Working documents · indexed editor",false,working))
        addView(UI.space(host,16))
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
        tabs.addView(UI.chip(host,"Refresh"){refresh()})
        commands.removeAllViews()
        commands.addView(UI.space(host,12))
        search.hint=if(operations)"Find retained work" else "Find registered files"
        if(!operations){
            commands.addView(UI.text(host,"Registered on this device · originals open read-only. Use Open to select another source.",14f,UI.secondary))
        }else{
            fun tool(name:String,destination:Class<*>){
                commands.addView(UI.action(host,name){host.startActivity(Intent(host,destination))})
                commands.addView(UI.space(host,4))
            }
            tool("File Creator, acquisition and recovery",NexusNativeAcquisitionActivity::class.java)
            tool("Research and evidence",NexusNativeResearchActivity::class.java)
            tool("Independent reference review",NexusNativeReferenceActivity::class.java)
            tool("Embedded data and migration source",NexusEmbeddedDataActivity::class.java)
            tool("K07 migration and signed status",NexusNativeMigrationActivity::class.java)
            commands.addView(UI.eyebrow(host,"Retained operations"))
        }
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
                        addView(UI.text(host,row.title,16f,UI.white,true))
                        addView(UI.text(host,row.source,14f,UI.secondary))
                        addView(UI.text(host,row.identity,13f,UI.subdued))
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
        NexusNativeAcquisitionJobs.records(host.applicationContext).asSequence().map{record->
            val id=record.getString("id")
            val title=record.optString("targetNamespace").ifBlank{record.optString("namespace","Unavailable")}
            val state=record.optString("kind","Native operation")+" · "+record.optString("state","Unknown")
            Triple(id,title,state)
        }.filter{(id,title,state)->term.isBlank()||title.contains(term,true)||state.contains(term,true)||id.contains(term,true)}
            .drop(start).take(pageSize+1).map{(id,title,state)->
                Row(title,state,"Operation "+id.take(12)){
                    host.startActivity(Intent(host,NexusNativeAcquisitionActivity::class.java)
                        .putExtra(NexusNativeAcquisitionActivity.EXTRA_FOCUS_JOB,id))
                }
            }.toList()
}
