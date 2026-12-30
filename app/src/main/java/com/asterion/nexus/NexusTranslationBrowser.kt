package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.CancellationSignal
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.azrael.pixivdumpsync.NocturneDesign as Design
import com.openlocal.office.core.FgFilenameSearch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Browse the existing queue beyond Activity's live preview. Unlike a
 * running-state sort, the insertion key doesn't jump on each checkpoint.
 * Filter before slicing. Only one bound Library location backs each hit. */
internal object NexusTranslationBrowser {
    private const val PAGE=12
    private enum class Filter(val title:String,val where:String,val index:NexusBookCoverage.Filter?=null){
        ALL("All translation jobs","1"),
        ATTENTION("Needs attention","state IN ('wording_review','language_review','failed','waiting_remote','blocked_engine','blocked_layout','paused')"),
        WORK("Queued or running","state IN ('queued','running')"),
        CANCELLED("Cancelled","state='cancelled'"),
        EDITIONS("All completed drafts","state='draft_verified'"),
        REVIEW("Drafts to review","decision='review'"),
        ACCEPTED("Accepted by me","decision IN ('wording','lettering')"),
        INDEX("Private book index","",NexusBookCoverage.Filter.ALL),
        GAPS("Index · coverage gaps","",NexusBookCoverage.Filter.GAPS),
        NEVER("Index · not queued","",NexusBookCoverage.Filter.NOT_QUEUED),
        PROCESSING("Index · in progress","",NexusBookCoverage.Filter.ACTIVE)
    }
    private data class Hit(val key:Long,val sha:String,val state:String,val language:String,val done:Int,
                           val total:Int,val location:Long,val decision:String,val name:String="Original unavailable",
                           val book:NexusBookCoverage.Source?=null)
    private data class Page(val hits:List<Hit>,val newer:Boolean,val older:Boolean,val totals:NexusBookCoverage.Totals?=null)
    private fun load(context:Context,filter:Filter,query:String,boundary:Long,newer:Boolean,
                     closed:AtomicBoolean,signal:CancellationSignal):Page{
        filter.index?.let{mode->
            val result=NexusBookIndex(context).coverageReader().use{
                NexusBookCoverage.page(it,mode,query,boundary,newer,PAGE,signal)
            }
            return Page(result.rows.map{
                Hit(it.key,it.sha,it.state,"",it.done,it.total,it.location,"",it.title,it)
            },result.newer,result.older,result.totals)
        }
        val direction=if(newer)"ASC" else "DESC"
        val operator=if(newer)">" else "<"
        var cursor=if(boundary==0L)Long.MAX_VALUE else boundary
        val list=ArrayList<Hit>()
        val registry=NexusRegistry(context)
        NexusTranslationQueue.DB(context).use{queue->
            registry.retainedResultIndex().use{library->
                while(list.size<=PAGE){
                    if(closed.get() || Thread.currentThread().isInterrupted)throw InterruptedException()
                    val batch=queue.readableDatabase.rawQuery("""SELECT * FROM (
                        SELECT j.rowid AS job_id,j.sha,j.state,j.language,j.next,j.total,j.source_location,
                            ${NexusTranslationQueue.REVIEW_DECISION} AS decision
                        FROM jobs j WHERE j.rowid $operator ?)
                        WHERE ${filter.where} ORDER BY job_id $direction LIMIT 64""",arrayOf(cursor.toString())).use{rows->
                        buildList{while(rows.moveToNext())add(Hit(rows.getLong(0),rows.getString(1),
                            rows.getString(2),rows.getString(3),rows.getInt(4),rows.getInt(5),rows.getLong(6),rows.getString(7)))}
                    }
                    if(batch.isEmpty())break
                    val titles=sourceTitles(library.readableDatabase,batch.map{it.sha to it.location},query)
                    for(row in batch){
                        val title=titles[row.sha]
                        if(title!=null)list.add(row.copy(location=title.first,name=title.second))
                        else if(query.isEmpty())list.add(row.copy(location=0L,
                            name=if(row.location==0L)"Choose original · "+row.sha.take(8) else "Original unavailable"))
                        if(list.size>PAGE)break
                    }
                    cursor=batch.last().key
                    if(batch.size<64)break
                }
            }
        }
        val visible=list.take(PAGE)
        return Page(if(newer)visible.asReversed() else visible,
            if(newer)list.size>PAGE else boundary!=0L,if(newer)boundary!=0L else list.size>PAGE)
    }

