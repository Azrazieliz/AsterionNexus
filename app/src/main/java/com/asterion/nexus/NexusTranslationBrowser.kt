package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import com.azrael.pixivdumpsync.NocturneDesign as Design
import com.openlocal.office.core.FgFilenameSearch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Browse the existing queue beyond Activity's live preview. Unlike a
 * running-state sort, the insertion key doesn't jump on each checkpoint.
 * Filter before slicing. Only one bound Library location backs each hit. */
internal object NexusTranslationBrowser {
    private const val PAGE=12
    private enum class Filter(val title:String,val where:String){
        ALL("All books","1"),
        ATTENTION("Needs attention","state IN ('wording_review','language_review','failed','waiting_remote','blocked_engine','blocked_layout','paused')"),
        WORK("Queued or running","state IN ('queued','running')"),
        EDITIONS("All completed drafts","state='draft_verified'"),
        REVIEW("Drafts to review","decision='review'"),
        ACCEPTED("Accepted by me","decision IN ('wording','lettering')")
    }
    private data class Hit(val key:Long,val sha:String,val state:String,val language:String,val done:Int,
                           val total:Int,val location:Long,val decision:String,val name:String="Original unavailable")
    private data class Page(val hits:List<Hit>,val newer:Boolean,val older:Boolean)
    private fun load(context:Context,filter:Filter,query:String,boundary:Long,newer:Boolean,
                     closed:AtomicBoolean):Page{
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
                        else if(query.isEmpty())list.add(row.copy(location=0L))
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
            WHERE l.id IN (SELECT MIN(id) FROM locations WHERE ($keys) GROUP BY sha256)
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
            activity.startActivity(Intent(activity,NexusRecoveryActivity::class.java).putExtra("sha256",sha))
        }
    }

    fun show(activity:Activity){
        val executor=Executors.newSingleThreadExecutor()
        val closed=AtomicBoolean(false)
        val panel=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            val pad=Design.px(activity,16)
            setPadding(pad,pad/2,pad,pad)
            setBackgroundColor(Design.surface)
        }
        val scroll=ScrollView(activity).apply{addView(panel)}
        val dialog=AlertDialog.Builder(activity).setTitle("All translations").setView(scroll)
            .setNegativeButton("Close",null).create()
        dialog.setOnDismissListener{closed.set(true);executor.shutdownNow()}
        val search=EditText(activity).apply{
            hint="Find a book by title"
            setTextColor(Design.white);setHintTextColor(Design.secondary)
            setSingleLine(true);minHeight=Design.px(activity,48)
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or
                android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        panel.addView(search)
        val results=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}
        var filter=Filter.ALL
        var busy=false
        var applied=""
        fun page(boundary:Long=0L,newer:Boolean=false){
            if(busy || closed.get())return
            busy=true
            search.isEnabled=false
            if(boundary==0L)applied=search.text.toString().trim()
            val mode=filter
            val query=applied
            results.removeAllViews()
            results.addView(Design.text(activity,"Reading saved jobs…",14f,Design.secondary))
            executor.execute{
                val read=runCatching{load(activity.applicationContext,mode,query,boundary,newer,closed)}
                activity.runOnUiThread{
                    if(closed.get() || activity.isDestroyed || activity.isFinishing)return@runOnUiThread
                    busy=false;search.isEnabled=true
                    results.removeAllViews()
                    read.onSuccess{data->
                        fun navigate(label:String,at:Long,up:Boolean=false){
                            results.addView(Design.action(activity,label,true){
                                if(search.text.toString().trim()!=query)page() else page(at,up)
                            },Design.lp(activity,8))
                        }
                        if(data.hits.isEmpty()){
                            results.addView(Design.text(activity,"No matching jobs. Refresh to see recent changes.",15f,Design.secondary))
                            if(boundary!=0L)navigate("Back to newest",0L)
                        }else{
                            if(data.newer)navigate("Newer jobs",data.hits.first().key,true)
                            for(hit in data.hits){
                                val state=when(hit.state){
                                    "wording_review"->"English wording needed"
                                    "language_review"->"Confirm language"
                                    "draft_verified"->NexusTranslationQueue.reviewLabel(hit.decision)
                                    "deferred_language"->"Chinese · index only"
                                    "waiting_remote"->"Waiting for original"
                                    "blocked_engine"->"Offline translator unavailable"
                                    "blocked_layout"->"Unsupported layout"
                                    else->hit.state.replace('_',' ').replaceFirstChar{it.uppercase()}
                                }
                                val parts=if(hit.total>0)" · "+hit.done+" / "+hit.total else ""
                                val line=if(hit.location>0)state+parts else "Open recovery"
                                results.addView(Design.action(activity,hit.name+"\n"+line){
                                    open(activity,hit.sha,hit.location)
                                }.apply{
                                    gravity=android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                                    background=Design.touch(activity,Design.raised,10)
                                },Design.lp(activity,6))
                            }
                            if(data.older)navigate("Older jobs",data.hits.last().key)
                        }
                    }.onFailure{
                        results.addView(Design.text(activity,"Couldn’t read these jobs. Refresh to retry.",15f,Design.secondary))
                    }
                    scroll.scrollTo(0,0)
                }
            }
        }
        val choose=Design.action(activity,filter.title){}
        choose.setOnClickListener{
            if(!busy)AlertDialog.Builder(activity).setTitle("Show translations")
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
