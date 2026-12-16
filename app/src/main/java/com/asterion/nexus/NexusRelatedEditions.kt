package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.os.CancellationSignal
import android.text.format.Formatter
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import com.ailm.android.runtime.NexusMetadataRead
import com.openlocal.office.core.FgTeraboxClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The extra row is only a continuation witness, never an additional tap
 * target. Previous reads are nearest-first from SQLite, not oldest-first. */
internal data class NexusRelatedWindow(val anchor:Long=0,val previous:Boolean=false){
    init{require(anchor>=0&&(!previous||anchor>0))}
    data class Page(val rows:List<NexusRegistry.Item>,val before:NexusRelatedWindow?,val after:NexusRelatedWindow?)
    fun page(raw:List<NexusRegistry.Item>):Page{
        check(raw.size<=LIMIT+1&&(anchor==0L||raw.isNotEmpty()))
        var prior=anchor
        for(row in raw){
            check(row.locationId>0)
            if(prior!=0L)check(if(previous)row.locationId>prior else row.locationId<prior)
            prior=row.locationId
        }
        val extra=raw.size>LIMIT
        val shown=raw.take(LIMIT).let{if(previous)it.reversed()else it}
        val hasEarlier=if(previous)extra else anchor!=0L
        val earlier=if(hasEarlier)NexusRelatedWindow(shown.first().locationId,true) else null
        val later=if(previous||extra)NexusRelatedWindow(shown.last().locationId) else null
        return Page(shown,earlier,later)
    }
    companion object{const val LIMIT=24}
}

/** One child of the active details sheet. No viewer is dispatched during a
 * read, after a lost window, or from a digest without its shown location. */
