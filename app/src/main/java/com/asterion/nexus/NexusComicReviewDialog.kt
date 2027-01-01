package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.graphics.Typeface
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import kotlin.math.*

/** Review the actual original and independent translated page in reader
 * context. Retained region decisions are immutable-artifact-bound. */
internal object NexusComicReviewDialog{
    @JvmStatic fun supports(mime:String?)=mime!=null&&NexusComicEdition.supports(mime)
    private class NoEdition(message:String):IOException(message)
    /** Source-side review is possible only for an issued, exact edition.
     * Earlier digest-only drafts can still be selected directly for review. */
    internal fun issuedDraft(registry:NexusRegistry,queue:NexusTranslationQueue,
                             source:NexusRegistry.Item):NexusRegistry.Item {
        val state=queue.cursorState(source.sha256)
        if(state==null || state.state!="draft_verified" || state.model==null || state.output==null)
            throw NoEdition("No completed English draft for this comic. Open Translation to start or check its progress.")
        val pair=queue.issued(source.sha256,state.model,state.output)
        if(pair==null || pair.source!=source.locationId || pair.source!=state.location)
            throw NoEdition("This draft belongs to another or an earlier Library copy. Open its saved edition to review it.")
        val draft=registry.findLocation(pair.draft,state.output)
        check(draft!=null && supports(draft.mime) &&
            registry.translationSourceMatches(draft.sha256,source.sha256,state.model)){
            "The linked lettering or its original is unavailable."
        }
        return draft
    }
    private data class Page(val source:String,val draft:String,val revision:String,val index:Int,
        val width:Int,val height:Int,val entries:List<NexusComicReviewPolicy.Entry>,val original:Bitmap,val translated:Bitmap,
        val decisions:Map<String,String>,val originalLocation:Long,val draftLocation:Long,val proof:String,
        val language:String,val order:List<String>,val orderStatus:String,
        val scope:NexusComicAcceptance.Scope?,val status:NexusComicAcceptance.Status?,
        val fromOriginal:Boolean,val issued:Boolean){
        val dialogue=entries.filter{it.dialogueKey!=null}.groupBy{checkNotNull(it.dialogueKey)}
    }
    private fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun read(zip:ZipFile,name:String,limit:Int,stop:AtomicBoolean):ByteArray{
        val entry=zip.getEntry(name)?:throw IOException("Review evidence unavailable")
        require(entry.size in 1..limit.toLong())
        return zip.getInputStream(entry).use{input->
            val result=ByteArrayOutputStream();val buffer=ByteArray(65536)
            while(true){
                if(stop.get()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Review closed")
                val n=input.read(buffer);if(n<0)break;if(n==0||n>limit-result.size())throw IOException("Review evidence extent changed")
                result.write(buffer,0,n)
            }
            require(result.size().toLong()==entry.size)
            result.toByteArray()
        }
    }
    private fun load(context:Context,selected:Uri,page:Int,expectedSource:Long?,files:NexusComicReviewFiles,
                     stop:AtomicBoolean):Page{
        val registry=NexusRegistry(context)
        check(!NexusLibraryProvider.retainedPin(context,selected)){"Open the registered original before comparing editions."}
        val opened=NexusTranslationCopies.selected(context,selected)
        check(supports(opened.mime))
        val queue=NexusTranslationQueue(context)
        val fromOriginal=!registry.hasTranslationSource(opened.sha256)
        val item=when{
            opened.sourceKind==NexusComicRelease.KIND->NexusComicRelease.requireCurrent(context,registry,opened)
            fromOriginal->issuedDraft(registry,queue,opened)
            else->opened
        }
        check(item.sourceKind!=NexusComicRelease.KIND){"This independently verified clean reading edition has no private lettering draft."}
        val ranged=NexusComicPageIndex.read(context,item,page){stop.get()}
        return try{
            compare(context,opened,item,fromOriginal,expectedSource,page,ranged,files,stop)
        }catch(e:Throwable){
            ranged?.preview?.recycle()
            throw e
        }
    }
    private fun compare(context:Context,opened:NexusRegistry.Item,item:NexusRegistry.Item,fromOriginal:Boolean,
                        expectedSource:Long?,page:Int,ranged:NexusComicPageIndex.Selection?,
                        files:NexusComicReviewFiles,stop:AtomicBoolean):Page{
        val queue=NexusTranslationQueue(context)
        val registry=NexusRegistry(context)
        val draft=item.sha256
        val sequence=NexusComicAcceptance.Sequence()
        var book:NexusComicArchiveReport.Summary?=null
        var indexRow:NexusComicArchiveReport.Page?=null
        val evidence=if(ranged!=null){
            book=ranged.report
            indexRow=ranged.row
            Triple(ranged.report.source,ranged.report.revision,ranged.proof)
        }else NexusCloudRetention.processingFile(context,item){stop.get()}.use{input->
            ZipFile(input.file).use{zip->
                var selectedRow:NexusComicArchiveReport.Page?=null
                val report=NexusComicArchiveReport.read(zip,{stop.get()}){ row->
                    if(row.number==page)selectedRow=row
                    sequence.add(row.number,row.receipt)
                }
                book=report
                indexRow=selectedRow
                val source:String
                val revision:String
                val proof=if(report!=null){
                    source=report.source;revision=report.revision
                    val row=checkNotNull(selectedRow){"The selected page has no review evidence"}
                    val bytes=read(zip,"nexus-review/pages/"+String.format(Locale.ROOT,"%05d.json",page+1),8*1024*1024,stop)
                    require(digest(bytes)==row.receipt){"Review receipt changed"}
                    JSONObject(String(bytes,Charsets.UTF_8)).also{proof->
                        val image=zip.getEntry(String.format(Locale.ROOT,"%05d.png",page+1))?:error("Review image missing")
                        require(proof.getInt("width")==row.width && proof.getInt("height")==row.height &&
                            proof.getString("sha256")==row.image && image.size>0 && zip.getInputStream(image).use{
                                NexusTranslationCheckpoint.sha(it){stop.get()}
                            }==row.image){"The lettering review no longer matches this page."}
                    }
                }else{
                    val earlier=JSONObject(String(read(zip,"nexus-review.json",32*1024*1024,stop),Charsets.UTF_8))
                    source=earlier.getString("source");revision=earlier.getString("revision")
                    earlier.getJSONArray("pages").getJSONObject(page)
                }
                require(registry.translationSourceMatches(draft,source,revision)){"Review provenance does not match the retained edition"}
                require(proof.getString("source")==source&&proof.getString("revision")==revision&&proof.getInt("page")==page)
                if(report!=null)NexusComicPageIndex.remember(context,input.file,draft,source,revision,report.count){stop.get()}
                Triple(source,revision,proof)
            }
        }
        val (source,revision,proof)=evidence
        val receipt=queue.issued(source,revision,draft)
        if(fromOriginal)check(receipt?.source==opened.locationId && source==opened.sha256 &&
            issuedDraft(registry,queue,opened).locationId==item.locationId){"This translation changed. Reopen it from the original."}
        check(receipt==null || receipt.draft==item.locationId){"Review the draft saved by Translation."}
        val bound=receipt?.source
        check(expectedSource==null || bound==null || expectedSource==bound){"The original for this draft changed."}
        val location=expectedSource?:bound
        val original=NexusTranslationCopies.resolve(registry,source,location?:0L)
            ?:error("Open Translation on the exact original copy used for this draft.")
        files.verifyPair(context,registry,original,item,false){stop.get()}
        if(stop.get())throw InterruptedIOException("Review closed")
        val report=book
        val a=NexusRasterEdition.open(context,original).use{pages->
            require(page in 0 until pages.count && (report==null || report.count==pages.count))
            pages.page(page)
        }
        try{
            if(stop.get())throw InterruptedIOException("Review closed")
            val b=ranged?.preview?:NexusRasterEdition.open(context,item).use{pages->
                require(page in 0 until pages.count && (report==null || report.count==pages.count))
                pages.page(page)
            }
            try{
                val pixels=proof.optJSONObject("pixel_readback")
                val measured=pixels!=null && pixels.optString("type")=="native-png-argb-stripes/1" &&
                    pixels.optInt("outside_changes",-1)==0
                val summary=if(measured)"Native PNG checked · "+checkNotNull(pixels).getLong("changed_pixels")+
                    " pixels changed inside proposed lettering areas." else "Earlier draft · no native pixel comparison recorded."
                val language=proof.optString("source_language")
                val orderStatus=proof.optJSONObject("dialogue_order")?.optString("order").orEmpty()
                val entries=NexusComicReviewPolicy.entries(proof)
                val scope=if(report==null)null else NexusComicAcceptance.Scope(
                    draft,original.locationId,item.locationId,report,checkNotNull(indexRow),language,ranged?.chain?:sequence.finish(),entries,
                    measured && language in setOf("ja","ko","zh") && orderStatus in setOf("suggested","owner") &&
                        (entries.isNotEmpty() || pixels?.optLong("changed_pixels",-1L)==0L))
                files.recheck(registry,original,item)
                return Page(source,draft,revision,page,proof.getInt("width"),proof.getInt("height"),
                    entries,a,b,NexusTranslationQueue(context).comicDecisions(draft,page),
                    original.locationId,item.locationId,summary,language,NexusComicDialogue.keys(proof).orEmpty(),
                    orderStatus,scope,scope?.let{NexusComicAcceptance.inspect(context,it)},fromOriginal,receipt!=null)
            }catch(e:Throwable){if(ranged==null)b.recycle();throw e}
        }catch(e:Throwable){a.recycle();throw e}
    }
    private fun crop(image:Bitmap,region:NexusComicReviewPolicy.Bounds?,w:Int,h:Int):Bitmap{
        if(region==null)return image
        val sx=image.width.toDouble()/w;val sy=image.height.toDouble()/h
        val padding=maxOf(8,minOf(region.right-region.left,region.bottom-region.top)/4)
        val left=floor((region.left-padding)*sx).toInt().coerceIn(0,image.width-1)
        val top=floor((region.top-padding)*sy).toInt().coerceIn(0,image.height-1)
        val right=ceil((region.right+padding)*sx).toInt().coerceIn(left+1,image.width)
        val bottom=ceil((region.bottom+padding)*sy).toInt().coerceIn(top+1,image.height)
        return Bitmap.createBitmap(image,left,top,right-left,bottom-top)
    }
    fun showPair(activity:Activity,selectedUri:Uri,page:Int,original:Long){
        require(original>0)
        show(activity,selectedUri,page,original,NexusComicReviewFiles())
    }
    @JvmStatic fun show(activity:Activity,selectedUri:Uri,page:Int)=
        show(activity,selectedUri,page,null,NexusComicReviewFiles())
    private fun show(activity:Activity,selectedUri:Uri,page:Int,expectedSource:Long?,files:NexusComicReviewFiles){
        if(activity.isDestroyed||activity.isFinishing){files.close();return}
        val stop=AtomicBoolean(false);val work=Executors.newSingleThreadExecutor()
        val app=activity.applicationContext
        val queue=NexusTranslationQueue(app)
        val panel=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(activity,16),dp(activity,8),dp(activity,16),dp(activity,16))}
        val scroll=ScrollView(activity).apply{addView(panel)}
        var edited:(()->Boolean)?=null
        var writing=false
        var transferring=false
        lateinit var dialog:AlertDialog
        fun leave(){
            if(stop.get())return
            if(writing){
                Toast.makeText(activity,"Saving this review…",Toast.LENGTH_SHORT).show()
                return
            }
            if(edited?.invoke()!=true){dialog.dismiss();return}
            AlertDialog.Builder(activity).setTitle("Discard unsaved lettering edits?")
                .setMessage("Only the wording or reading order you just changed will be discarded. Saved corrections stay in place.")
                .setNegativeButton("Keep editing",null)
                .setPositiveButton("Discard"){_,_->dialog.dismiss()}.show()
        }
        dialog=object:AlertDialog(activity){
            init{
                setTitle("Page "+(page+1)+" lettering")
                setView(scroll)
                setButton(android.content.DialogInterface.BUTTON_NEGATIVE,"Close",
                    android.content.DialogInterface.OnClickListener{_,_->})
            }
            override fun cancel(){leave()}
        }
        var data:Page?=null;var selected=0
        val images=mutableListOf<Bitmap>()
        fun label(value:String,heading:Boolean=false):TextView=TextView(activity).apply{
            text=value;setTextColor(NexusViewRoles.TEXT);textSize=if(heading)16f else 14f
            if(heading)setTypeface(typeface,Typeface.BOLD);setPadding(0,dp(activity,6),0,dp(activity,6))
            setTextIsSelectable(!heading)
        }
        panel.setBackgroundColor(NexusViewRoles.PANEL)
        fun clear(){
            edited=null
            panel.removeAllViews()
            // Display-list/render-thread references can outlive removal
            // from the view tree. Release our references rather than recycle
            // bitmaps that have already been submitted for rendering.
            images.clear()
        }
        fun action(title:String,run:()->Unit){panel.addView(Button(activity).apply{text=title;isAllCaps=false;setOnClickListener{run()}})}
        fun picture(title:String,bitmap:Bitmap){
            panel.addView(label(title,true));images.add(bitmap)
            val view=NexusReaderImageView(activity){}
            val height=dp(activity,260)
            panel.addView(view,LinearLayout.LayoutParams(-1,height));view.showPage(bitmap,page)
        }
        val localDecisions=linkedMapOf<String,String>()
        fun decision(p:Page,key:String)=localDecisions[key]?:p.decisions[key]
        fun undecided(p:Page,after:Int)=NexusComicReviewPolicy.undecided(p.entries,after){decision(p,it)}
        var proposed:MutableList<String>?=null
        var position=0
        var wholePage=false
        fun openPage(p:Page,english:Boolean){
            if(stop.get() || !panel.isEnabled || !p.issued)return
            panel.isEnabled=false
            val controls=(0 until panel.childCount).map{panel.getChildAt(it)}.filter{it.isEnabled}
            controls.forEach{it.isEnabled=false}
            work.submit{
                val result=runCatching{
                    val registry=NexusRegistry(app)
                    check(queue.issued(p.source,p.revision,p.draft)==
                        NexusTranslationQueue.Locations(p.originalLocation,p.draftLocation) &&
                        registry.translationSourceMatches(p.draft,p.source,p.revision)){"The edition link changed."}
                    val item=checkNotNull(if(english)registry.findLocation(p.draftLocation,p.draft)
                        else registry.findLocation(p.originalLocation,p.source)){"Restore access to the selected edition."}
                    check(supports(item.mime))
                    android.content.Intent(activity,NexusReaderActivity::class.java)
                        .setDataAndType(NexusLibraryProvider.uriForItem(app,item),item.mime)
                        .putExtra("title",item.displayName).putExtra("chapter",p.index)
                        .putExtra("reader_selected_identity",item.sha256)
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                activity.runOnUiThread{
                    if(stop.get()||activity.isDestroyed||activity.isFinishing)return@runOnUiThread
                    panel.isEnabled=true
                    controls.forEach{it.isEnabled=true}
                    runCatching{activity.startActivity(result.getOrThrow());dialog.dismiss()}.onFailure{
                        Toast.makeText(activity,it.message?:"Could not open this page.",Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        fun reviewPage(p:Page,index:Int){
            if(stop.get()||!panel.isEnabled||writing||transferring)return
            // Carry forward the actual reviewed edition, not whichever
            // translation happens to be current when another page opens.
            val same=NexusLibraryProvider.uriForCollection(app,p.draft,p.draftLocation,false)
            transferring=true
            dialog.dismiss()
            try{show(activity,same,index,p.originalLocation,files)}
            catch(failure:Exception){
                files.close()
                Toast.makeText(activity,"Reopen the draft to continue reviewing.",Toast.LENGTH_LONG).show()
            }
        }
        fun saveOrder(p:Page,order:List<String>?){
            if(stop.get() || !panel.isEnabled)return
            writing=true
            val controls=(0 until panel.childCount).map{panel.getChildAt(it)}.filter{it.isEnabled}
            panel.isEnabled=false
            controls.forEach{it.isEnabled=false}
            work.submit{
                val failure=runCatching{
                    queue.recordDialogueOrder(p.source,p.draft,p.revision,p.index,p.language,p.order,order,
                        p.originalLocation,p.draftLocation){stop.get()}
                }.exceptionOrNull()
                activity.runOnUiThread{
                    if(stop.get()||activity.isDestroyed)return@runOnUiThread
                    writing=false
                    panel.isEnabled=true
                    if(failure!=null){
                        controls.forEach{it.isEnabled=true}
                        Toast.makeText(activity,failure.message?:"Order could not be saved.",Toast.LENGTH_LONG).show()
                    }else{
                        Toast.makeText(activity,"Order saved. A new draft is queued; the earlier draft is retained.",Toast.LENGTH_LONG).show()
                        dialog.dismiss()
                    }
                }
            }
        }
        fun render(){
            val p=data?:return
            clear()
            val order=proposed
            if(order!=null){
                val group=p.dialogue.getValue(order[position])
                panel.addView(label("Dialogue "+(position+1)+" of "+order.size,true))
                panel.addView(label("Set the reading sequence, not the artwork. Uncertain lettering stays unresolved."))
                picture("Full original",p.original)
                picture("Selected region",crop(p.original,group.first().bounds,p.width,p.height))
                panel.addView(label(group.take(32).joinToString(" "){it.source.take(3000)}.take(3000)))
                val number=EditText(activity).apply{
                    hint="Move to position 1–"+order.size
                    inputType=android.text.InputType.TYPE_CLASS_NUMBER
                    setTextColor(NexusViewRoles.TEXT)
                    setSingleLine(true)
                }
                panel.addView(number)
                edited={order!=p.order || number.text.isNotEmpty()}
                fun applied():Boolean{
                    if(number.text.isEmpty())return true
                    number.error="Move this dialogue first, or clear the position."
                    return false
                }
                action("Move selected dialogue"){
                    val index=number.text.toString().toIntOrNull()
                    if(index==null || index !in 1..order.size){number.error="Use a position from 1 to "+order.size;return@action}
                    val moved=order.removeAt(position)
                    position=index-1;order.add(position,moved)
                    render();scroll.scrollTo(0,0)
                }
                if(position>0)action("Previous dialogue"){if(!applied())return@action;position--;render();scroll.scrollTo(0,0)}
                if(position<order.lastIndex)action("Next dialogue"){if(!applied())return@action;position++;render();scroll.scrollTo(0,0)}
                if(order!=p.order || p.orderStatus!="owner")action("Save this order and regenerate draft"){
                    if(applied())saveOrder(p,order.toList())
                }
                if(p.orderStatus=="owner" || p.orderStatus=="changed_regions")action("Restore suggested order and regenerate"){
                    saveOrder(p,null)
                }
                action("Discard order edits"){proposed=null;render();scroll.scrollTo(0,0)}
                return
            }
            val replaced=p.entries.count{it.replaced}
            panel.addView(label(p.width.toString()+" × "+p.height+" · "+replaced+" relettered · "+
                (p.entries.size-replaced)+" unresolved records",true))
            panel.addView(label(p.proof))
            val scope=p.scope
            val state=p.status
            if(scope!=null && state!=null){
                panel.addView(label(if(state.accepted)"You accepted this edition’s lettering."
                    else "Page checks · "+state.count+" / "+scope.book.count+" · Review draft"))
            }
            if(wholePage || p.entries.isEmpty()){
                if(p.entries.isEmpty())panel.addView(label("No recorded dialogue. Check the original for missed lettering."))
                picture("Original",p.original);picture("English draft",p.translated)
                if(p.issued){
                    action("Read this page in English"){openPage(p,true)}
                    action("Read this page in the original"){openPage(p,false)}
                    if(scope!=null){
                        if(page>0)action("Previous page"){reviewPage(p,page-1)}
                        if(page+1<scope.book.count)action("Next page"){reviewPage(p,page+1)}
                    }
                }
                if(state!=null && scope!=null){
                    fun decide(which:NexusComicAcceptance.Action){
                        if(stop.get() || !panel.isEnabled)return
                        panel.isEnabled=false
                        val controls=(0 until panel.childCount).map{panel.getChildAt(it)}.filter{it.isEnabled}
                        controls.forEach{it.isEnabled=false}
                        panel.addView(ProgressBar(activity))
                        work.submit{
                            val result=runCatching{NexusComicAcceptance.decide(app,scope,state,which){stop.get()}}
                            activity.runOnUiThread{
                                if(stop.get()||activity.isDestroyed)return@runOnUiThread
                                panel.isEnabled=true
                                result.onSuccess{updated->data=p.copy(status=updated)}
                                    .onFailure{Toast.makeText(activity,it.message?:"Reopen the page before continuing.",Toast.LENGTH_LONG).show()}
                                render()
                            }
                        }
                    }
                    when{
                        state.pageSigned->action("Withdraw this page check"){decide(NexusComicAcceptance.Action.OPEN_PAGE)}
                        state.canSign->action(if(p.entries.isEmpty())"I checked: no dialogue to translate"
                            else "I checked the wording, order and artwork"){decide(NexusComicAcceptance.Action.SIGN_PAGE)}
                        !state.current->panel.addView(label("Review the current draft with the latest terminology to accept it."))
                        else->panel.addView(label(state.pageBlock.orEmpty()))
                    }
                    when{
                        state.accepted->{
                            if(p.issued && state.current && state.volumeBlock==null){
                                action("Prepare image-only CBZ for TeraBox…"){
                                    AlertDialog.Builder(activity).setTitle("Keep an image-only English copy?")
                                        .setMessage("Save the "+scope.book.count+" accepted pages in a separate Library book. Everything visible on those pages is included. The private review notes, dialogue records and checks are not. You’ll choose a folder and confirm the upload separately.")
                                        .setNegativeButton("Cancel",null)
                                        .setPositiveButton("Prepare copy"){_,_->
                                            if(stop.get() || !panel.isEnabled || activity.isFinishing || activity.isDestroyed)
                                                return@setPositiveButton
                                            panel.isEnabled=false
                                            clear()
                                            panel.addView(label("Checking the accepted pages and saving the image-only book…"))
                                            panel.addView(ProgressBar(activity))
                                            panel.addView(label("Close to stop. No upload has been authorized."))
                                            scroll.scrollTo(0,0)
                                            work.submit{
                                                val result=runCatching{NexusComicRelease.prepare(app,scope,state){stop.get()}}
                                                activity.runOnUiThread{
                                                    if(stop.get() || activity.isDestroyed || activity.isFinishing)return@runOnUiThread
                                                    panel.isEnabled=true
                                                    render()
                                                    result.onSuccess{edition->
                                                        NexusPhoneUploadActions.offerEdition(activity,
                                                            NexusLibraryProvider.uriForItem(activity,edition))
                                                    }.onFailure{
                                                        Toast.makeText(activity,it.message?:"Could not prepare this image-only book.",Toast.LENGTH_LONG).show()
                                                    }
                                                }
                                            }
                                        }.show()
                                }
                            }
                            action("Withdraw edition acceptance"){decide(NexusComicAcceptance.Action.REOPEN)}
                        }
                        state.canAccept->{
                            panel.addView(label("Acceptance will verify both complete files. It records your judgment of this lettering only."))
                            action("Verify and accept this edition’s lettering"){decide(NexusComicAcceptance.Action.ACCEPT)}
                        }
                        state.volumeBlock!=null->panel.addView(label(state.volumeBlock))
                    }
                    val pending=state.missing
                    if(pending!=null && pending!=page && state.current)action("Check page "+(pending+1)){
                        reviewPage(p,pending)
                    }
                }else panel.addView(label("No edition-wide evidence. Retained for review only."))
                if(p.entries.isNotEmpty())action("Review regions"){wholePage=false;render();scroll.scrollTo(0,0)}
                return
            }
            selected=selected.coerceIn(0,p.entries.lastIndex)
            val e=p.entries[selected]
            panel.addView(label("Region "+(selected+1)+" / "+p.entries.size,true))
            if(e.dialogueKey!=null)panel.addView(label(when(p.orderStatus){
                "owner"->"Your saved page order · wording and artwork still require review."
                "changed_regions"->"The text regions changed. Your earlier order was not applied."
                "ambiguous"->"Competing source-panel layouts. Confirm the exact speech sequence before automatic release."
                else->"Suggested page order · check the speech sequence against the original."
            }))
            panel.addView(label(e.reason))
            if(e.fontPx!=null&&e.changedPixels!=null)panel.addView(label(
                "Native lettering "+e.fontPx+" px · "+e.changedPixels+" changed pixels"))
            if(!e.replaced)panel.addView(label("Original retained. Reviewing this entry does not resolve the uncertainty."))
            val recorded=decision(p,e.key)
            val nextUnseen=undecided(p,selected)
            panel.addView(label("Decision: "+(recorded?:"Not reviewed")))
            if(e.bounds==null)panel.addView(label("Exact region geometry unavailable; showing the full page."))
            picture("Original",crop(p.original,e.bounds,p.width,p.height))
            picture("Translated draft",crop(p.translated,e.bounds,p.width,p.height))
            if(e.source.isNotBlank())panel.addView(label(e.source))
            val wording=EditText(activity).apply{
                inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                imeOptions=imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                setText(e.english);hint="Correct English wording";setTextColor(NexusViewRoles.TEXT)
                isEnabled=e.editable;minLines=2
            }
            if(e.editable||e.english.isNotBlank())panel.addView(wording)
            if(e.editable)edited={wording.text.toString()!=e.english}
            fun unchanged():Boolean {
                if(wording.text.toString()==e.english)return true
                wording.error="Save this correction first, or restore the original draft wording."
                return false
            }
            fun save(decision:String){
                if(stop.get()||!panel.isEnabled||decision!="correct"&&!unchanged())return
                writing=true
                val value=if(decision=="correct")wording.text.toString().trim() else e.english
                val expected=recorded
                val controls=(0 until panel.childCount).map{panel.getChildAt(it)}.filter{it.isEnabled}
                panel.isEnabled=false
                controls.forEach{it.isEnabled=false}
                work.submit{
                    val error=runCatching{queue.recordComicReview(p.source,p.draft,p.revision,p.index,e,decision,value,
                        p.originalLocation,p.draftLocation,expected,files){stop.get()}}.exceptionOrNull()
                    val updated=if(error==null && decision!="correct")p.scope?.let{
                        runCatching{NexusComicAcceptance.inspect(app,it)}.getOrNull()
                    }else null
                    activity.runOnUiThread{
                        if(stop.get()||activity.isDestroyed)return@runOnUiThread
                        writing=false
                        panel.isEnabled=true
                        if(error!=null){
                            controls.forEach{it.isEnabled=true}
                            Toast.makeText(activity,error.message?:"Review could not be saved",Toast.LENGTH_LONG).show()
                        }
                        else{
                            localDecisions[e.key]=decision
                            if(decision=="correct"){
                                Toast.makeText(activity,"Correction saved; a new independent draft is queued",Toast.LENGTH_LONG).show()
                                dialog.dismiss()
                            }else{
                                data=p.copy(status=updated)
                                if(decision=="reviewed"){
                                    if(updated?.canSign==true||nextUnseen==null)wholePage=true
                                    else selected=nextUnseen
                                }
                                render();scroll.scrollTo(0,0)
                            }
                        }
                    }
                }
            }
            action("Compare full page and review edition"){
                if(unchanged()){wholePage=true;render();scroll.scrollTo(0,0)}
            }
            if(e.dialogueKey!=null && p.order.size>=2 && p.language in setOf("ja","ko","zh")){
                action("Review or correct page order"){
                    if(unchanged()){
                        position=p.order.indexOf(e.dialogueKey)
                        proposed=p.order.toMutableList()
                        render();scroll.scrollTo(0,0)
                    }
                }
            }
            if(recorded!="reviewed"){
                val move=if(nextUnseen!=null)" · next" else " · full page"
                action((if(e.replaced)"Reviewed" else "Seen · keep unresolved")+move){save("reviewed")}
            }else if(nextUnseen!=null)action("Next unreviewed region"){
                if(unchanged()){selected=nextUnseen;render();scroll.scrollTo(0,0)}
            }
            if(recorded!="needs_revision")action("Needs revision"){save("needs_revision")}
            if(recorded!="abstain")action("Abstain"){save("abstain")}
            if(e.editable)action("Save wording and regenerate draft"){save("correct")}
            else panel.addView(label("Artwork or OCR uncertainty remains unresolved; wording does not authorize reconstruction."))
            if(selected>0)action("Previous region"){if(unchanged()){selected--;render();scroll.scrollTo(0,0)}}
            if(selected<p.entries.lastIndex)action("Next region"){if(unchanged()){selected++;render();scroll.scrollTo(0,0)}}
        }
        panel.addView(ProgressBar(activity))
        val lifecycle=(activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle
        fun finish(){
            if(stop.getAndSet(true))return
            work.shutdownNow();clear();data=null
            if(!transferring)files.close()
        }
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_DESTROY)finish()
        }
        dialog.setOnDismissListener{lifecycle?.removeObserver(observer);finish()}
        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
        lifecycle?.addObserver(observer)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{leave()}
        work.submit{
            val result=runCatching{load(app,selectedUri,page,expectedSource,files,stop)}
            activity.runOnUiThread{
                if(stop.get()||activity.isDestroyed){result.getOrNull()?.let{it.original.recycle();it.translated.recycle()};return@runOnUiThread}
                result.onSuccess{
                    data=it
                    val pending=undecided(it,-1)
                    selected=pending?:0
                    wholePage=it.fromOriginal||it.status?.accepted==true||pending==null
                    render()
                }.onFailure{
                    clear()
                    files.close()
                    panel.addView(label(it.message?:"Review evidence unavailable"))
                    if(it is NoEdition)action("Translation"){
                        dialog.dismiss()
                        NexusTranslationPanel(activity,selectedUri).show()
                    }
                }
            }
        }
    }
    private fun dp(context:Context,n:Int)=(n*context.resources.displayMetrics.density+0.5f).toInt()
}
