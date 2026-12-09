package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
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
        val signed:Boolean,val canAssemble:Boolean,val canModify:Boolean,val canFill:Boolean)
    private data class Plan(val rows:List<NexusPdfEditPolicy.Page>,val values:Map<String,String>,val selected:Int)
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
        Original(rows.size,rows,fields(doc),doc.signatureDictionaries.isNotEmpty(),permissions.canAssembleDocument(),permissions.canModify(),permissions.canFillInForm())
    }
    private fun snapshot(plan:Plan)=JSONObject().put("pages",JSONArray(plan.rows.map{
        JSONObject().put("source",it.source).put("rotation",it.rotation).put("included",it.included)
    })).put("fields",JSONObject(plan.values)).put("selected",plan.selected)
    private fun parse(json:JSONObject,original:Original):Plan{
        val array=json.getJSONArray("pages")
        val rows=(0 until array.length()).map{i->array.getJSONObject(i).let{
            NexusPdfEditPolicy.Page(it.getInt("source"),it.getInt("rotation"),it.getBoolean("included"))
        }}
        require(NexusPdfEditPolicy.valid(rows,original.count)){"Retained PDF page plan is invalid"}
        val values=json.getJSONObject("fields").let{fields->fields.keys().asSequence().associateWith{fields.getString(it)}}
        require(values.keys.all{k->original.fields.any{it.key==k&&it.editable}}){"A retained form field is no longer editable"}
        val selected=json.getInt("selected");require(selected in 0 until original.count)
        return Plan(rows,values,selected)
    }
    private fun verify(c:Context,file:File,original:Original,plan:Plan,stop:AtomicBoolean){
        document(c,file).use{doc->
            val chosen=plan.rows.filter{it.included}
            check(doc.numberOfPages==chosen.size){"Edited PDF page count differs"}
            chosen.forEachIndexed{i,row->
                checkStop(stop)
                val expected=original.evidence[row.source].copy(rotation=row.rotation)
                check(evidence(doc.getPage(i),stop)==expected){"Edited PDF page content or geometry changed"}
            }
            val actual=fields(doc).associateBy{it.key}
            for((name,value) in plan.values)check(actual[name]?.value==value){"Edited PDF form value differs: "+name}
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
    private fun generate(c:Context,source:File,output:File,original:Original,plan:Plan,stop:AtomicBoolean){
        require(NexusPdfEditPolicy.valid(plan.rows,original.count))
        val structural=plan.rows.map{it.source}!=(0 until original.count).toList()||plan.rows.any{!it.included}
        val rotates=plan.rows.any{it.rotation!=original.evidence[it.source].rotation}
        check(!structural||original.canAssemble){"This PDF does not permit page assembly"}
        check(!rotates||original.canModify){"This PDF does not permit page modification"}
        check(plan.values.isEmpty()||original.canFill){"This PDF does not permit form filling"}
        document(c,source).use{doc->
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
            if(structural){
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
            checkStop(stop);doc.save(output);checkStop(stop)
        }
        verify(c,output,original,plan,stop)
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
    private fun preview(source:File,index:Int,stop:AtomicBoolean):Bitmap{
        checkStop(stop)
        val fd=ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer=try{PdfRenderer(fd)}catch(e:Exception){fd.close();throw e}
        renderer.use{r->r.openPage(index).use{page->
            val dims=NexusReaderPagePolicy.pdfRasterSize(page.width,page.height,720,false)
            val bitmap=Bitmap.createBitmap(dims[0],dims[1],Bitmap.Config.ARGB_8888)
            try{bitmap.eraseColor(Color.WHITE);page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);checkStop(stop);return bitmap}
            catch(e:Throwable){bitmap.recycle();throw e}
        }}
    }
    private fun form(a:Activity,source:NexusArchiveSource.Lease,original:Original,opened:NexusOfficeDraft.Opened,name:String){
        val stop=AtomicBoolean(false)
        var plan=opened.snapshot?.let{parse(it,original)}?:Plan(
            original.evidence.mapIndexed{i,p->NexusPdfEditPolicy.Page(i,p.rotation,true)},emptyMap(),0)
        var prepared=opened.prepared
        var busy=false
        var previewToken=0L
        var bitmap:Bitmap?=null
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
        val dialog=AlertDialog.Builder(a).setTitle("PDF copy · "+name).setView(root)
            .setNegativeButton("Close",null).setNeutralButton("Discard draft",null).setPositiveButton("Save copy",null).create()
        fun selected()=plan.rows.indexOfFirst{it.source==plan.selected}.coerceAtLeast(0)
        fun sync(){
            val enabled=!busy&&!prepared
            controls.forEachIndexed{i,control->control.isEnabled=enabled&&if(i==2)original.canModify else original.canAssemble}
            fields.isEnabled=enabled&&original.canFill&&original.fields.any{it.editable}
            jump.isEnabled=enabled&&original.canAssemble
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
                (if(prepared)" · Prepared copy retained; resume or discard" else "")+
                (if(original.signed)"\nEdited copies do not preserve signature validity." else "")
            sync()
            if(render){
                val row=plan.rows[selected()]
                val token=++previewToken
                image.rotation=(row.rotation-original.evidence[row.source].rotation).toFloat()
                worker.execute{
                    val result=runCatching{source.authority(stop);preview(source.file,row.source,stop)}
                    a.runOnUiThread{
                        if(!active(a)||!dialog.isShowing||token!=previewToken){result.getOrNull()?.recycle();return@runOnUiThread}
                        result.onSuccess{b->val old=bitmap;bitmap=b;image.setImageBitmap(b);old?.recycle()}
                            .onFailure{status.text=it.message?:"Preview unavailable"}
                    }
                }
            }
        }
        fun retain(next:Plan){
            if(busy||prepared)return
            check(NexusPdfEditPolicy.valid(next.rows,original.count))
            busy=true;sync()
            worker.execute{
                val result=runCatching{source.authority(stop);opened.session.retain(snapshot(next))}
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
                    chosen.rows.any{!it.included||it.rotation!=original.evidence[it.source].rotation}||chosen.values.isNotEmpty()
                if(!changed&&!prepared){status.text="No PDF edits to save";return@setOnClickListener}
                fun save(){
                    busy=true;sync();status.text="Saving and reopening the edited PDF"
                    worker.execute{
                        val result=runCatching{
                            source.verifyCurrent(stop)
                            val context=a.applicationContext
                            opened.session.publishFile(snapshot(chosen),{output->generate(context,source.file,output,original,chosen,stop)}){artifact->
                                verify(context,artifact.file,original,chosen,stop)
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
                        (if(chosen.rows.any{!it.included})"Links, bookmarks or form references to omitted pages may require review." else ""))
                    .setNegativeButton("Cancel",null).setPositiveButton("Save"){_,_->save()}.show()
                else save()
            }
        }
        dialog.show()
    }
}