    /** Match the selected source before applying the title filter. A
     * pre-migration row with no location remains recovery, never a choice
     * of the first surviving same-byte copy. */
    internal fun sourceTitles(db:android.database.sqlite.SQLiteDatabase,batch:List<Pair<String,Long>>,
                              query:String):Map<String,Pair<Long,String>>{
        require(batch.size in 1..64 && batch.all{it.second>=0} && batch.distinctBy{it.first}.size==batch.size)
        val selected=batch.filter{it.second>0}
        if(selected.isEmpty())return emptyMap()
        val keys=selected.joinToString(" OR "){"(sha256=? AND id=?)"}
        val args=ArrayList<String>()
        selected.forEach{args.add(it.first);args.add(it.second.toString())}
        val match=FgFilenameSearch.Field.REGISTERED.match(query,args)
        val titles=mutableMapOf<String,Pair<Long,String>>()
        db.rawQuery("""SELECT l.sha256,l.id,l.display_name FROM locations l
            WHERE l.id IN (SELECT MIN(id) FROM locations WHERE ($keys) GROUP BY sha256 HAVING COUNT(*)=1)
            AND $match""",
            args.toTypedArray()).use{c->while(c.moveToNext())
                titles[c.getString(0)]=c.getLong(1) to c.getString(2)
        }
        return titles
    }

    fun open(activity:Activity,sha:String,location:Long){
        if(location>0 && sha.matches(Regex("[a-f0-9]{64}"))){
            NexusTranslationPanel(activity,NexusLibraryProvider.uriForCollection(activity,sha,location,false)).show()
        }else if(sha.matches(Regex("[a-f0-9]{64}"))){
            NexusTranslationCopies.choose(activity,sha)
        }
    }

