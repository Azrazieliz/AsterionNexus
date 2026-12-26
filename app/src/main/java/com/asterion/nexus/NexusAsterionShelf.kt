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
    private enum class Section { KNOWLEDGE, ORIGINALS, OPERATIONS }
    private var section=Section.KNOWLEDGE
    private var offset=0
    private var anchor:NexusResultIndex.Cursor?=null
    private var pending:Job?=null
    private var opening:Job?=null
    private val notice=UI.text(host,"",14f,UI.danger).apply{visibility=View.GONE}
    private data class Row(val title:String,val source:String,val detail:String,val details:(()->Unit)?=null,
                           val select:()->Unit)
    private data class Rows(val items:List<Row>,val incomplete:Boolean=false,val before:NexusResultIndex.Cursor?=null,
                            val after:NexusResultIndex.Cursor?=null)

    init{
        orientation=VERTICAL
        val more=UI.chip(host,"More"){}
        more.setOnClickListener{menuButton->
            android.widget.PopupMenu(host,menuButton).apply{
                fun entry(name:String,action:()->Unit){
                    menu.add(name).setOnMenuItemClickListener{action();true}
                }
                entry("First editions"){host.startActivity(Intent(host,NexusFirstFilesActivity::class.java))}
                entry("Executable packs"){host.startActivity(Intent(host,NexusExecutablePackActivity::class.java))}
                entry("Creator studies and approvals"){host.startActivity(Intent(host,NexusCreatorActivity::class.java))}
                entry("Private jobs"){show(Section.OPERATIONS)}
                entry("New indexed document",create)
                entry("Working documents",working)
                entry("Acquisition and recovery"){host.startActivity(Intent(host,NexusNativeAcquisitionActivity::class.java))}
                entry("Research and evidence"){host.startActivity(Intent(host,NexusNativeResearchActivity::class.java))}
                entry("Reference review"){host.startActivity(Intent(host,NexusNativeReferenceActivity::class.java))}
                entry("Embedded Library sources"){host.startActivity(Intent(host,NexusEmbeddedDataActivity::class.java))}
                entry("K07 migration and status"){host.startActivity(Intent(host,NexusNativeMigrationActivity::class.java))}
                entry("Refresh"){anchor=null;offset=0;refresh()}
            }.show()
        }
        addView(UI.row(host).apply{
            addView(UI.action(host,"Create Knowledge",true){
                host.startActivity(NexusKnowledgeCreationActivity.ordinary(host))
            },LinearLayout.LayoutParams(0,-2,1.6f))
            addView(UI.action(host,"Open file",false,pick),LinearLayout.LayoutParams(0,-2,1f).apply{
                marginStart=UI.px(host,6);marginEnd=UI.px(host,6)
            })
            addView(more)
        })
        addView(UI.space(host,12))
        addView(HorizontalScrollView(host).apply{isHorizontalScrollBarEnabled=false;addView(tabs)})
        addView(commands)
        search.apply{
            setSingleLine(true)
            setTextColor(UI.white)
            setHintTextColor(UI.secondary)
            minHeight=UI.px(host,52)
            filters=arrayOf(InputFilter.LengthFilter(256))
            doAfterTextChanged{offset=0;anchor=null;load(true)}
        }
        addView(search)
        addView(notice)
        addView(rows)
        sections()
    }
    private fun show(next:Section){
        if(section!=next){
            section=next
            offset=0;anchor=null
            search.text.clear()
            sections()
        }
        refresh()
    }
    private fun sections(){
        tabs.removeAllViews()
        fun tab(label:String,value:Section){
            tabs.addView(UI.chip(host,label,section==value){show(value)})
        }
        tab("Saved Knowledge",Section.KNOWLEDGE)
        tab("Original files",Section.ORIGINALS)
        if(section==Section.OPERATIONS)tab("Private jobs",Section.OPERATIONS)
        commands.removeAllViews()
        commands.addView(UI.space(host,8))
        val (hint,label)=when(section){
            Section.KNOWLEDGE->"Find saved Knowledge" to "Open a saved revision."
            Section.ORIGINALS->"Find registered files" to "Original files registered on this phone."
            Section.OPERATIONS->"Find private jobs" to "Open the saved record for a job."
        }
        search.hint=hint
        commands.addView(UI.text(host,label,13f,UI.secondary))
        if(section==Section.KNOWLEDGE)commands.addView(UI.action(host,"K07 · Identification index"){
            host.startActivity(NexusKnowledgeQuestionsActivity.catalogHome(host))
        })
    }
    fun close(){scope.cancel()}
    fun refresh()=load(false)
    private fun load(debounce:Boolean){
        pending?.cancel()
        opening?.cancel()
        notice.visibility=View.GONE
        val term=search.text.toString().trim()
        val start=offset
        val selected=section
        val cursor=anchor
        rows.removeAllViews()
        rows.addView(ProgressBar(host))
        pending=scope.launch{
            if(debounce)delay(220)
            val result=try{
                runInterruptible(Dispatchers.IO){
                    when(selected){
                        Section.KNOWLEDGE->knowledge(term,cursor)
                        Section.ORIGINALS->Rows(originals(term,start))
                        Section.OPERATIONS->Rows(journals(term,start))
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){
                rows.removeAllViews()
                rows.addView(UI.text(host,"Could not read the selected list.",14f,UI.danger))
                rows.addView(UI.action(host,"Retry"){refresh()})
                return@launch
            }
            rows.removeAllViews()
            if(result.incomplete){
                rows.addView(UI.text(host,"The saved Knowledge list is incomplete.",15f,UI.secondary))
                rows.addView(UI.action(host,"Retry"){refresh()})
            }
            if(result.items.isEmpty()&&!result.incomplete){
                rows.addView(UI.text(host,when{
                    term.isNotEmpty()->"No matches on this page."
                    start>0||cursor!=null->"No further entries."
                    selected==Section.OPERATIONS->"No private jobs saved."
                    selected==Section.ORIGINALS->"No original Asterion files registered on this phone."
                    else->"No Knowledge saved yet. Create Knowledge or open an existing file."
                },15f,UI.secondary))
            }else{
                for(row in result.items.take(pageSize)){
                    rows.addView(UI.space(host,8))
                    rows.addView(UI.card(host,14).apply{
                        background=UI.touch(host)
                        addView(UI.eyebrow(host,row.source))
                        addView(UI.space(host,4))
                        addView(UI.text(host,row.title,16f,UI.white,true).apply{
                            maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
                        })
                        addView(UI.text(host,row.detail,13f,UI.secondary))
                        contentDescription=row.title+". "+row.source+". "+row.detail+when(selected){
                            Section.KNOWLEDGE->". Open saved revision"
                            Section.ORIGINALS->". Open original read-only"
                            Section.OPERATIONS->". Open saved job"
                        }
                        isFocusable=true
                        setOnClickListener{row.select()}
                    })
                    row.details?.let{details->
                        rows.addView(UI.action(host,"Revision details",false,details).apply{
                            contentDescription="Revision details for "+row.title
                        })
                    }
                }
            }
            fun page(label:String,move:()->Unit){
                rows.addView(UI.action(host,label){
                    move();refresh()
                    requestRectangleOnScreen(android.graphics.Rect(0,0,width,1),true)
                })
            }
            if(selected==Section.KNOWLEDGE){
                result.before?.let{previous->page("Previous page"){anchor=previous}}
                result.after?.let{next->page("Next page"){anchor=next}}
            }else{
                if(start>0)page("Previous page"){offset=start-pageSize}
                if(result.items.size>pageSize&&start<=1_000_000-pageSize)page("Next page"){offset=start+pageSize}
            }
        }
    }

    private fun knowledge(term:String,after:NexusResultIndex.Cursor?):Rows{
        val app=host.applicationContext
        val page=NexusResultIndex.page(app,NexusResultIndex.Filter(query=term,knowledgeOnly=true),after,pageSize)
        val items=page.items.map{item->
            val ref=item.ref
            val details={host.startActivity(NexusExecutableResultsActivity.focus(host,ref))}
            val human=ref.profile!="K07"
            Row(ref.title,NexusInitialBaselines.profiles.getValue(ref.profile),
                "Revision ${ref.revision.take(12)} · ${Formatter.formatFileSize(app,ref.bytes)}",
                details.takeIf{human}){
                if(human)openKnowledge(ref) else details()
            }
        }
        return Rows(items,page.incomplete,page.previous,page.next)
    }

    private fun openKnowledge(ref:NexusResultIndex.Ref){
        if(opening?.isActive==true)return
        notice.visibility=View.GONE
        opening=scope.launch{
            try{
                val next=runInterruptible(Dispatchers.IO){
                    val app=host.applicationContext
                    val row=NexusKnowledgeFiles.resolve(app,ref.id,ref.sha)
                    require(NexusResultIndex.knowledge(row)==ref)
                    NexusKnowledgeFiles.opening(host,row).putExtra("project",ref.project)
                }
                if(isAttachedToWindow&&!host.isFinishing&&!host.isDestroyed)host.startActivity(next)
            }catch(stop:CancellationException){throw stop}
            catch(_:Exception){
                notice.text="This saved revision could not be opened. No other revision was opened."
                notice.visibility=View.VISIBLE
            }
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
