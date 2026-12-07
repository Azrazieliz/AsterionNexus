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
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executor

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
            if(table!=null)require(point.row<=table.rowCount()&&point.column<=1023){"Choose an existing CSV row or its next row"}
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
            val reopened=Document(result,kind)
            check(changes.all{(point,value)->reopened.field(point)==value}){"Edited copy did not preserve all selected values and types"}
            return result
        }
    }

    private val address = Regex("([A-Z]{1,3})([1-9][0-9]{0,6})")

    @JvmStatic fun show(activity: Activity, original: Uri, mime: String?, name: String, executor: Executor, read: Callable<ByteArray>) {
        val kind = NexusOfficeDocuments.kind(mime, name)
        if (!NexusOfficeDocuments.editable(mime, name)) return
        val loading = AlertDialog.Builder(activity).setMessage("Opening original").setPositiveButton("Cancel", null).show()
        val task=java.util.concurrent.FutureTask<Unit> {
            val result = runCatching { Document(read.call(), kind) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed || !loading.isShowing) return@runOnUiThread
                loading.dismiss()
                result.onSuccess { document ->
                    if (document.canEdit) form(activity, original, name, document, executor)
                    else message(activity, "This original can be read but cannot be edited here.")
                }.onFailure { message(activity, "The original could not be opened for editing: "+(it.message?:"Read failed")) }
            }
        }
        loading.setOnDismissListener{if(!task.isDone)task.cancel(true)}
        executor.execute(task)
    }

    private fun form(activity:Activity,original:Uri,name:String,document:Document,executor:Executor){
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
        val contextRows=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}
        val browsing=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL}
        val previous=android.widget.Button(activity).apply{text="Previous"}
        val next=android.widget.Button(activity).apply{text="Next"}
        val left=android.widget.Button(activity).apply{text="Left"}
        val right=android.widget.Button(activity).apply{text="Right"}
        val jump=android.widget.Button(activity).apply{text="Open"}
        val review=android.widget.Button(activity).apply{text="Review changes"}
        val revert=android.widget.Button(activity).apply{text="Revert selected"}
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
            addView(valueEditor);addView(status)
            addView(LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;addView(review);addView(revert)})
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
            .setNegativeButton("Cancel",null).setPositiveButton("Save a copy",null).create()
        dialog.setOnShowListener{
            val save=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            var selected:Position?=null
            val pending=linkedMapOf<Position,Field>()
            var firstRow=0;var firstCol=0
            var working=false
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
                if(!working&&stage())runCatching{
                    document.checkAddress(point);val field=current(point)
                    selected=point
                    if(sheets.isNotEmpty())sheetChoice.setSelection(point.sheet)
                    if(!isNote)target.setText(if(isParagraph)(point.row+1).toString() else columnLabel(point.column)+(point.row+1))
                    if(isWorkbook)typeChoice.setSelection(kinds.indexOf(field.kind?:XlsxSession.CellKind.TEXT)
                        .let{if(field.kind==XlsxSession.CellKind.BLANK)0 else it.coerceAtLeast(0)})
                    valueEditor.setText(field.text);valueEditor.isEnabled=document.editable(point);typeChoice.isEnabled=document.editable(point)
                    firstRow=point.row/(if(isParagraph)6 else 5)*(if(isParagraph)6 else 5)
                    firstCol=point.column/4*4
                    showStatus(point);renderContext()
                }.onFailure{status.text=it.message?:"Field unavailable"}
            }
            jump.setOnClickListener{runCatching{selection()}.onSuccess(openPoint).onFailure{status.text=it.message?:"Invalid address"}}
            previous.setOnClickListener{selected?.let{p->if(stage()){firstRow=(firstRow-(if(isParagraph)6 else 5)).coerceAtLeast(0);renderContext()}}}
            next.setOnClickListener{selected?.let{p->if(stage()){
                val max=if(isParagraph)document.paragraphCount else if(isWorkbook)1048576 else document.rows(p.sheet)+1
                val step=if(isParagraph)6 else 5
                if(firstRow+step<max)firstRow+=step
                renderContext()
            }}}
            left.setOnClickListener{if(stage()){firstCol=(firstCol-4).coerceAtLeast(0);renderContext()}}
            right.setOnClickListener{if(stage()){firstCol=(firstCol+4).coerceAtMost(if(isWorkbook)16380 else 1020);renderContext()}}
            revert.setOnClickListener{
                selected?.let{point->
                    pending.remove(point)
                    val value=document.field(point)
                    valueEditor.setText(value.text)
                    if(isWorkbook)typeChoice.setSelection(if(value.kind==XlsxSession.CellKind.BLANK)0 else kinds.indexOf(value.kind?:XlsxSession.CellKind.TEXT).coerceAtLeast(0))
                    showStatus(point);renderContext()
                }
            }
            review.setOnClickListener{
                if(!stage())return@setOnClickListener
                val items=pending.toList()
                if(items.isEmpty()){status.text="No staged changes";return@setOnClickListener}
                AlertDialog.Builder(activity).setTitle("Staged changes")
                    .setItems(items.map{(point,value)->description(point)+"\n"+
                        document.field(point).text.take(100)+" → "+value.text.take(100)}.toTypedArray()){_,which->openPoint(items[which].first)}
                    .setPositiveButton("Close",null).show()
            }
            openPoint(Position(0,0,0))
            save.setOnClickListener{
                val point=selected
                if(point==null||runCatching{selection()}.getOrNull()!=point){status.text="Open the selected field before saving";return@setOnClickListener}
                if(!stage())return@setOnClickListener
                if(pending.isEmpty()){status.text="No changes to save";return@setOnClickListener}
                val changes=pending.toMap();working=true;save.isEnabled=false
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled=false
                body.isEnabled=false
                for(view in listOf(target,sheetChoice,typeChoice,valueEditor,jump,previous,next,left,right,review,revert))view.isEnabled=false
                dialog.setCancelable(false);status.text="Saving and verifying ${changes.size} changes"
                executor.execute{
                    val result=runCatching{
                        val bytes=document.edit(changes);val outputHash=hash(bytes)
                        val fileName=name.substringBeforeLast('.')+" (edited)."+document.kind
                        val context=activity.applicationContext;val registry=NexusRegistry(context)
                        val mime=FgTeraboxClient.mime(fileName)
                        val operation="office-edit:"+document.sourceHash+":"+outputHash
                        val item=ByteArrayInputStream(bytes).use{
                            registry.ingestForPublication(it,fileName,mime,"office-edit","reader",operation,bytes.size.toLong(),outputHash)
                        }
                        check(registry.verifyOriginal(item)){"Edited file integrity could not be verified"}
                        if(registry.find(document.sourceHash)!=null)registry.linkDerivative(item.sha256,document.sourceHash,"derived_from",operation)
                        NexusCloudPublication.enqueueIfConnected(context,item);item
                    }
                    activity.runOnUiThread{
                        if(activity.isFinishing||activity.isDestroyed||!dialog.isShowing)return@runOnUiThread
                        result.onSuccess{item->
                            dialog.dismiss();NexusFileOpen.open(activity,NexusLibraryProvider.uriForItem(activity,item),item.mime,item.displayName)
                        }.onFailure{
                            working=false;save.isEnabled=true;body.isEnabled=true
                            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled=true
                            for(view in listOf(target,sheetChoice,typeChoice,valueEditor,jump,previous,next,left,right,review,revert))view.isEnabled=true
                            valueEditor.isEnabled=document.editable(point);typeChoice.isEnabled=document.editable(point)
                            dialog.setCancelable(true);status.text=it.message?:"Edited copy could not be verified"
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