    fun show(activity:Activity,index:Boolean=false){
        val executor=Executors.newSingleThreadExecutor()
        val closed=AtomicBoolean(false)
        val signal=CancellationSignal()
        val panel=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            val pad=Design.px(activity,16)
            setPadding(pad,pad/2,pad,pad)
            setBackgroundColor(Design.surface)
        }
        val scroll=ScrollView(activity).apply{addView(panel)}
        val dialog=AlertDialog.Builder(activity).setTitle("Translations & book index").setView(scroll)
            .setNegativeButton("Close",null).create()
        dialog.setOnDismissListener{closed.set(true);signal.cancel();executor.shutdownNow()}
        val search=EditText(activity).apply{
            hint="Find a book by title"
            setTextColor(Design.white);setHintTextColor(Design.secondary)
            setSingleLine(true);minHeight=Design.px(activity,48)
            filters=arrayOf(android.text.InputFilter.LengthFilter(256))
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or
                android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        panel.addView(search)
        val results=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}
        var filter=if(index)Filter.INDEX else Filter.ALL
        var busy=false
        var applied=""
        var totals:NexusBookCoverage.Totals?=null
        fun active()=!closed.get()&&!activity.isFinishing&&!activity.isDestroyed
        fun notice(text:String)=Toast.makeText(activity,text,Toast.LENGTH_LONG).show()
        fun inspect(book:NexusBookCoverage.Source){
            if(busy||!active())return
            if(book.location<=0){
                notice(if(book.state=="ambiguous")"Open the intended copy’s Book index from Library."
                    else "Restore the original copy. A different location cannot reopen this index.")
                return
            }
            busy=true
            executor.execute{
                val app=activity.applicationContext
                val registry=NexusRegistry(app)
                val source=runCatching{
                    val item=book.resolve(registry)
                    val info=NexusBookIndex(app).status(item.sha256)
                    val needsNetwork=item.sourceKind=="cloud-verified" || !registry.localPresent(item)
                    val uri=NexusLibraryProvider.uriForItem(app,book.resolve(registry))
                    Triple(uri,info,needsNetwork)
                }
                activity.runOnUiThread{
                    if(!active())return@runOnUiThread
                    busy=false
                    source.onFailure{notice(it.message?:"Reopen the original book.")}
                    source.onSuccess{(uri,info,remote)->
                        val detail=AlertDialog.Builder(activity).setTitle(book.title)
                            .setMessage(info+"\n\n"+(if(remote)"This copy uses TeraBox." else "Stored on this phone.")+
                                " Indexing can queue private English drafts for eligible Japanese or Korean originals.")
                            .setNegativeButton("Close",null)
                            .setNeutralButton("Read"){_,_->
                                if(!runCatching{NexusFileOpen.openNative(activity,uri,book.mime,book.title,-1L)}.getOrDefault(false))
                                    notice("This reader could not reopen the selected edition.")
                            }
                            .setPositiveButton(when(book.state){
                                "not_queued"->"Start index"
                                "running","queued","preparing"->"Resume queue"
                                else->"Check / retry"
                            },null).show()
                        detail.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{button->
                            if(busy||!active())return@setOnClickListener
                            busy=true
                            button.isEnabled=false
                            detail.setMessage("Checking the selected original…")
                            executor.execute{
                                val status=runCatching{
                                    val item=book.resolve(registry)
                                    check(!closed.get())
                                    NexusBookIndex(app).retry(item.sha256,item.locationId)
                                }
                                activity.runOnUiThread done@{
                                    if(!active())return@done
                                    busy=false
                                    if(detail.isShowing)detail.setMessage(status.getOrElse{
                                        it.message?:"Couldn’t queue the selected book. Refresh to retry."
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }
        fun page(boundary:Long=0L,newer:Boolean=false){
            if(busy || closed.get())return
            busy=true
            search.isEnabled=false
            if(boundary==0L)applied=search.text.toString().trim()
            val mode=filter
            val query=applied
            results.removeAllViews()
            val books=mode.index!=null
            results.addView(Design.text(activity,if(books)"Checking private text coverage…" else "Reading saved jobs…",14f,Design.secondary))
            executor.execute{
                val read=runCatching{load(activity.applicationContext,mode,query,boundary,newer,closed,signal)}
                activity.runOnUiThread{
                    if(closed.get() || activity.isDestroyed || activity.isFinishing)return@runOnUiThread
                    busy=false;search.isEnabled=true
                    results.removeAllViews()
                    read.onSuccess{data->
                        if(boundary==0L)totals=data.totals
                        if(books)totals?.let{
                            results.addView(Design.text(activity,it.label(),15f,Design.white),Design.lp(activity,6))
                            results.addView(Design.text(activity,
                                "All supported registered books at last refresh. Copies count once. OCR isn’t verified text; current source access is checked separately.",
                                13f,Design.secondary),Design.lp(activity,4))
                        }
                        fun navigate(label:String,at:Long,up:Boolean=false){
                            results.addView(Design.action(activity,label,true){
                                if(search.text.toString().trim()!=query)page() else page(at,up)
                            },Design.lp(activity,8))
                        }
                        if(data.hits.isEmpty()){
                            results.addView(Design.text(activity,if(books)"No matching books." else "No matching jobs. Refresh to see recent changes.",15f,Design.secondary))
                            if(boundary!=0L)navigate("Back to newest",0L)
                        }else{
                            if(data.newer)navigate(if(books)"Newer books" else "Newer jobs",data.hits.first().key,true)
                            for(hit in data.hits){
                                val state=when(hit.state){
                                    "wording_review"->"English wording needed"
                                    "language_review"->"Confirm language"
                                    "draft_verified"->NexusTranslationQueue.reviewLabel(hit.decision)
                                    "deferred_language"->"Chinese · optional offline model unavailable"
                                    "waiting_remote"->"Waiting for original"
                                    "blocked_engine"->"Translator unavailable"
                                    "blocked_layout"->"Unsupported layout"
                                    else->hit.state.replace('_',' ').replaceFirstChar{it.uppercase()}
                                }
                                val parts=if(hit.total>0 && hit.state!="cancelled")" · "+hit.done+" / "+hit.total else ""
                                val line=hit.book?.label()?:if(hit.location>0)state+parts else "Select copy or recover original"
                                results.addView(Design.action(activity,hit.name+"\n"+line){
                                    if(hit.book!=null)inspect(hit.book) else if(!busy)open(activity,hit.sha,hit.location)
                                }.apply{
                                    gravity=android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                                    background=Design.touch(activity,Design.raised,10)
                                },Design.lp(activity,6))
                            }
                            if(data.older)navigate(if(books)"Older books" else "Older jobs",data.hits.last().key)
                        }
                    }.onFailure{
                        results.addView(Design.text(activity,if(books)"Couldn’t verify index coverage. Refresh to retry."
                            else "Couldn’t read these jobs. Refresh to retry.",15f,Design.secondary))
                    }
                    scroll.scrollTo(0,0)
                }
            }
        }
        val choose=Design.action(activity,filter.title){}
        choose.setOnClickListener{
            if(!busy)AlertDialog.Builder(activity).setTitle("Show translations or book index")
                .setItems(Filter.values().map{it.title}.toTypedArray()){_,pos->
                    filter=Filter.values()[pos];choose.text=filter.title;page()
                }.setNegativeButton("Cancel",null).show()
        }
        search.setOnEditorActionListener{_,_,_->page();true}
        panel.addView(Design.weighted(activity,choose,Design.action(activity,"Find / refresh",true){page()}))
        panel.addView(results,Design.lp(activity,8))
        dialog.show()
        page()
    }
}