internal class NexusRelatedEditions(private val activity:Activity,private val origin:Uri,
                                    private val reads:CoroutineScope,private val visible:()->Boolean){
    private val app=activity.applicationContext
    private val design=com.azrael.pixivdumpsync.NocturneDesign
    private enum class Route(val label:String){
        DEVICE("On phone"),PIN("Offline pin"),CLOUD("TeraBox"),STORAGE("Review storage"),MISSING("Copy unavailable")
    }
    private data class Choice(val item:NexusRegistry.Item,val route:Route,
                              val objectId:Long=0,val path:String="",val md5:String="",val verifiedAt:Long=0)
    private data class Listed(val owner:String,val page:NexusRelatedWindow.Page,val rows:List<Choice>)
    private val status=design.text(activity,"",14f,design.secondary)
    private val labels=ArrayAdapter<String>(activity,android.R.layout.simple_list_item_1)
    private val list=ListView(activity).apply{adapter=labels}
    private lateinit var dialog:AlertDialog
    private var before:NexusRelatedWindow?=null
    private var after:NexusRelatedWindow?=null
    private var source:String?=null
    private var items=emptyList<Choice>()
    private var request:Job?=null
    private var selecting=false
    private var failed=false
    private val focus=ViewTreeObserver.OnWindowFocusChangeListener{focused->
        if(!focused&&selecting){
            request?.cancel()
            selecting=false
            if(alive()){
                status.text="Opening paused. Select the file again."
                controls(false)
            }
        }
    }

    private fun alive()=visible()&&dialog.isShowing&&!activity.isFinishing&&!activity.isDestroyed&&
        !activity.isChangingConfigurations

    private fun controls(busy:Boolean){
        list.isEnabled=!busy
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply{
            visibility=if(!failed&&before!=null)View.VISIBLE else View.GONE
            isEnabled=!busy
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply{
            visibility=if(failed||after!=null)View.VISIBLE else View.GONE
            text=if(failed)"Refresh" else "Next"
            isEnabled=!busy
        }
    }

    fun show():AlertDialog{
        val body=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            val gap=design.px(activity,16)
            status.setPadding(gap,gap,gap,gap)
            addView(status,LinearLayout.LayoutParams(-1,-2))
            addView(list,LinearLayout.LayoutParams(-1,-2))
        }
        dialog=AlertDialog.Builder(activity).setTitle("Related editions and outputs").setView(body)
            .setNegativeButton("Close",null).setNeutralButton("Previous",null).setPositiveButton("Next",null).create()
        dialog.setOnDismissListener{
            request?.cancel()
            dialog.window?.decorView?.viewTreeObserver?.takeIf{it.isAlive}?.removeOnWindowFocusChangeListener(focus)
            items=emptyList()
            labels.clear()
        }
        dialog.show()
        dialog.window?.decorView?.viewTreeObserver?.addOnWindowFocusChangeListener(focus)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener{before?.let(::load)}
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            if(failed)load(NexusRelatedWindow()) else after?.let(::load)
        }
        list.setOnItemClickListener{_,_,index,_->if(list.isEnabled)items.getOrNull(index)?.let(::choose)}
        load(NexusRelatedWindow())
        return dialog
    }

    private fun choice(registry:NexusRegistry,item:NexusRegistry.Item):Choice{
        val local=registry.localPresent(item)
        if(item.sourceKind!="cloud-verified")return Choice(item,if(local)Route.DEVICE else Route.STORAGE)
        val proof=registry.exactVerifiedCloudLocation(item)?:return Choice(item,Route.MISSING)
        val route=if(proof.pinned&&local)Route.PIN else Route.CLOUD
        return Choice(item,route,proof.fsId,proof.path,proof.md5,proof.verifiedAt)
    }

    private fun <T> requestRead(opening:Boolean,fetch:(NexusRegistry,NexusRegistry.Item,CancellationSignal)->T,accept:(T)->Unit){
        if(!alive()||request?.isActive==true)return
        val expected=source
        selecting=opening
        controls(true)
        status.text=if(opening)"Checking the selected copy…" else "Reading related files…"
        request=reads.launch{
            val stop=CancellationSignal()
            try{
                val result=NexusMetadataRead.read{
                    val owner=NexusLibraryProvider.selectedOriginal(app,origin)
                    val key=owner.registeredSelectionKey()
                    check(expected==null||expected==key)
                    val value=fetch(NexusRegistry(app),owner,stop)
                    stop.throwIfCanceled()
                    check(key==NexusLibraryProvider.selectedOriginal(app,origin).registeredSelectionKey())
                    value
                }
                if(!alive())return@launch
                if(opening&&dialog.window?.decorView?.hasWindowFocus()!=true){
                    status.text="Opening paused. Select the file again."
                    return@launch
                }
                accept(result)
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){
                if(alive()){
                    failed=true
                    status.text=if(opening)"This copy changed or is unavailable. Refresh before opening it."
                        else "Couldn’t confirm related files. Refresh or reopen the original."
                    items=emptyList()
                    labels.clear()
                }
            }finally{
                stop.cancel()
                selecting=false
                if(alive())controls(false)
            }
        }
    }

    private fun load(window:NexusRelatedWindow){
        requestRead(false,{registry,owner,stop->
            val rows=registry.relatedWindow(owner.sha256,window.anchor,window.previous,NexusRelatedWindow.LIMIT+1,stop)
            val page=window.page(rows)
            Listed(owner.registeredSelectionKey(),page,page.rows.map{stop.throwIfCanceled();choice(registry,it)})
        }){result->
            source=result.owner
            before=result.page.before;after=result.page.after;items=result.rows;failed=false
            val names=items.groupingBy{it.item.displayName}.eachCount()
            labels.clear()
            labels.addAll(items.map{option->
                val item=option.item
                val suffix=if(names[item.displayName]==1)"" else " · "+item.sha256.take(10)
                NexusDeviceRootLabel.literal(item.displayName)+"\n"+option.route.label+" · "+
                    Formatter.formatFileSize(activity,item.length)+suffix
            })
            status.text=if(items.isEmpty())"No recorded related files." else "Select a copy to open or review."
        }
    }

    private fun choose(shown:Choice){
        if(shown.route==Route.MISSING){
            status.text="No verified location for this copy. Review the original’s storage."
            return
        }
        requestRead(true,{registry,owner,stop->
            val item=checkNotNull(registry.relatedSelection(owner.sha256,shown.item,stop))
            val fresh=choice(registry,item)
            check(fresh==shown.copy(item=item))
            val uri=when(fresh.route){
                Route.DEVICE->NexusLibraryProvider.uriForLocalReceipt(app,item)
                Route.PIN->NexusLibraryProvider.uriForCollection(app,item.sha256,item.locationId,true)
                Route.CLOUD->{
                    FgTeraboxClient.forScope(app,item.accountKey).requireScope(item.accountKey)
                    NexusLibraryProvider.uriForItem(app,item)
                }
                Route.STORAGE->NexusLibraryProvider.uriForItem(app,item)
                Route.MISSING->error("Related copy unavailable")
            }
            check(NexusLibraryProvider.selectedOriginal(app,uri).registeredSelectionKey()==item.registeredSelectionKey())
            uri
        }){uri->
            selecting=false
            if(shown.route==Route.STORAGE)NexusRetentionActions.show(activity,uri)
            else NexusFileOpen.openSaved(activity,uri,shown.item.mime,shown.item.displayName)
            dialog.dismiss()
        }
    }
}
