package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.openlocal.office.core.CsvSession
import com.openlocal.office.core.DocxSession
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.SdocxSession
import com.openlocal.office.core.XlsxSession
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import android.text.TextWatcher
import android.text.Editable
import org.json.JSONObject
import org.json.JSONArray
import java.io.File

/** Native office editing uses the original Rounder sessions and saves an independent copy. */
internal object NexusOfficeEditor {
    private data class Position(val sheet:Int,val row:Int,val column:Int)
    private data class Field(val text:String,val kind:XlsxSession.CellKind?=null)
    private fun hash(bytes:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(""){"%02x".format(it.toInt() and 255)}
    private class Document(val bytes:ByteArray,val kind:String){
        private val word=if(kind=="docx")DocxSession.open(bytes) else null
        private val sheet=if(kind=="xlsx")XlsxSession.open(bytes) else null
        private val table=if(kind=="csv")CsvSession.parse(bytes) else null
        private val note=if(kind=="sdocx")SdocxSession.open(bytes) else null
        val sourceHash=hash(bytes)
        val sheetNames=sheet?.let{workbook->(0 until workbook.sheetCount()).map(workbook::sheetName)}.orEmpty()
        val paragraphCount get()=word?.paragraphCount()?:0
        val canEdit get()=when{note!=null->note.editable();sheet!=null->sheetNames.isNotEmpty();word!=null->paragraphCount>0;else->true}
        fun rows(index:Int)=when{word!=null->paragraphCount;sheet!=null->sheet.maxRow(index);table!=null->table.rowCount();else->1}
        fun columns(index:Int)=when{sheet!=null->sheet.maxCol(index);table!=null->table.columnCount();else->1}
        fun checkAddress(point:Position){
            require(point.sheet>=0&&point.row>=0&&point.column>=0){"Invalid edit address"}
            when{
                word!=null->require(point.sheet==0&&point.row<paragraphCount&&point.column==0)
                sheet!=null->require(point.sheet<sheetNames.size&&point.row<1048576&&point.column<16384)
                table!=null->require(point.sheet==0&&point.row<=table.rowCount()&&point.column<=1023){"Choose an existing CSV row or its next row"}
                else->require(point==Position(0,0,0))
            }
        }
        fun editable(point:Position):Boolean=when{
            word!=null->word.paragraphEditable(point.row)
            sheet!=null->sheet.canEditCell(point.sheet,point.row,point.column)
            note!=null->note.editable()
            else->true
        }
        fun field(point:Position):Field=when(kind){
            "docx"->Field(requireNotNull(word).paragraphText(point.row))
            "xlsx"->Field(requireNotNull(sheet).getTypedEditValue(point.sheet,point.row,point.column),
                sheet.getCellKind(point.sheet,point.row,point.column))
            "csv"->Field(requireNotNull(table).get(point.row,point.column))
            else->Field(requireNotNull(note).text())
        }
        fun edit(changes:Map<Position,Field>):ByteArray{
            require(changes.isNotEmpty())
            changes.forEach{(point,value)->
                checkAddress(point);require(editable(point)){"This field is protected"}
                require(if(kind=="xlsx")value.kind!=null else value.kind==null)
            }
            val result=when(kind){
                "docx"->DocxSession.open(bytes).apply{
                    changes.forEach{(point,value)->replaceParagraphText(point.row,value.text)}
                }.serialize()
                "xlsx"->XlsxSession.open(bytes).apply{
                    changes.forEach{(point,value)->setCellTyped(point.sheet,point.row,point.column,requireNotNull(value.kind),value.text)}
                }.serialize()
                "csv"->CsvSession.parse(bytes).apply{
                    changes.forEach{(point,value)->set(point.row,point.column,value.text)}
                }.serialize()
                else->SdocxSession.open(bytes).apply{setText(changes.values.single().text)}.serialize()
            }
            check(result.isNotEmpty()){"Edited copy is empty"}
            verifyEdited(result,changes)
            return result
        }
        fun verifyEdited(result:ByteArray,changes:Map<Position,Field>){
            val reopened=Document(result,kind)
            check(changes.all{(point,value)->reopened.field(point)==value}){"Edited copy did not preserve all selected values and types"}
            if(word!=null){
                check(reopened.paragraphCount==paragraphCount){"Edited copy changed paragraph structure"}
                for(index in 0 until paragraphCount){
                    val p=Position(0,index,0)
                    if(p !in changes)check(reopened.field(p)==field(p)){"An unselected paragraph changed"}
                }
            }
            if(sheet!=null)check(reopened.sheetNames==sheetNames){"Edited copy changed workbook sheet identity"}
        }
    }

    private fun position(p:Position)=JSONObject().put("sheet",p.sheet).put("row",p.row).put("column",p.column)
    private fun position(value:JSONObject)=Position(value.getInt("sheet"),value.getInt("row"),value.getInt("column"))
    private fun field(value:Field)=JSONObject().put("text",value.text).put("kind",value.kind?.name?:JSONObject.NULL)
    private fun field(value:JSONObject)=Field(value.getString("text"),
        if(value.isNull("kind"))null else XlsxSession.CellKind.valueOf(value.getString("kind")))
    private fun snapshot(pending:Map<Position,Field>,selected:Position?,raw:Field):JSONObject=
        JSONObject().put("pending",JSONArray().apply{
            pending.forEach{(p,f)->put(JSONObject().put("position",position(p)).put("field",field(f)))}
        }).put("selected",selected?.let(::position)?:JSONObject.NULL).put("raw",field(raw))
    private fun changes(value:JSONObject,document:Document):LinkedHashMap<Position,Field>{
        val result=linkedMapOf<Position,Field>()
        val rows=value.getJSONArray("pending")
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);val p=position(row.getJSONObject("position"));val f=field(row.getJSONObject("field"))
            document.checkAddress(p);require(document.editable(p)){"Draft field is no longer editable"}
            require((document.kind=="xlsx")== (f.kind!=null))
            require(result.put(p,f)==null){"Duplicate Office draft field"}
        }
        return result
    }


    private val address = Regex("([A-Z]{1,3})([1-9][0-9]{0,6})")

    @JvmStatic fun show(activity: Activity, original: Uri, mime: String?, name: String, executor: Executor, read: Callable<ByteArray>) {
        val kind = NexusOfficeDocuments.kind(mime, name)
        if (!NexusOfficeDocuments.editable(mime, name)) return
        val loading = AlertDialog.Builder(activity).setMessage("Opening original").setPositiveButton("Cancel", null).show()
        val task=java.util.concurrent.FutureTask<Unit> {
            val result = runCatching {
                val document=Document(read.call(),kind)
                val canonical=NexusPlaybackHistory.retainedSha(activity,original)
                require(canonical==null||canonical==document.sourceHash){"Selected original hash changed"}
                val opened=NexusOfficeDraft.open(File(activity.noBackupFilesDir,"nexus-office-drafts"),
                    original.toString(),document.sourceHash,kind)
                opened.snapshot?.let{
                    changes(it,document);it.optJSONObject("selected")?.let{p->document.checkAddress(position(p))}
                    field(it.getJSONObject("raw"))
                    require(!opened.prepared||it.optJSONObject("selected")!=null)
                }
                document to opened
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed || !loading.isShowing) return@runOnUiThread
                loading.dismiss()
                result.onSuccess { (document,opened) ->
                    if (document.canEdit) form(activity, name, document, opened)
                    else message(activity, "This original can be read but cannot be edited here.")
                }.onFailure { message(activity, "The original could not be opened for editing: "+(it.message?:"Read failed")) }
            }
        }
        loading.setOnDismissListener{if(!task.isDone)task.cancel(true)}
        executor.execute(task)
    }

    private fun form(activity:Activity,name:String,document:Document,opened:NexusOfficeDraft.Opened){
        val sheets=document.sheetNames
        val isParagraph=document.kind=="docx"
        val isNote=document.kind=="sdocx"
        val isWorkbook=document.kind=="xlsx"
        val kinds=XlsxSession.CellKind.values()
        val sheetChoice=Spinner(activity).apply{
            if(sheets.isNotEmpty())adapter=ArrayAdapter(activity,android.R.layout.simple_spinner_dropdown_item,sheets)
        }
        val typeChoice=Spinner(activity).apply{
            adapter=ArrayAdapter(activity,android.R.layout.simple_spinner_dropdown_item,
                listOf("Text","Number","Formula","Boolean","Blank"))
        }
        val target=EditText(activity).apply{
            hint=if(isParagraph)"Paragraph number" else "Cell address";setSingleLine(true)
            setText(if(isParagraph)"1" else "A1")
            if(isParagraph)inputType=InputType.TYPE_CLASS_NUMBER
        }
        val valueEditor=EditText(activity).apply{
            hint="Edit selected value";minLines=3;maxLines=12
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val status=TextView(activity)
        val retention=TextView(activity)
        val contextRows=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}
        val browsing=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL}
        val previous=android.widget.Button(activity).apply{text="Previous"}
        val next=android.widget.Button(activity).apply{text="Next"}
        val left=android.widget.Button(activity).apply{text="Left"}
        val right=android.widget.Button(activity).apply{text="Right"}
        val jump=android.widget.Button(activity).apply{text="Open"}
        val review=android.widget.Button(activity).apply{text="Review changes"}
        val revert=android.widget.Button(activity).apply{text="Revert selected"}
        val discard=android.widget.Button(activity).apply{text="Discard draft"}
        browsing.addView(previous);browsing.addView(next)
        if(!isParagraph){browsing.addView(left);browsing.addView(right)}
        val body=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            val pad=(12*resources.displayMetrics.density).toInt();setPadding(pad,0,pad,pad)
            if(sheets.size>1)addView(sheetChoice)
            if(!isNote){
                addView(LinearLayout(activity).apply{
                    orientation=LinearLayout.HORIZONTAL
                    addView(target,LinearLayout.LayoutParams(0,-2,1f));addView(jump)
                })
                addView(browsing)
                if(isParagraph)addView(contextRows)
                else addView(android.widget.HorizontalScrollView(activity).apply{addView(contextRows)})
            }
            if(isWorkbook)addView(typeChoice)
            addView(valueEditor);addView(status);addView(retention)
            addView(LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;addView(review);addView(revert)})
            addView(discard)
        }
        fun selection():Position{
            if(isNote)return Position(0,0,0)
            if(isParagraph){
                val row=target.text.toString().toIntOrNull()?:0
                require(row in 1..document.paragraphCount){"Choose an existing paragraph"}
                return Position(0,row-1,0)
            }
            val match=address.matchEntire(target.text.toString().trim().uppercase(Locale.ROOT))
                ?:throw IllegalArgumentException("Enter a cell address such as B12")
            val column=match.groupValues[1].fold(0){total,letter->total*26+(letter-'A'+1)}
            val row=match.groupValues[2].toInt()
            require(column in 1..16384&&row in 1..1048576){"Cell lies outside the worksheet"}
            return Position(sheetChoice.selectedItemPosition.coerceAtLeast(0),row-1,column-1).also(document::checkAddress)
        }
        val dialog=AlertDialog.Builder(activity).setTitle(name).setView(ScrollView(activity).apply{addView(body)})
            .setNegativeButton("Close (keep draft)",null).setPositiveButton("Save a copy",null).create()
        // Independent serial journal owner: closing the Activity's reader
        // executor cannot discard already enqueued draft snapshots.
        val writer=Executors.newSingleThreadExecutor()
        val latest=AtomicReference<JSONObject?>(null)
        val draining=AtomicBoolean(false)
        val closed=AtomicBoolean(false)
        fun drain(){
            if(!draining.compareAndSet(false,true))return
            try{writer.execute{
                try{
                    while(true){
                        val next=latest.getAndSet(null)?:break
                        val result=runCatching{opened.session.retain(next)}
                        activity.runOnUiThread{
                            if(!closed.get()&&dialog.isShowing&&!activity.isDestroyed&&latest.get()==null){
                                retention.text=result.fold({"Draft retained"},{"Draft not retained: "+(it.message?:"Write failed")})
                            }
                        }
                    }
                }finally{
                    draining.set(false)
                    if(latest.get()!=null&&!writer.isShutdown)drain()
                }
            }}catch(rejected:java.util.concurrent.RejectedExecutionException){draining.set(false)}
        }
        dialog.setOnDismissListener{
            closed.set(true)
            // Queue a final drain before shutdown; no future UI updates.
            if(latest.get()!=null)writer.execute{
                latest.getAndSet(null)?.let{runCatching{opened.session.retain(it)}}
            }
            writer.shutdown()
        }
        dialog.setOnShowListener{
            val save=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            var selected:Position?=null
            val pending=opened.snapshot?.let{changes(it,document)}?:linkedMapOf<Position,Field>()
            var firstRow=0;var firstCol=0
            var working=false
            var prepared=opened.prepared
            var rendering=false
            var initialized=false
            var preparedSnapshot=if(opened.prepared)opened.snapshot else null
            fun raw()=Field(valueEditor.text.toString(),if(isWorkbook)kinds[typeChoice.selectedItemPosition.coerceIn(0,kinds.lastIndex)]else null)
            fun state()=snapshot(pending,selected,raw())
            fun retain(){
                if(!initialized||rendering||working||prepared||closed.get())return
                retention.text="Retaining draft"
                latest.set(state());drain()
            }
            fun controls(){
                for(view in listOf(target,sheetChoice,typeChoice,valueEditor,jump,previous,next,left,right,review,revert))
                    view.isEnabled=!working&&!prepared
                selected?.let{p->
                    valueEditor.isEnabled=!working&&!prepared&&document.editable(p)
                    typeChoice.isEnabled=valueEditor.isEnabled
                }
                discard.isEnabled=!working
                save.isEnabled=!working
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled=!working
                dialog.setCancelable(!working)
                save.text=if(prepared)"Resume save" else "Save a copy"
            }
            fun description(point:Position)=when{
                isNote->"Note"
                isParagraph->"Paragraph ${point.row+1} / ${document.paragraphCount}"
                else->columnLabel(point.column)+(point.row+1)+
                    if(sheets.isNotEmpty())" · "+sheets[point.sheet] else ""
            }
            fun showStatus(point:Position){
                val locked=if(document.editable(point))"" else " · Protected structure, read-only"
                status.text=description(point)+locked+" · "+pending.size+" staged changes"
                review.text="Review ("+pending.size+")"
            }
            fun current(point:Position)=pending[point]?:document.field(point)
            fun stage():Boolean{
                val point=selected?:return true
                if(!document.editable(point))return true
                return runCatching{
                    val previous=document.field(point)
                    val value=valueEditor.text.toString()
                    val shown=current(point)
                    val shownKind=if(shown.kind==XlsxSession.CellKind.BLANK)XlsxSession.CellKind.TEXT else shown.kind
                    if(value==shown.text&&(!isWorkbook||kinds[typeChoice.selectedItemPosition]==shownKind))return true
                    val field=if(isWorkbook){
                        val kind=kinds[typeChoice.selectedItemPosition]
                        Field(XlsxSession.normalizeTyped(kind,value),kind)
                    }else{
                        require(value.length<=500000){"Text exceeds editing budget"}
                        Field(if(isParagraph)value.replace("\r\n","\n").replace('\r','\n') else value)
                    }
                    val same=field==previous||(previous.kind==XlsxSession.CellKind.BLANK&&field.kind==XlsxSession.CellKind.TEXT&&field.text.isEmpty())
                    if(same)pending.remove(point) else{
                        require(document.editable(point)){"This field is protected"}
                        pending[point]=field
                    }
                    true
                }.getOrElse{status.text=it.message?:"Invalid value";false}
            }
            lateinit var openPoint:(Position)->Unit
            fun renderContext(){
                if(isNote)return
                val point=selected?:return
                contextRows.removeAllViews()
                val width=(if(isParagraph)0 else 112*activity.resources.displayMetrics.density).toInt()
                val rows=document.rows(point.sheet)
                if(isParagraph){
                    for(row in firstRow until minOf(firstRow+6,rows)){
                        val p=Position(0,row,0)
                        contextRows.addView(TextView(activity).apply{
                            text=(row+1).toString()+". "+current(p).text.replace('\n',' ').take(180)+
                                if(p in pending)"  • Edited" else ""
                            maxLines=2;setPadding(6,10,6,10);isSelected=p==point
                            setOnClickListener{openPoint(p)}
                        })
                    }
                }else{
                    fun cell(line:LinearLayout,label:String,p:Position?){
                        val view=TextView(activity).apply{
                            text=label;maxLines=2;setPadding(8,10,8,10)
                            if(p!=null){isSelected=p==point;setOnClickListener{openPoint(p)}}
                        }
                        line.addView(view,LinearLayout.LayoutParams(width,-2))
                    }
                    val header=LinearLayout(activity)
                    cell(header,"Row",null)
                    for(col in firstCol until minOf(firstCol+4,if(isWorkbook)16384 else 1024))
                        cell(header,columnLabel(col),null)
                    contextRows.addView(header)
                    val maximum=if(isWorkbook)1048576 else minOf(1048576,rows+1)
                    for(row in firstRow until minOf(firstRow+5,maximum)){
                        val line=LinearLayout(activity);cell(line,(row+1).toString(),null)
                        for(col in firstCol until minOf(firstCol+4,if(isWorkbook)16384 else 1024)){
                            val p=Position(point.sheet,row,col)
                            val value=current(p)
                            cell(line,(if(p in pending)"• " else "")+value.text.ifEmpty{"—"}.take(100),p)
                        }
                        contextRows.addView(line)
                    }
                }
            }
            openPoint={point->
                if(!working&&!prepared&&stage())runCatching{
                    document.checkAddress(point);val field=current(point)
                    rendering=true
                    selected=point
                    if(sheets.isNotEmpty())sheetChoice.setSelection(point.sheet)
                    if(!isNote)target.setText(if(isParagraph)(point.row+1).toString() else columnLabel(point.column)+(point.row+1))
                    if(isWorkbook)typeChoice.setSelection(kinds.indexOf(field.kind?:XlsxSession.CellKind.TEXT)
                        .let{if(field.kind==XlsxSession.CellKind.BLANK)0 else it.coerceAtLeast(0)})
                    valueEditor.setText(field.text);valueEditor.isEnabled=document.editable(point);typeChoice.isEnabled=document.editable(point)
                    firstRow=point.row/(if(isParagraph)6 else 5)*(if(isParagraph)6 else 5)
                    firstCol=point.column/4*4
                    showStatus(point);renderContext()
                    rendering=false;retain()
                }.onFailure{rendering=false;status.text=it.message?:"Field unavailable"}
            }
            jump.setOnClickListener{runCatching{selection()}.onSuccess(openPoint).onFailure{status.text=it.message?:"Invalid address"}}
            previous.setOnClickListener{selected?.let{p->if(stage()){firstRow=(firstRow-(if(isParagraph)6 else 5)).coerceAtLeast(0);renderContext();retain()}}}
            next.setOnClickListener{selected?.let{p->if(stage()){
                val max=if(isParagraph)document.paragraphCount else if(isWorkbook)1048576 else document.rows(p.sheet)+1
                val step=if(isParagraph)6 else 5
                if(firstRow+step<max)firstRow+=step
                renderContext();retain()
            }}}
            left.setOnClickListener{if(stage()){firstCol=(firstCol-4).coerceAtLeast(0);renderContext();retain()}}
            right.setOnClickListener{if(stage()){firstCol=(firstCol+4).coerceAtMost(if(isWorkbook)16380 else 1020);renderContext();retain()}}
            revert.setOnClickListener{
                selected?.let{point->
                    pending.remove(point)
                    rendering=true
                    val value=document.field(point)
                    valueEditor.setText(value.text)
                    if(isWorkbook)typeChoice.setSelection(if(value.kind==XlsxSession.CellKind.BLANK)0 else kinds.indexOf(value.kind?:XlsxSession.CellKind.TEXT).coerceAtLeast(0))
                    showStatus(point);renderContext()
                    rendering=false;retain()
                }
            }
            review.setOnClickListener{
                if(!stage())return@setOnClickListener
                retain()
                val items=pending.toList()
                if(items.isEmpty()){status.text="No staged changes";return@setOnClickListener}
                AlertDialog.Builder(activity).setTitle("Staged changes")
                    .setItems(items.map{(point,value)->description(point)+"\n"+
                        document.field(point).text.take(100)+" → "+value.text.take(100)}.toTypedArray()){_,which->openPoint(items[which].first)}
                    .setPositiveButton("Close",null).show()
            }
            // Restore staged changes and the raw, possibly not yet valid
            // input of the exact selected field. Do not normalize on recovery.
            val recovered=opened.snapshot
            val point=recovered?.optJSONObject("selected")?.let(::position)?:Position(0,0,0)
            val wasPrepared=prepared;prepared=false
            openPoint(point)
            rendering=true
            recovered?.optJSONObject("raw")?.let{saved->
                val f=field(saved)
                valueEditor.setText(f.text)
                if(isWorkbook&&f.kind!=null)typeChoice.setSelection(kinds.indexOf(f.kind).coerceAtLeast(0))
            }
            rendering=false;prepared=wasPrepared;initialized=true
            // The initialization itself must not overwrite a prepared copy.
            retention.text=when{prepared->"Exact prepared copy retained · resume save";recovered!=null->"Recovered draft";else->"Edits will be retained on this device"}
            valueEditor.addTextChangedListener(object:TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){retain()}
                override fun afterTextChanged(s:Editable?){}
            })
            if(isWorkbook)typeChoice.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
                override fun onNothingSelected(parent:android.widget.AdapterView<*>?){}
                override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:android.view.View?,position:Int,id:Long){retain()}
            }
            discard.setOnClickListener{
                AlertDialog.Builder(activity).setTitle("Discard retained draft?")
                    .setMessage("Remove only this private draft and any prepared copy. The original and any already registered edited copies remain unchanged.")
                    .setNegativeButton("Keep draft",null).setPositiveButton("Discard"){_,_->
                        working=true;controls();latest.set(null)
                        writer.execute{
                            val result=runCatching{opened.session.discard()}
                            activity.runOnUiThread{
                                if(closed.get()||activity.isDestroyed)return@runOnUiThread
                                result.onSuccess{dialog.dismiss()}.onFailure{
                                    working=false;controls();retention.text=it.message?:"Draft not discarded"
                                }
                            }
                        }
                    }.show()
            }
            controls()
            save.setOnClickListener{
                val point=selected
                if(point==null||(!prepared&&runCatching{selection()}.getOrNull()!=point)){status.text="Open the selected field before saving";return@setOnClickListener}
                if(!prepared&&!stage())return@setOnClickListener
                if(pending.isEmpty()){status.text="No changes to save";return@setOnClickListener}
                val changes=pending.toMap()
                // Resume must use the exact retained snapshot, not a new
                // serialization of the edit or a UI-normalized value.
                val selectedSnapshot=if(prepared)checkNotNull(preparedSnapshot)else state()
                working=true;controls();latest.set(null)
                status.text="Saving and verifying ${changes.size} changes"
                writer.execute{
                    val result=runCatching{
                        opened.session.publish(selectedSnapshot,{document.edit(changes)}){artifact->
                            document.verifyEdited(artifact.file.readBytes(),changes)
                            val fileName=name.substringBeforeLast('.')+" (edited)."+document.kind
                            val context=activity.applicationContext;val registry=NexusRegistry(context)
                            val mime=FgTeraboxClient.mime(fileName)
                            val operation="office-edit:"+document.sourceHash+":"+artifact.sha
                            val item=artifact.file.inputStream().use{
                                registry.ingestForPublication(it,fileName,mime,"office-edit","reader",operation,artifact.bytes,artifact.sha)
                            }
                            check(item.sha256==artifact.sha&&registry.verifyOriginal(item)){"Edited file integrity could not be verified"}
                            if(registry.find(document.sourceHash)!=null)registry.linkDerivative(item.sha256,document.sourceHash,"derived_from",operation)
                            NexusCloudPublication.enqueueIfConnected(context,item);item
                        }
                    }
                    val hasPrepared=runCatching{opened.session.hasPrepared()}.getOrDefault(false)
                    activity.runOnUiThread{
                        if(activity.isFinishing||activity.isDestroyed||!dialog.isShowing)return@runOnUiThread
                        result.onSuccess{item->
                            dialog.dismiss();NexusFileOpen.open(activity,NexusLibraryProvider.uriForItem(activity,item),item.mime,item.displayName)
                        }.onFailure{
                            working=false;prepared=hasPrepared
                            if(hasPrepared)preparedSnapshot=selectedSnapshot
                            controls()
                            status.text=it.message?:"Edited copy could not be verified"
                            retention.text=if(hasPrepared)"Exact prepared bytes retained. Resume or discard." else "Review and retry the retained draft."
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun columnLabel(index:Int):String{
        var value=index+1;val label=StringBuilder()
        while(value>0){value--;label.append(('A'.code+value%26).toChar());value/=26}
        return label.reverse().toString()
    }

    private fun message(activity: Activity, text: String) {
        AlertDialog.Builder(activity).setMessage(text).setPositiveButton("Close", null).show()
    }
}
