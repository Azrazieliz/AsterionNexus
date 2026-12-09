package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.view.MotionEvent
import com.tom_roush.pdfbox.rendering.PDFRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.View
import android.widget.*
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDPushButton
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Structural editing of actual PDFs. No PDF-to-image substitution,
 * external application, or overwriting of the selected source. */
internal object NexusPdfEditPolicy{
    data class Page(val source:Int,val rotation:Int,val included:Boolean)
    fun valid(rows:List<Page>,count:Int):Boolean=count>0&&rows.size==count&&
        rows.map{it.source}.toSet()==(0 until count).toSet()&&rows.all{it.rotation in listOf(0,90,180,270)}&&rows.any{it.included}
    fun rotate(value:Int,delta:Int)=Math.floorMod(value+delta,360)
    fun reorder(rows:List<Page>,index:Int,target:Int):List<Page>{
        require(index in rows.indices&&target in rows.indices)
        return rows.toMutableList().apply{val row=removeAt(index);add(target,row)}
    }
}

internal object NexusPdfEditor{
    private val worker=Executors.newSingleThreadExecutor()
    private data class PageEvidence(val sha:String,val boxes:List<List<Float>>,val rotation:Int)
    private data class Field(val key:String,val value:String,val choices:List<String>,val editable:Boolean)
    private data class Original(val count:Int,val evidence:List<PageEvidence>,val fields:List<Field>,
        val signed:Boolean,val canAssemble:Boolean,val canModify:Boolean,val canFill:Boolean,val canAnnotate:Boolean)
    private data class Plan(val rows:List<NexusPdfEditPolicy.Page>,val values:Map<String,String>,val selected:Int,
        val nativeText:List<NexusPdfNativeEdits.TextChange> = emptyList(),
        val marks:List<NexusPdfNativeEdits.Mark> = emptyList(),
        val annotationEdits:List<NexusPdfNativeEdits.AnnotationChange> = emptyList())
    private fun active(a:Activity)=!a.isDestroyed&&!a.isFinishing
    private fun checkStop(stop:AtomicBoolean){if(stop.get()||Thread.currentThread().isInterrupted)throw InterruptedIOException("PDF operation interrupted")}
    private fun message(a:Activity,text:String){if(active(a))AlertDialog.Builder(a).setTitle("PDF editor").setMessage(text).setPositiveButton("Close",null).show()}
    private fun document(c:Context,file:File):PDDocument{
        PDFBoxResourceLoader.init(c.applicationContext)
        val available=file.parentFile?.usableSpace?:c.cacheDir.usableSpace
        check(available>64L*1024*1024){"Insufficient working space for PDF editing"}
        return PDDocument.load(file,MemoryUsageSetting.setupMixed(24L*1024*1024,available-32L*1024*1024).setTempDir(c.cacheDir))
    }
    private fun rect(box:PDRectangle)=listOf(box.lowerLeftX,box.lowerLeftY,box.upperRightX,box.upperRightY)
    private fun evidence(page:PDPage,stop:AtomicBoolean):PageEvidence{
        val digest=MessageDigest.getInstance("SHA-256")
        page.contents.use{input->
            val buffer=ByteArray(128*1024)
            while(true){checkStop(stop);val n=input.read(buffer);if(n<0)break
                check(n>0){"PDF content stream stalled"};digest.update(buffer,0,n)}
        }
        val boxes=listOf(page.mediaBox,page.cropBox,page.bleedBox,page.trimBox,page.artBox).map(::rect)
        check(boxes.all{it.all{value->value.isFinite()}&&it[2]>it[0]&&it[3]>it[1]}){"Invalid PDF page geometry"}
        return PageEvidence(NexusCorpusProtocol.hex(digest.digest()),boxes,Math.floorMod(page.rotation,360))
    }
    private fun fields(doc:PDDocument):List<Field>{
        val form=doc.documentCatalog.acroForm?:return emptyList()
        return form.fieldTree.mapNotNull{field->
            val key=field.fullyQualifiedName?.takeIf{it.isNotBlank()}?:return@mapNotNull null
            val choices=when(field){
                is PDChoice->field.optionsExportValues.ifEmpty{field.options}
                is PDButton->(field.onValues+setOf("Off")).sorted()
                else->emptyList()
            }
            val supported=when(field){
                is PDTextField->!field.isPassword
                is PDChoice->!field.isMultiSelect
                is PDButton->field !is PDPushButton
                else->false
            }
            val value=if(field is PDChoice&&!field.isMultiSelect)field.value.singleOrNull().orEmpty() else field.valueAsString.orEmpty()
            Field(key,value,choices,supported&&!field.isReadOnly)
        }.also{require(it.map{f->f.key}.distinct().size==it.size){"Ambiguous PDF form field names"}}
    }
    private fun inspect(c:Context,file:File,stop:AtomicBoolean):Original=document(c,file).use{doc->
        check(doc.numberOfPages>0){"PDF contains no pages"}
        val permissions=doc.currentAccessPermission
        val rows=(0 until doc.numberOfPages).map{checkStop(stop);evidence(doc.getPage(it),stop)}
        Original(rows.size,rows,fields(doc),doc.signatureDictionaries.isNotEmpty(),permissions.canAssembleDocument(),
            permissions.canModify(),permissions.canFillInForm(),permissions.canModifyAnnotations())
    }
    private fun snapshot(plan:Plan)=JSONObject().put("pages",JSONArray(plan.rows.map{
        JSONObject().put("source",it.source).put("rotation",it.rotation).put("included",it.included)
    })).put("fields",JSONObject(plan.values)).put("selected",plan.selected).also{j->
        // Keep byte-compatible semantic snapshots for prepared legacy drafts
        // which contain only the original structural/form fields.
        if(plan.nativeText.isNotEmpty())j.put("nativeText",JSONArray(plan.nativeText.map{it.json()}))
        if(plan.marks.isNotEmpty())j.put("marks",JSONArray(plan.marks.map{it.json()}))
        if(plan.annotationEdits.isNotEmpty())j.put("annotationEdits",JSONArray(plan.annotationEdits.map{it.json()}))
    }
    private fun <T> array(json:JSONObject,key:String,decode:(JSONObject)->T):List<T>{
        val a=json.optJSONArray(key)?:return emptyList()
        return (0 until a.length()).map{decode(a.getJSONObject(it))}
    }
    private fun parse(json:JSONObject,original:Original):Plan{
        val array=json.getJSONArray("pages")
        val rows=(0 until array.length()).map{i->array.getJSONObject(i).let{
            NexusPdfEditPolicy.Page(it.getInt("source"),it.getInt("rotation"),it.getBoolean("included"))
        }}
        require(NexusPdfEditPolicy.valid(rows,original.count)){"Retained PDF page plan is invalid"}
        val values=json.getJSONObject("fields").let{fields->fields.keys().asSequence().associateWith{fields.getString(it)}}
        require(values.keys.all{k->original.fields.any{it.key==k&&it.editable}}){"A retained form field is no longer editable"}
        val selected=json.getInt("selected");require(selected in 0 until original.count)
        val text=array(json,"nativeText",NexusPdfNativeEdits.TextChange.Companion::parse)
        val marks=array(json,"marks",NexusPdfNativeEdits.Mark.Companion::parse)
        val annotations=array(json,"annotationEdits",NexusPdfNativeEdits.AnnotationChange.Companion::parse)
        NexusPdfNativeEdits.validate(original.count,text,marks,annotations)
        require(text.isEmpty()||original.canModify)
        require(marks.isEmpty()&&annotations.isEmpty()||original.canAnnotate)
        return Plan(rows,values,selected,text,marks,annotations)
    }
    private data class EditedEvidence(val page:PageEvidence,val annotations:List<String>)
    private data class OutputEvidence(val pages:List<EditedEvidence>,val fields:Map<String,String>,val references:List<String>)
    private fun verify(c:Context,file:File,source:File,original:Original,plan:Plan,stop:AtomicBoolean){
        // Recreate the requested native state from the exact selected source,
        // not from the candidate itself. Prepared-copy recovery uses the
        // same independent structural and edit verification.
        val structural=plan.rows.map{it.source}!=(0 until original.count).toList()||plan.rows.any{!it.included}
        val expected=document(c,source).use{doc->
            transform(doc,original,plan,stop)
            OutputEvidence((0 until doc.numberOfPages).map{i->
                val page=doc.getPage(i);EditedEvidence(evidence(page,stop),NexusPdfNativeEdits.annotationEvidence(page))
            },fields(doc).associate{it.key to it.value},if(structural)NexusPdfReferences.evidence(doc,stop) else emptyList())
        }
        document(c,file).use{doc->
            check(doc.numberOfPages==expected.pages.size){"Edited PDF page count differs"}
            for(i in expected.pages.indices){
                checkStop(stop);val page=doc.getPage(i)
                check(evidence(page,stop)==expected.pages[i].page){"Edited PDF page content or geometry changed"}
                check(NexusPdfNativeEdits.annotationEvidence(page)==expected.pages[i].annotations){"Edited PDF annotations differ"}
            }
            check(fields(doc).associate{it.key to it.value}==expected.fields){"Edited PDF form state differs"}
            if(structural)check(NexusPdfReferences.evidence(doc,stop)==expected.references){"Edited PDF navigation or form references differ"}
        }
        // Independent platform parser must reopen the actual structural output.
        val descriptor=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer=try{PdfRenderer(descriptor)}catch(e:Exception){descriptor.close();throw e}
        renderer.use{
            val chosen=plan.rows.filter{row->row.included}
            check(it.pageCount==chosen.size){"Platform PDF reader cannot reopen all output pages"}
            for(i in chosen.indices){checkStop(stop);it.openPage(i).use{page->check(page.width>0&&page.height>0)}}
        }
    }
    private fun transform(doc:PDDocument,original:Original,plan:Plan,stop:AtomicBoolean){
        require(NexusPdfEditPolicy.valid(plan.rows,original.count))
        val structural=plan.rows.map{it.source}!=(0 until original.count).toList()||plan.rows.any{!it.included}
        val rotates=plan.rows.any{it.rotation!=original.evidence[it.source].rotation}
        check(!structural||original.canAssemble){"This PDF does not permit page assembly"}
        check(!rotates||original.canModify){"This PDF does not permit page modification"}
        check(plan.values.isEmpty()||original.canFill){"This PDF does not permit form filling"}
        check(plan.nativeText.isEmpty()||original.canModify){"This PDF does not permit content editing"}
        check(plan.marks.isEmpty()&&plan.annotationEdits.isEmpty()||original.canAnnotate){"This PDF does not permit annotation editing"}
        NexusPdfNativeEdits.validate(original.count,plan.nativeText,plan.marks,plan.annotationEdits)
            check(doc.numberOfPages==original.count)
            val pages=(0 until doc.numberOfPages).map{doc.getPage(it)}
            pages.forEachIndexed{i,page->check(evidence(page,stop)==original.evidence[i]){"Selected PDF revision changed"}}
            val form=doc.documentCatalog.acroForm
            for((name,value) in plan.values){
                checkStop(stop)
                val field=form?.getField(name)?:error("PDF form field unavailable")
                val expected=original.fields.single{it.key==name}
                check(expected.editable&&!field.isReadOnly)
                require(expected.choices.isEmpty()||value in expected.choices){"Select a declared PDF form value"}
                field.setValue(value)
            }
            plan.rows.filter{it.included}.forEach{row->
                checkStop(stop);val page=pages[row.source]
                NexusPdfNativeEdits.applyText(doc,page,plan.nativeText.filter{it.page==row.source},stop)
                NexusPdfNativeEdits.applyAnnotations(doc,page,plan.annotationEdits.filter{it.page==row.source},
                    plan.marks.filter{it.page==row.source},stop)
            }
            if(structural){
                NexusPdfReferences.reconcile(doc,pages,plan.rows.filter{it.included}.map{it.source}.toSet(),stop)
                // Moving the same COS page objects within the same document
                // preserves resource references, vector streams, retained
                // annotations and links to pages that are still present.
                pages.forEach{page->
                    checkStop(stop)
                    val resources=page.resources
                    if(resources!=null)page.resources=resources
                    page.mediaBox=PDRectangle(page.mediaBox.cosArray)
                    page.cropBox=PDRectangle(page.cropBox.cosArray)
                    page.bleedBox=PDRectangle(page.bleedBox.cosArray)
                    page.trimBox=PDRectangle(page.trimBox.cosArray)
                    page.artBox=PDRectangle(page.artBox.cosArray)
                    page.rotation=page.rotation
                }
                pages.forEach{doc.removePage(it)}
                plan.rows.filter{it.included}.forEach{row->checkStop(stop);doc.addPage(pages[row.source])}
            }
            plan.rows.filter{it.included}.forEach{row->checkStop(stop);pages[row.source].rotation=row.rotation}
        checkStop(stop)
    }
    private fun generate(c:Context,source:File,output:File,original:Original,plan:Plan,stop:AtomicBoolean){
        document(c,source).use{doc->transform(doc,original,plan,stop);doc.save(output);checkStop(stop)}
        verify(c,output,source,original,plan,stop)
    }
    @JvmStatic fun show(a:Activity,uri:Uri,name:String){
        val stop=AtomicBoolean(false)
        val loading=AlertDialog.Builder(a).setTitle("Open exact PDF").setMessage("Verifying original document")
            .setCancelable(false).setNegativeButton("Cancel"){_,_->stop.set(true)}.show()
        worker.execute{
            var lease:NexusArchiveSource.Lease?=null
            val result=runCatching{
                val source=NexusArchiveSource.open(a.applicationContext,uri,name,"application/pdf",stop)
                lease=source
                source.verifyCurrent(stop)
                val original=inspect(a.applicationContext,source.file,stop)
                val opened=NexusOfficeDraft.open(File(a.noBackupFilesDir,"nexus-office-drafts"),
                    source.selection.binding,source.selection.sha,"pdf")
                opened.snapshot?.let{parse(it,original)}
                Triple(source,original,opened)
            }
            a.runOnUiThread{
                if(!active(a)||stop.get()){lease?.close();return@runOnUiThread}
                loading.dismiss()
                result.onSuccess{(source,original,opened)->form(a,source,original,opened,name)}
                    .onFailure{lease?.close();message(a,it.message?:"PDF could not be opened")}
            }
        }
    }
    private fun preview(c:Context,source:File,original:Original,plan:Plan,row:NexusPdfEditPolicy.Page,stop:AtomicBoolean):Bitmap{
        checkStop(stop)
        return document(c,source).use{doc->
            val page=doc.getPage(row.source)
            check(evidence(page,stop)==original.evidence[row.source]){"Selected PDF revision changed"}
            val form=doc.documentCatalog.acroForm
            for((key,value) in plan.values){checkStop(stop);form?.getField(key)?.setValue(value)}
            NexusPdfNativeEdits.applyText(doc,page,plan.nativeText.filter{it.page==row.source},stop)
            NexusPdfNativeEdits.applyAnnotations(doc,page,plan.annotationEdits.filter{it.page==row.source},
                plan.marks.filter{it.page==row.source},stop)
            page.rotation=row.rotation
            val crop=page.cropBox
            val rotated=row.rotation==90||row.rotation==270
            val w=if(rotated)crop.height else crop.width;val h=if(rotated)crop.width else crop.height
            val dimensions=NexusReaderPagePolicy.pdfRasterSize(w.toInt().coerceAtLeast(1),h.toInt().coerceAtLeast(1),720,false)
            val scale=minOf(dimensions[0]/w,dimensions[1]/h)
            check(scale.isFinite()&&scale>0f)
            val image=PDFRenderer(doc).renderImage(row.source,scale)
            try{checkStop(stop);image}catch(e:Throwable){image.recycle();throw e}
        }
    }
    private fun form(a:Activity,source:NexusArchiveSource.Lease,original:Original,opened:NexusOfficeDraft.Opened,name:String){
        val stop=AtomicBoolean(false)
        var plan=opened.snapshot?.let{parse(it,original)}?:Plan(
            original.evidence.mapIndexed{i,p->NexusPdfEditPolicy.Page(i,p.rotation,true)},emptyMap(),0)
        var prepared=opened.prepared
        var busy=false
        var previewToken=0L
        var bitmap:Bitmap?=null
        var displayedPage=-1
        var displayedRotation=-1
        var markMode:String?=null
        var dragStart:Pair<Float,Float>?=null
        val root=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;val p=(12*resources.displayMetrics.density).toInt();setPadding(p,p,p,p)}
        val status=TextView(a);root.addView(status)
        val image=ImageView(a).apply{adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="Selected original PDF page"}
        root.addView(image,LinearLayout.LayoutParams(-1,(190*a.resources.displayMetrics.density).toInt()))
        val list=ListView(a).apply{choiceMode=ListView.CHOICE_MODE_SINGLE}
        root.addView(list,LinearLayout.LayoutParams(-1,(180*a.resources.displayMetrics.density).toInt()))
        val actions=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
        root.addView(actions)
        val controls=ArrayList<Button>()
        fun button(label:String,action:()->Unit):Button=Button(a).apply{text=label;isAllCaps=false;setOnClickListener{action()};actions.addView(this,LinearLayout.LayoutParams(0,-2,1f));controls.add(this)}
        val second=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL};root.addView(second)
        val fields=Button(a).apply{text="Form fields";isAllCaps=false};second.addView(fields,LinearLayout.LayoutParams(0,-2,1f))
        val jump=Button(a).apply{text="Move to…";isAllCaps=false};second.addView(jump,LinearLayout.LayoutParams(0,-2,1f))
        val native=Button(a).apply{text="Page edits";isAllCaps=false};second.addView(native,LinearLayout.LayoutParams(0,-2,1f))
        val dialog=AlertDialog.Builder(a).setTitle("PDF copy · "+name).setView(root)
            .setNegativeButton("Close",null).setNeutralButton("Discard draft",null).setPositiveButton("Save copy",null).create()
        fun selected()=plan.rows.indexOfFirst{it.source==plan.selected}.coerceAtLeast(0)
        fun sync(){
            val enabled=!busy&&!prepared
            controls.forEachIndexed{i,control->control.isEnabled=enabled&&if(i==2)original.canModify else original.canAssemble}
            fields.isEnabled=enabled&&original.canFill&&original.fields.any{it.editable}
            jump.isEnabled=enabled&&original.canAssemble
            native.isEnabled=enabled&&(original.canModify||original.canAnnotate)
            list.isEnabled=enabled
            if(dialog.isShowing){
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=!busy
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled=!busy
            }
        }
        fun refresh(render:Boolean=true){
            list.adapter=ArrayAdapter(a,android.R.layout.simple_list_item_single_choice,plan.rows.mapIndexed{i,row->
                (i+1).toString()+". Original page "+(row.source+1)+(if(row.rotation!=0)" · "+row.rotation+"°" else "")+
                    if(!row.included)" · Excluded" else ""
            })
            list.setItemChecked(selected(),true);list.setSelection(selected())
            status.text=plan.rows.count{it.included}.toString()+" / "+original.count+" pages retained"+
                " · "+(plan.nativeText.size+plan.marks.size+plan.annotationEdits.size)+" page edits"+
                (if(prepared)" · Prepared copy retained; resume or discard" else "")+
                (if(original.signed)"\nEdited copies do not preserve signature validity." else "")
            sync()
            if(render){
                val row=plan.rows[selected()];val requested=plan
                val token=++previewToken
                displayedPage=-1;markMode=null;dragStart=null
                image.rotation=0f
                worker.execute{
                    val result=runCatching{source.authority(stop);preview(a.applicationContext,source.file,original,requested,row,stop)}
                    a.runOnUiThread{
                        if(!active(a)||!dialog.isShowing||token!=previewToken){result.getOrNull()?.recycle();return@runOnUiThread}
                        result.onSuccess{b->
                            val old=bitmap;bitmap=b;image.setImageBitmap(b);old?.recycle()
                            displayedPage=row.source;displayedRotation=row.rotation
                        }.onFailure{status.text=it.message?:"Preview unavailable"}
                    }
                }
            }
        }
        fun retain(next:Plan){
            if(busy||prepared)return
            check(NexusPdfEditPolicy.valid(next.rows,original.count))
            NexusPdfNativeEdits.validate(original.count,next.nativeText,next.marks,next.annotationEdits)
            val changedNative=next.nativeText!=plan.nativeText||next.marks!=plan.marks||next.annotationEdits!=plan.annotationEdits
            busy=true;sync()
            worker.execute{
                val result=runCatching{
                    source.authority(stop)
                    if(changedNative)document(a.applicationContext,source.file).use{doc->
                        val affected=(next.nativeText.map{it.page}+next.marks.map{it.page}+next.annotationEdits.map{it.page}).distinct()
                        for(index in affected){
                            checkStop(stop);val page=doc.getPage(index)
                            check(evidence(page,stop)==original.evidence[index]){"Selected PDF revision changed"}
                            NexusPdfNativeEdits.applyText(doc,page,next.nativeText.filter{it.page==index},stop)
                            NexusPdfNativeEdits.applyAnnotations(doc,page,next.annotationEdits.filter{it.page==index},next.marks.filter{it.page==index},stop)
                        }
                    }
                    opened.session.retain(snapshot(next))
                }
                a.runOnUiThread{
                    if(!active(a)||!dialog.isShowing)return@runOnUiThread
                    busy=false
                    result.onSuccess{plan=next;refresh()}.onFailure{sync();status.text=it.message?:"Draft not retained"}
                }
            }
        }
        val up=button("Up"){val i=selected();if(i>0&&original.canAssemble)retain(plan.copy(rows=NexusPdfEditPolicy.reorder(plan.rows,i,i-1)))}
        val down=button("Down"){val i=selected();if(i<plan.rows.lastIndex&&original.canAssemble)retain(plan.copy(rows=NexusPdfEditPolicy.reorder(plan.rows,i,i+1)))}
        val rotate=button("Rotate"){if(original.canModify)retain(plan.copy(rows=plan.rows.map{if(it.source==plan.selected)it.copy(rotation=NexusPdfEditPolicy.rotate(it.rotation,90))else it}))}
        val exclude=button("Include / omit"){
            if(original.canAssemble){
                val next=plan.rows.map{if(it.source==plan.selected)it.copy(included=!it.included)else it}
                if(next.any{it.included})retain(plan.copy(rows=next))else status.text="Keep at least one page"
            }
        }
        list.setOnItemClickListener{_,_,index,_->retain(plan.copy(selected=plan.rows[index].source))}
        jump.setOnClickListener{
            val input=EditText(a).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText((selected()+1).toString())}
            AlertDialog.Builder(a).setTitle("Move selected page to position").setView(input).setNegativeButton("Cancel",null)
                .setPositiveButton("Move"){_,_->val target=input.text.toString().toIntOrNull()?.minus(1);if(target!=null&&target in plan.rows.indices)retain(plan.copy(rows=NexusPdfEditPolicy.reorder(plan.rows,selected(),target)))}.show()
        }
        fields.setOnClickListener{
            val available=original.fields.filter{it.editable}
            AlertDialog.Builder(a).setTitle("PDF form fields").setItems(available.map{it.key+" · "+(plan.values[it.key]?:it.value)}.toTypedArray()){_,which->
                val field=available[which]
                fun update(value:String)=retain(plan.copy(values=plan.values+(field.key to value)))
                if(field.choices.isNotEmpty())AlertDialog.Builder(a).setTitle(field.key).setItems(field.choices.toTypedArray()){_,i->update(field.choices[i])}.setNegativeButton("Cancel",null).show()
                else{
                    val input=EditText(a).apply{setText(plan.values[field.key]?:field.value)}
                    AlertDialog.Builder(a).setTitle(field.key).setView(input).setPositiveButton("Apply"){_,_->update(input.text.toString())}.setNegativeButton("Cancel",null).show()
                }
            }.setNegativeButton("Close",null).show()
        }
        fun showTextEdits(){
            val page=plan.selected
            busy=true;sync()
            worker.execute{
                val result=runCatching{source.authority(stop);document(a.applicationContext,source.file).use{doc->
                    NexusPdfNativeEdits.textRuns(doc.getPage(page),stop)
                }}
                a.runOnUiThread{
                    if(!active(a)||!dialog.isShowing)return@runOnUiThread
                    busy=false;sync()
                    result.onSuccess{runs->
                        val editable=runs.filter{it.editable}
                        if(editable.isEmpty()){
                            message(a,"This page has no directly editable mapped text-showing runs. Raster and nested-form content require their corresponding native editing mechanisms.")
                        }else{
                            AlertDialog.Builder(a).setTitle("Native page text"+(if(editable.size!=runs.size)" · "+(runs.size-editable.size)+" unmapped runs" else ""))
                                .setItems(editable.map{run->
                                    val current=plan.nativeText.firstOrNull{it.page==page&&it.ordinal==run.ordinal}?.replacement?:run.text
                                    (run.ordinal+1).toString()+". "+current.replace('\n',' ').take(180)+" · "+run.font
                                }.toTypedArray()){_,which->
                                    val run=editable[which]
                                    val current=plan.nativeText.firstOrNull{it.page==page&&it.ordinal==run.ordinal}?.replacement?:run.text
                                    val input=EditText(a).apply{setText(current)}
                                    fun update(value:String){
                                        val other=plan.nativeText.filterNot{it.page==page&&it.ordinal==run.ordinal}
                                        val next=if(value==run.text)other else other+NexusPdfNativeEdits.TextChange(page,run.ordinal,run.fingerprint,value)
                                        retain(plan.copy(nativeText=next))
                                    }
                                    AlertDialog.Builder(a).setTitle("Edit native text · "+run.font).setView(input)
                                        .setNegativeButton("Cancel",null).setNeutralButton("Restore original"){_,_->update(run.text)}
                                        .setPositiveButton("Apply"){_,_->update(input.text.toString())}.show()
                                }.setNegativeButton("Close",null).show()
                        }
                    }.onFailure{message(a,it.message?:"Native page text unavailable")}
                }
            }
        }
        fun showOriginalAnnotations(){
            val page=plan.selected;busy=true;sync()
            worker.execute{
                val result=runCatching{source.authority(stop);document(a.applicationContext,source.file).use{
                    NexusPdfNativeEdits.annotations(it.getPage(page))
                }}
                a.runOnUiThread{
                    if(!active(a)||!dialog.isShowing)return@runOnUiThread
                    busy=false;sync()
                    result.onSuccess{rows->
                        if(rows.isEmpty()){message(a,"No original annotations on this page");return@onSuccess}
                        AlertDialog.Builder(a).setTitle("Original annotations")
                            .setItems(rows.map{row->
                                val changed=plan.annotationEdits.firstOrNull{it.page==page&&it.ordinal==row.ordinal}
                                row.type+" · "+(if(changed?.remove==true)"Removed in draft" else (changed?.contents?:row.contents).take(120))
                            }.toTypedArray()){_,i->
                                val row=rows[i]
                                val changed=plan.annotationEdits.firstOrNull{it.page==page&&it.ordinal==row.ordinal}
                                val options=buildList{
                                    if(row.canEdit)add("Edit contents")
                                    if(row.canRemove)add("Remove annotation")
                                    if(changed!=null)add("Restore original")
                                }
                                if(options.isEmpty()){message(a,"This annotation is a locked object, navigation link or form widget. Its own native controls govern changes.");return@setItems}
                                AlertDialog.Builder(a).setTitle(row.type).setItems(options.toTypedArray()){_,which->
                                    val other=plan.annotationEdits.filterNot{it.page==page&&it.ordinal==row.ordinal}
                                    when(options[which]){
                                        "Restore original"->retain(plan.copy(annotationEdits=other))
                                        "Remove annotation"->AlertDialog.Builder(a).setTitle("Remove this annotation from the edited copy?")
                                            .setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->
                                                retain(plan.copy(annotationEdits=other+NexusPdfNativeEdits.AnnotationChange(page,row.ordinal,row.fingerprint,true,"")))
                                            }.show()
                                        else->{
                                            val input=EditText(a).apply{setText(changed?.contents?:row.contents)}
                                            AlertDialog.Builder(a).setTitle("Annotation contents").setView(input).setNegativeButton("Cancel",null)
                                                .setPositiveButton("Apply"){_,_->
                                                    val text=input.text.toString()
                                                    retain(plan.copy(annotationEdits=if(text==row.contents)other else other+NexusPdfNativeEdits.AnnotationChange(page,row.ordinal,row.fingerprint,false,text)))
                                                }.show()
                                        }
                                    }
                                }.setNegativeButton("Close",null).show()
                            }.setNegativeButton("Close",null).show()
                    }.onFailure{message(a,it.message?:"Annotations unavailable")}
                }
            }
        }
        fun showDraftMarks(){
            val rows=plan.marks.filter{it.page==plan.selected}
            if(rows.isEmpty()){message(a,"No added annotations on this page");return}
            AlertDialog.Builder(a).setTitle("Added annotations").setItems(rows.map{it.kind+" · "+it.text.take(120)}.toTypedArray()){_,i->
                val mark=rows[i];val input=EditText(a).apply{setText(mark.text)}
                AlertDialog.Builder(a).setTitle(mark.kind).setView(input).setNegativeButton("Cancel",null)
                    .setNeutralButton("Remove"){_,_->retain(plan.copy(marks=plan.marks.filterNot{it.id==mark.id}))}
                    .setPositiveButton("Apply"){_,_->retain(plan.copy(marks=plan.marks.map{if(it.id==mark.id)it.copy(text=input.text.toString())else it}))}.show()
            }.setNegativeButton("Close",null).show()
        }
        native.setOnClickListener{
            val options=buildList{
                if(original.canModify)add("Edit native text")
                if(original.canAnnotate){add("Add annotation");add("Edit original annotations");add("Added annotations")}
            }
            AlertDialog.Builder(a).setTitle("Page edits").setItems(options.toTypedArray()){_,i->
                when(options[i]){
                    "Edit native text"->showTextEdits()
                    "Edit original annotations"->showOriginalAnnotations()
                    "Added annotations"->showDraftMarks()
                    else->{
                        if(displayedPage!=plan.selected){status.text="Selected page preview is not ready";return@setItems}
                        AlertDialog.Builder(a).setTitle("Choose annotation").setItems(NexusPdfNativeEdits.markKinds.toTypedArray()){_,which->
                            markMode=NexusPdfNativeEdits.markKinds[which];dragStart=null
                            status.text=if(markMode=="Note")"Tap the page to place a note" else "Drag over the page to place "+markMode
                        }.setNegativeButton("Cancel",null).show()
                    }
                }
            }.setNegativeButton("Close",null).show()
        }
        fun point(event:MotionEvent):Pair<Float,Float>?{
            val b=bitmap?:return null
            val inverse=Matrix()
            if(!image.imageMatrix.invert(inverse))return null
            val xy=floatArrayOf(event.x-image.paddingLeft,event.y-image.paddingTop);inverse.mapPoints(xy)
            val x=xy[0]/b.width;val y=xy[1]/b.height
            if(!x.isFinite()||!y.isFinite()||x !in 0f..1f||y !in 0f..1f)return null
            return NexusPdfNativeEdits.unrotate(x,y,displayedRotation)
        }
        image.setOnTouchListener{_,event->
            val kind=markMode
            if(kind==null||busy||prepared||displayedPage!=plan.selected)return@setOnTouchListener false
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->{dragStart=point(event);dragStart!=null}
                MotionEvent.ACTION_MOVE->dragStart!=null
                MotionEvent.ACTION_CANCEL->{dragStart=null;markMode=null;true}
                MotionEvent.ACTION_UP->{
                    val first=dragStart;val last=point(event);dragStart=null;markMode=null
                    if(first!=null&&last!=null){
                        val rect=NexusPdfNativeEdits.rectangle(first,last,kind=="Note")
                        if(rect.valid()){
                            val page=plan.selected
                            val input=EditText(a).apply{hint="Annotation contents"}
                            AlertDialog.Builder(a).setTitle(kind).setView(input).setNegativeButton("Cancel",null)
                                .setPositiveButton("Add"){_,_->
                                    val mark=NexusPdfNativeEdits.Mark(java.util.UUID.randomUUID().toString(),page,kind,rect,input.text.toString())
                                    retain(plan.copy(marks=plan.marks+mark))
                                }.show()
                        }else status.text="Choose a nonempty page region"
                    }else status.text="Choose a point within the displayed page"
                    true
                }
                else->true
            }
        }
        dialog.setOnDismissListener{
            stop.set(true);previewToken++;image.setImageDrawable(null);bitmap?.recycle();bitmap=null
            worker.execute{source.close()}
        }
        dialog.setOnShowListener{
            refresh()
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener{
                AlertDialog.Builder(a).setTitle("Discard retained PDF edits?").setNegativeButton("Cancel",null).setPositiveButton("Discard"){_,_->
                    busy=true;sync()
                    worker.execute{
                        val result=runCatching{opened.session.discard()}
                        a.runOnUiThread{if(active(a)&&dialog.isShowing)result.onSuccess{dialog.dismiss()}.onFailure{busy=false;sync();status.text=it.message?:"Draft not discarded"}}
                    }
                }.show()
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                if(busy)return@setOnClickListener
                val chosen=plan
                val changed=chosen.rows.map{it.source}!=(0 until original.count).toList()||
                    chosen.rows.any{!it.included||it.rotation!=original.evidence[it.source].rotation}||chosen.values.isNotEmpty()||
                    chosen.nativeText.isNotEmpty()||chosen.marks.isNotEmpty()||chosen.annotationEdits.isNotEmpty()
                if(!changed&&!prepared){status.text="No PDF edits to save";return@setOnClickListener}
                fun save(){
                    busy=true;sync();status.text="Saving and reopening the edited PDF"
                    worker.execute{
                        val result=runCatching{
                            source.verifyCurrent(stop)
                            val context=a.applicationContext
                            opened.session.publishFile(snapshot(chosen),{output->generate(context,source.file,output,original,chosen,stop)}){artifact->
                                verify(context,artifact.file,source.file,original,chosen,stop)
                                source.verifyCurrent(stop)
                                val registry=NexusRegistry(context)
                                val filename=name.substringBeforeLast('.')+" (edited).pdf"
                                val identity="pdf-edit:"+source.selection.sha+":"+artifact.sha
                                val item=artifact.file.inputStream().use{registry.ingestForPublication(it,filename,"application/pdf","pdf-edit","reader",identity,artifact.bytes,artifact.sha)}
                                check(item.sha256==artifact.sha&&registry.verifyOriginal(item)){"Edited PDF registration did not verify"}
                                if(registry.find(source.selection.sha)!=null)registry.linkDerivative(item.sha256,source.selection.sha,"derived_from",identity)
                                NexusCloudPublication.enqueueIfConnected(context,item);item
                            }
                        }
                        val pending=runCatching{opened.session.hasPrepared()}.getOrDefault(false)
                        a.runOnUiThread{
                            if(!active(a)||!dialog.isShowing)return@runOnUiThread
                            result.onSuccess{item->dialog.dismiss();NexusFileOpen.open(a,NexusLibraryProvider.uriForItem(a,item),item.mime,item.displayName)}
                                .onFailure{busy=false;prepared=pending;sync();status.text=it.message?:"Edited PDF not saved"}
                        }
                    }
                }
                if(original.signed||chosen.rows.any{!it.included})AlertDialog.Builder(a).setTitle("Save independent PDF copy?")
                    .setMessage("The original remains unchanged. "+(if(original.signed)"Existing signatures will not certify the edited copy. " else "")+
                        (if(chosen.rows.any{!it.included})"Local navigation and form widgets targeting omitted pages will be removed; surviving references remain bound to their source pages. Review the edited copy." else ""))
                    .setNegativeButton("Cancel",null).setPositiveButton("Save"){_,_->save()}.show()
                else save()
            }
        }
        dialog.show()
    }
}
