package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import kotlinx.coroutines.*

/** Choose the same canonical identity consumed by the naming verifier. A
 * name, translated label or alias is a search term, never the identifier. */
internal object NexusNamingCharacters {
    internal data class Entry(val id:String,val name:String,val series:String,val localized:String){
        fun label()=listOfNotNull(name,localized.takeIf{it.isNotBlank()&&it!=name},series,id)
            .joinToString(" · "){NexusCloudTreeActions.literal(it)}
    }
    internal data class Page(val entries:List<Entry>,val previous:Boolean,val next:Boolean)
    private const val PAGE=24
    private val matches=listOf("c.character_id","c.canonical_name","c.localized_name","c.romaji_name",
        "s.series_code","s.canonical_title","s.localized_title").joinToString(" OR "){
        "instr(replace(nexus_collection_fold($it),'ς','σ'),term)>0"
    }

    internal fun page(db:SQLiteDatabase,query:String,anchor:String?=null,back:Boolean=false,
        signal:CancellationSignal?=null):Page{
        require(query.length<=256&&!query.any{it.isISOControl()})
        require(!back||!anchor.isNullOrEmpty())
        val args=mutableListOf<String>()
        val sql=buildString{
            if(query.isNotBlank()){
                append("WITH words(term) AS (SELECT replace(nexus_collection_fold(?),'ς','σ')) ")
                args.add(query.trim())
            }
            append("SELECT c.character_id,c.canonical_name,s.canonical_title,c.localized_name ")
            append("FROM fusion_characters c JOIN fusion_series s ON s.series_code=c.primary_series_code ")
            if(query.isNotBlank())append("CROSS JOIN words ")
            append("WHERE trim(c.character_id)<>'' AND trim(c.canonical_name)<>'' AND trim(s.canonical_title)<>'' ")
            if(anchor!=null){
                append(if(back)"AND c.character_id<? " else "AND c.character_id>? ")
                args.add(anchor)
            }
            if(query.isNotBlank()){
                append("AND ($matches OR instr(replace(nexus_collection_aliases(s.aliases_json),'ς','σ'),term)>0 ")
                append("OR EXISTS (SELECT 1 FROM fusion_character_aliases a WHERE a.character_id=c.character_id ")
                append("AND instr(replace(nexus_collection_fold(a.alias_value),'ς','σ'),term)>0)) ")
            }
            append("ORDER BY c.character_id ").append(if(back)"DESC" else "ASC").append(" LIMIT ").append(PAGE+1)
        }
        val found=ArrayList<Entry>(PAGE+1)
        db.rawQuery(sql,args.toTypedArray(),signal).use{rows->
            while(rows.moveToNext()){
                signal?.throwIfCanceled()
                found.add(Entry(rows.getString(0),rows.getString(1),rows.getString(2),rows.getString(3)))
            }
        }
        val more=found.size>PAGE
        if(more)found.removeAt(PAGE)
        if(back)found.reverse()
        return Page(found,if(back)more else anchor!=null,if(back)anchor!=null else more)
    }

    fun show(a:Activity,choose:(Entry)->Unit){
        val app=a.applicationContext
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val content=LinearLayout(a).apply{
            orientation=LinearLayout.VERTICAL
            val pad=(16*resources.displayMetrics.density).toInt()
            setPadding(pad,0,pad,0)
        }
        val query=EditText(a).apply{
            hint="Name, alias, series or ID"
            setSingleLine()
            imeOptions=EditorInfo.IME_ACTION_SEARCH
        }
        val status=TextView(a)
        val rows=ListView(a).apply{isSaveEnabled=false}
        val controls=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
        fun button(title:String)=Button(a).apply{
            text=title
            isAllCaps=false
            controls.addView(this,LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f))
        }
        val previous=button("Previous")
        val again=button("Search")
        val next=button("Next")
        content.addView(query)
        content.addView(status)
        val height=(a.resources.displayMetrics.heightPixels*0.34f).toInt()
        content.addView(rows,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,height))
        content.addView(controls)
        val dialog=AlertDialog.Builder(a).setTitle("Find a character").setView(content)
            .setNegativeButton("Cancel",null).create()
        var task:Job?=null
        var request:CancellationSignal?=null
        var visible:Page?=null
        fun cancel(){
            task?.cancel()
            request?.cancel()
            request=null
        }
        fun search(anchor:String?=null,back:Boolean=false,delayTyping:Boolean=false){
            cancel()
            val text=query.text.toString()
            previous.isEnabled=false;next.isEnabled=false
            visible=null
            rows.adapter=null
            if(text.length>256||text.any{it.isISOControl()}){
                status.text="Use up to 256 characters of plain text."
                return
            }
            val signal=CancellationSignal()
            request=signal
            status.text="Searching the local catalogue…"
            task=scope.launch{
                if(delayTyping)delay(300)
                val found=try{
                    runInterruptible(Dispatchers.IO){
                        signal.throwIfCanceled()
                        StandaloneRuntime.initialize(app)
                        LocalDatabase(app).use{page(it.readableDatabase,text,anchor,back,signal)}
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){
                    if(request===signal)status.text="Catalogue unavailable. Tap Search to retry."
                    return@launch
                }
                if(request!==signal||a.isFinishing||a.isDestroyed||!dialog.isShowing)return@launch
                visible=found
                rows.adapter=ArrayAdapter(a,android.R.layout.simple_list_item_1,found.entries.map{it.label()})
                rows.setSelection(0)
                previous.isEnabled=found.entries.isNotEmpty()&&found.previous
                next.isEnabled=found.entries.isNotEmpty()&&found.next
                status.text=when{
                    found.entries.isNotEmpty()->"Choose the matching character and series."
                    anchor!=null->"Catalogue changed. Tap Search to start again."
                    text.isBlank()->"No characters linked to a series yet. Add one in Taxonomy."
                    else->"No matching character. Try another name or series."
                }
            }
        }
        dialog.setOnDismissListener{cancel();scope.cancel()}
        rows.setOnItemClickListener{_,_,position,_->
            val row=visible?.entries?.getOrNull(position)?:return@setOnItemClickListener
            dialog.dismiss()
            choose(row)
        }
        previous.setOnClickListener{visible?.entries?.firstOrNull()?.let{search(it.id,true)}}
        next.setOnClickListener{visible?.entries?.lastOrNull()?.let{search(it.id)}}
        again.setOnClickListener{search()}
        query.doAfterTextChanged{search(delayTyping=true)}
        query.setOnEditorActionListener{_,id,_->if(id==EditorInfo.IME_ACTION_SEARCH){search();true}else false}
        dialog.show()
        search()
    }
}
