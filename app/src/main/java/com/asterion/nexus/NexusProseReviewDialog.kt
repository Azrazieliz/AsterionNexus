package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import com.asterion.nexus.NexusProseDecisions.Action
import com.asterion.nexus.NexusProseDecisions.Move
import com.asterion.nexus.NexusProseDecisions.Page
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Owner review lives beside the existing Offline translation controls. */
internal class NexusProseReviewDialog(private val activity: Activity, private val uri: Uri) {
    companion object {
        private val openReviews=AtomicInteger()
        @JvmStatic fun activeReview():Boolean=openReviews.get()>0
    }
    private val reviewLease=AtomicBoolean(false)
    private var store = NexusProseDecisions(activity,uri)
    private var readerAnchor = false

    fun showAt(pdfPage: Int, chapter: String?) {
        readerAnchor = pdfPage>=0 || chapter!=null
        store = NexusProseDecisions(activity,uri,pdfPage,chapter)
        show()
    }
    fun showText(number:Int,count:Int,bounds:LongArray?,indexLocation:Long) {
        readerAnchor=true
        store=NexusProseDecisions(activity,uri,plainPage=NexusProseDecisions.TextPage(number,count,bounds?.clone(),indexLocation))
        show()
    }
    fun showWord(page:Int,blocks:Int){
        readerAnchor=true
        val first=Math.multiplyExact(page,com.openlocal.office.core.RichDocxPreview.BLOCKS_PER_PAGE)
        store=NexusProseDecisions(activity,uri,wordPage=NexusDocxEdition.Block(first,blocks))
        show()
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val closed = AtomicBoolean(false)
    private val panel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val inset = (18 * resources.displayMetrics.density).toInt()
        setPadding(inset,inset/2,inset,inset)
    }
    private val scroll = ScrollView(activity).apply { addView(panel) }
    private val design=com.azrael.pixivdumpsync.NocturneDesign
    private var back:(()->Unit)?=null
    private var edited:(()->Boolean)?=null
    private val dialog:AlertDialog = object:AlertDialog(activity){
        init{
            setTitle("Review translation")
            setView(scroll)
            setButton(android.content.DialogInterface.BUTTON_NEGATIVE,"Close",
                android.content.DialogInterface.OnClickListener{_,_->})
        }
        override fun cancel(){ leave(false) }
    }
    private var busy = false
    private fun stopped()=closed.get() || Thread.currentThread().isInterrupted

    private fun leave(close:Boolean){
        fun exit(){
            val previous=back
            if(close || previous==null || busy)dialog.dismiss() else previous()
        }
        if(edited?.invoke()==true)confirm("Discard unsaved wording?",
            "Your saved corrections stay in place. Only the text you just changed will be discarded.",
            "Discard"){exit()}
        else exit()
    }

    private fun clear(previous:(()->Unit)?=null){
        back=previous
        edited=null
        panel.removeAllViews()
    }

    fun show() {
        dialog.setOnDismissListener {
            closed.set(true)
            worker.shutdownNow()
            if(reviewLease.compareAndSet(true,false))openReviews.decrementAndGet()
        }
        dialog.setCanceledOnTouchOutside(false)
        if(reviewLease.compareAndSet(false,true))openReviews.incrementAndGet()
        try {
            dialog.show()
        } catch(t:Throwable) {
            if(reviewLease.compareAndSet(true,false))openReviews.decrementAndGet()
            throw t
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{leave(true)}
        panel.setBackgroundColor(design.surface)
        panel.addView(ProgressBar(activity))
        editions()
    }

    private fun note(value: String, bold: Boolean = false) {
        panel.addView(design.text(activity,value,if(bold)17f else 14f,
            if(bold)design.white else design.secondary,bold).apply{
            setTextIsSelectable(true)
            setLineSpacing(0f,1.12f)
            if(bold)androidx.core.view.ViewCompat.setAccessibilityHeading(this,true)
        },design.lp(activity,if(bold)12 else 4,4))
    }

    private fun excerpt(value:String){
        panel.addView(design.text(activity,value,17f).apply {
            setTextIsSelectable(true)
            setLineSpacing(0f,1.2f)
            background=design.shape(activity,design.background,10,design.border)
            val pad=design.px(activity,12)
            setPadding(pad,pad,pad,pad)
        },design.lp(activity,8,4))
    }

    private fun field(value:String,label:String,paragraph:Boolean=false)=EditText(activity).apply{
        inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            (if(paragraph)android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        imeOptions=android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setText(value)
        hint=label
        minLines=if(paragraph)2 else 1
        minHeight=design.px(activity,48)
        setTextColor(design.white);setHintTextColor(design.secondary)
        background=design.shape(activity,design.raised,10,design.primary)
        val pad=design.px(activity,12)
        setPadding(pad,pad,pad,pad)
    }

    private fun action(label:String,primary:Boolean,run:()->Unit)=
        design.action(activity,label,primary){ if(!busy && !closed.get())run() }.apply{
            if(!primary)background=design.touch(activity,design.raised,10,design.border)
        }

    private fun button(label:String,primary:Boolean=false,run:()->Unit){
        panel.addView(action(label,primary,run),design.lp(activity,6,2))
    }

    private fun pair(first:String,second:String,previous:()->Unit,next:()->Unit){
        val config=activity.resources.configuration
        if(config.screenWidthDp<360 || config.fontScale>=1.3f){
            button(first,run=previous);button(second,run=next)
        }else panel.addView(design.weighted(activity,action(first,false,previous),
            action(second,false,next),8),design.lp(activity,6,2))
    }

    private fun confirm(title: String, reason: String, ok: String, run: () -> Unit) {
        AlertDialog.Builder(activity).setTitle(title).setMessage(reason)
            .setPositiveButton(ok) { _,_ -> if (!closed.get()) run() }
            .setNegativeButton("Cancel",null).show()
    }

    private fun toast(message: String) = Toast.makeText(activity,message,Toast.LENGTH_LONG).show()

    private fun <T> runWorker(work: () -> T, applyResult: (T) -> Unit) {
        if (busy || closed.get()) return
        busy = true
        val progress = ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        panel.addView(progress,0)
        val controls = (1 until panel.childCount).map { panel.getChildAt(it) }.filter { it.isEnabled }
        controls.forEach { it.isEnabled=false }
        worker.execute {
            val result = runCatching { work() }
            activity.runOnUiThread {
                if (closed.get() || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                busy=false
                panel.removeView(progress)
                controls.forEach { it.isEnabled=true }
                result.onSuccess(applyResult).onFailure { error ->
                    val message = error.message ?: "The selected edition is unavailable."
                    if (panel.getChildAt(0) is ProgressBar) {
                        panel.removeAllViews()
                        note(message)
                        button("Try again") { editions() }
                    } else toast(message)
                }
            }
        }
    }

    private fun editions(before: Long = Long.MAX_VALUE) {
        runWorker({ store.history(before) to store.source() }) { (history,source) ->
            clear()
            if(before==Long.MAX_VALUE && source?.state=="wording_review"){
                if(source.request!=null) {
                    val issue=source.request.issue
                    note("Your wording is needed",true)
                    button("Continue part "+(issue.part+1)+" · Passage "+(issue.sequence+1)){supply(source)}
                }else note("The glossary or saved corrections changed. Prepare a fresh draft to use them.")
            }
            if (history.isEmpty()) {
                if(source?.state!="wording_review")note("No aligned passages saved. Earlier drafts remain in Library. Create a reviewable edition from the original when its translation is ready.")
            } else {
                note("English drafts",true)
                note("Review only the translated text. Layout, illustrations, untranslated quotations and OCR still need separate checks.")
                history.take(12).forEach { e ->
                    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(Date(e.created))
                    val language = when(e.language){"ja"->"Japanese";"zh"->"Chinese";else->"Korean"}
                    val state=if(e.approved)"Wording accepted" else if(e.currentDraft)"Current draft" else "Earlier draft"
                    button("$state · $language · "+e.total+" passages\n"+date) {
                        runWorker({
                            val page=if (readerAnchor) store.page(e,Move.READER)
                            else store.page(e,Move.UNREVIEWED) ?: store.page(e)
                            page to if(readerAnchor && page==null)store.pdfBridge(e) else null
                        }) { (page,bridge) ->
                            if (page!=null) render(page)
                            else if(bridge!=null) showBridge(bridge)
                            else if (readerAnchor) confirm("No linked passage here",
                                if(e.mime==NexusDocxEdition.MIME)
                                    "This page has no recorded passage link. Earlier Word drafts may not have page locations."
                                else "The displayed page or chapter has no matching captured passages in this draft.",
                                "Review whole draft") {
                                runWorker({ store.page(e,Move.UNREVIEWED) ?: store.page(e) }) {
                                    if (it!=null) render(it) else toast("No aligned passages found.")
                                }
                            } else toast("This edition has no aligned passages.")
                        }
                    }
                }
                if (history.size>12) button("Earlier editions") { editions(history[11].row) }
            }
            if (before!=Long.MAX_VALUE) button("Latest editions") { editions() }
            if (source!=null && before==Long.MAX_VALUE) {
                fun queue(withdraw: Boolean) {
                    runWorker({ store.regenerate(source,withdraw) }) {
                        toast("A separate review draft is queued. Earlier editions are unchanged.")
                        dialog.dismiss()
                    }
                }
                if(source.request==null)button("Prepare review draft") {
                    confirm("Prepare an English draft?", "Use the current glossary and saved corrections for this original. No earlier edition will be overwritten.", "Queue") { queue(false) }
                }
                if (source.hasWording) button("Withdraw passage corrections…") {
                    confirm("Withdraw saved corrections?", "For this original and language only, prepare a draft using the glossary but none of the saved passage corrections. Earlier editions and the correction history stay intact.", "Withdraw and queue") { queue(true) }
                }
            }
            scroll.scrollTo(0,0)
        }
    }

    private fun supply(source:NexusProseDecisions.SourceActions) {
        val request=checkNotNull(source.request)
        val issue=request.issue
        clear{editions()}
        note("Finish this passage",true)
        note(issue.member+" · Part "+(issue.part+1)+" · Passage "+(issue.sequence+1))
        note("No usable wording matched the current rules. Earlier passages are saved.")
        request.prior?.let{prior->
            button("Preceding passage") {
                AlertDialog.Builder(activity).setTitle("Earlier in this draft")
                    .setMessage(prior.original+"\n\n"+prior.english).setPositiveButton("Close",null).show()
            }
        }
        note(when(source.language){"ja"->"Japanese";"zh"->"Chinese";else->"Korean"},true)
        note(issue.original)
        if(request.required.isNotEmpty())note("Required wording: "+request.required.joinToString(" · "))
        note(if(issue.suggestion.isBlank())"English" else "English · rejected wording, edit before continuing",true)
        val wording=field(issue.suggestion,"Supply the English wording",true)
        edited={wording.text.toString()!=issue.suggestion}
        panel.addView(wording,design.lp(activity,8,4))
        note("This replaces any rejected correction here only. It won’t change future drafts, your glossary or the review status.")
        button("Use wording and resume draft",true) {
            val answer=wording.text.toString()
            runWorker({ store.answer(source,answer){closed.get() || Thread.currentThread().isInterrupted} }) {
                toast("Wording saved. Translation queued from the retained checkpoint.")
                dialog.dismiss()
            }
        }
        button("Back without saving") { leave(false) }
        scroll.scrollTo(0,0)
    }

    private fun openTarget(target:NexusProseDecisions.ReaderTarget){
        val item=target.item
        val handled=runCatching {
            val uri=NexusLibraryProvider.uriForItem(activity,item)
            if(target.textStart<0&&target.pdfPage<0&&target.chapter==null&&target.word==null)
                NexusFileOpen.openNative(activity,uri,item.mime,item.displayName,-1L)
            else {
                val intent=android.content.Intent(activity,NexusReaderActivity::class.java)
                    .setDataAndType(uri,item.mime)
                    .putExtra("title",item.displayName)
                    .putExtra("reader_selected_identity",item.sha256)
                    .putExtra("review_text_start",target.textStart)
                    .putExtra("review_pdf_page",target.pdfPage)
                    .putExtra("review_member",target.chapter)
                    .putExtra("review_word_block",target.word?.index?:-1)
                    .putExtra("review_word_extent",target.word?.count?:-1)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                activity.startActivity(intent)
                true
            }
        }.getOrDefault(false)
        if(!handled)toast("No native reader is available for this edition.")
    }

    private fun pdfNote(source:NexusProseDecisions.PdfSource) {
        val evidence=when {
            source.noText -> "No readable text was captured. Check for illustrations or missed text in the PDF."
            source.method=="ocr" -> {
                val confidence=source.confidence?.let { " · lowest line confidence "+String.format("%.1f%%",it*100) }.orEmpty()
                "OCR · "+source.lines+" lines"+confidence+". This measures recognition, not translation quality."
            }
            else -> "Text extracted from the PDF. Reading order may differ from the page."
        }
        note(evidence+" The original PDF retains the artwork and layout.")
    }

    private fun showBridge(bridge:NexusProseDecisions.PdfBridge) {
        clear{editions()}
        val e=bridge.edition
        val source=bridge.source
        note("PDF page "+(source.part+1)+" of "+e.parts,true)
        pdfNote(source)
        if(!source.noText)note("No English passages were recorded for this page.")
        button("Read original PDF page") { runWorker({store.target(bridge,true)},::openTarget) }
        button("Read matching reflowed chapter") { runWorker({store.target(bridge,false)},::openTarget) }
        button("Review whole draft") {
            runWorker({ store.page(e,Move.UNREVIEWED) ?: store.page(e) }) {
                if(it!=null)render(it) else toast("No aligned passages found.")
            }
        }
        button("All linked editions") { editions() }
        scroll.scrollTo(0,0)
    }

    private fun find(page:Page,usage:NexusProseDecisions.Usage,first:Boolean=false,
                     reverse:Boolean=false,differences:Boolean=false) {
        runWorker({store.occurrence(page,usage,first,reverse,differences,::stopped)}) { found->
            if(found==null)toast("No more matching passages in this direction.")
            else render(found,usage,differences)
        }
    }

    private fun concordance(page:Page,existing:NexusProseDecisions.Usage?=null) {
        val p=page.passage
        val e=existing?.evidence
        clear { runWorker({store.page(page.edition,Move.HERE,page)}){it?.let{fresh->render(fresh)}} }
        note("Names & wording",true)
        note("Find a literal spelling in this draft. Counts use the captured English, not pending corrections.")
        excerpt(p.original)
        excerpt(p.english)
        val seeds=NexusPassageUsage.spellings(p.original)
        val spelling=field(e?.source ?: seeds.firstOrNull().orEmpty(),"Original name or phrase")
        val english=field(e?.english.orEmpty(),"English wording to check (optional)")
        panel.addView(spelling,design.lp(activity,8))
        if(seeds.size>1)button("Choose a spelling from this passage"){
            AlertDialog.Builder(activity).setTitle("Source spellings")
                .setItems(seeds.toTypedArray()){_,index->
                    spelling.setText(seeds[index]);english.setText("")
                }.setNegativeButton("Cancel",null).show()
        }
        panel.addView(english,design.lp(activity,8))
        fun compare(){
            val input=spelling.text.toString().trim()
            val output=english.text.toString().trim()
            runWorker({store.usage(page,input,output,::stopped)}){request->concordance(page,request)}
        }
        button("Compare across this draft",true){compare()}
        if(existing!=null && e!=null){
            fun asDisplayed(block:()->Unit){
                if(spelling.text.toString().trim()==e.source && english.text.toString().trim()==e.english)block()
                else spelling.error="Compare again to use the changed wording."
            }
            note("“"+e.source+"” · "+e.passages+" of "+page.edition.total+" passages",true)
            if(e.english.isNotBlank())note(e.together.toString()+" include “"+e.english+"” as a complete word or phrase. Case matters.")
            if(e.previous!=null)button("Compare current glossary · "+e.previous){
                spelling.setText(e.source);english.setText(e.previous);compare()
            }
            if(e.passages>0){
                button("Open first occurrence"){asDisplayed{find(page,existing,first=true)}}
                if(e.english.isNotBlank() && e.together<e.passages)
                    button("Check "+(e.passages-e.together)+" without this wording"){
                        asDisplayed{find(page,existing,first=true,differences=true)}
                    }
                if(e.alternatives.isNotEmpty()){
                    note("Also seen in the English text",true)
                    note("These repeated spellings appear together. They may refer to different things.")
                    e.alternatives.forEach{form->
                        button(form.text+" · "+form.together+" together, "+form.outside+" elsewhere"){
                            spelling.setText(e.source);english.setText(form.text);compare()
                        }
                    }
                }
                if(page.canReview && e.english.isNotEmpty() && e.english!=e.previous){
                    val scope=if(existing.label.isBlank())"this book" else "every book in “"+existing.label+"”"
                    button("Add to glossary…"){asDisplayed{
                        val change=if(e.previous==null)"Set" else "Replace “"+e.previous+"” with"
                        confirm("Approve this spelling?","$change “"+e.english+"” for “"+e.source+"” in "+scope+
                            ". Existing editions stay intact. Prepare a new draft to apply it.","Save spelling"){
                            runWorker({store.approveTerm(page,existing,::stopped)}){
                                toast("Glossary saved. No draft was changed or queued.")
                                editions()
                            }
                        }
                    }}
                }
            }
        }
        button("Back to passage"){leave(false)}
        scroll.scrollTo(0,0)
    }

    private fun render(page:Page,trail:NexusProseDecisions.Usage?=null,differences:Boolean=false){
        val e=page.edition
        val p=page.passage
        clear{if(trail==null)editions() else concordance(page,trail)}
        note(page.books.original.displayName,true)
        val language = when(e.language){"ja"->"Japanese";"zh"->"Chinese";else->"Korean"}
        val scope = if (e.mime=="application/pdf") " · Reflowed EPUB, not a replacement PDF" else ""
        note("$language → English$scope\n"+page.reviewed+" of "+e.total+" passages reviewed")
        panel.addView(ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply{
            isIndeterminate=false
            max=1000
            progress=(page.reviewed.toDouble()/e.total*max).toInt().coerceIn(0,max)
            progressTintList=android.content.res.ColorStateList.valueOf(design.primary)
            contentDescription=page.reviewed.toString()+" of "+e.total+" passages reviewed"
        },design.lp(activity,4,8))
        if (page.accepted) note("You accepted the captured wording of this exact edition.",true)
        if (!page.current) note("Earlier edition · read only")
        else if (!page.policyMatches) note("Terminology changed. Prepare a fresh draft from the original.")
        else if (page.hasChanges) note("Corrections are saved separately until you prepare a new draft.")
        note(p.member+" · "+(p.part+1)+" / "+e.parts+" · Passage "+(p.sequence+1),true)
        if(e.mime==NexusDocxEdition.MIME)note(p.word?.let{
            "Reader page "+(it.page+1)+" · Block "+(it.index+1)+" is marked in both copies."
        }?:"No Word body location was recorded for this passage. Both copies open at their normal reading position.")
        page.pdf?.let(::pdfNote)
        if(page.ownerProvided)note("You supplied this wording while preparing the draft. Review it in context.")
        excerpt(p.original)
        note(when (p.decision) {
            "reviewed" -> "English · reviewed"
            "needs_revision" -> "English · needs revision"
            "corrected" -> "English · correction saved"
            else -> "English · not yet reviewed"
        },true)
        if (p.pending!=null && page.current) note("In this draft: "+p.english)
        val initial = if (page.current) p.pending ?: p.english else p.english
        val wording=field(initial,"English passage",true)
        if(page.canReview){
            edited={wording.text.toString()!=initial}
            panel.addView(wording,design.lp(activity,6,8))
        }else excerpt(p.english)

        fun unchanged(run: () -> Unit) {
            if (wording.text.toString()==initial) run()
            else wording.error="Save your correction first, or restore the displayed wording."
        }
        fun decide(action: Action) {
            val text = wording.text.toString()
            runWorker({ store.decide(page,action,text) { closed.get() || Thread.currentThread().isInterrupted } }) { next ->
                if (action==Action.REBUILD) {
                    toast("Corrected edition queued. Review its wording when it’s ready.")
                    dialog.dismiss()
                } else render(next,trail,differences)
            }
        }
        fun move(step: Move) = unchanged {
            runWorker({ store.page(e,step,page) }) { next ->
                if (next==null) toast(if (step==Move.UNREVIEWED) "Every captured passage was reviewed." else "End of passages.")
                else render(next,trail,differences)
            }
        }

        if (page.canReview) {
            if (p.pending==null) button("Reviewed · next",true) { unchanged { decide(Action.REVIEW) } }
            button("Save correction") { decide(Action.CORRECT) }
            button("Needs revision") { unchanged { decide(Action.FLAG) } }
            if (page.hasChanges) button("Prepare corrected draft") { unchanged {
                confirm("Apply saved wording?", "Create a separate English draft with all saved corrections. Review that draft before accepting it.", "Queue") { decide(Action.REBUILD) }
            } }
            if (page.canAccept) button("Accept reviewed wording…") { unchanged {
                confirm("Accept this wording?", "Recheck both full files, including any cloud copies in use. Approval covers the English passages only, not layout or OCR. If automatic TeraBox saving is enabled, the entire accepted file can be saved there. EPUB and DOCX can include images, comments and document metadata.", "Verify and accept") { decide(Action.ACCEPT) }
            } }
        } else if (page.accepted && page.current) {
            button("Reopen wording review") { decide(Action.REOPEN) }
        }
        if(trail!=null){
            note((if(differences)"Without the comparison wording" else "Occurrences")+" · "+trail.evidence.source,true)
            pair("Previous match","Next match",
                {unchanged{find(page,trail,reverse=true,differences=differences)}},
                {unchanged{find(page,trail,differences=differences)}})
        }
        button("Compare names & wording"){unchanged{concordance(page,trail)}}
        pair("Previous passage","Next passage",{move(Move.PREVIOUS)},{move(Move.NEXT)})
        if (page.reviewed<e.total) button("First outstanding passage") { move(Move.UNREVIEWED) }
        fun open(original:Boolean) = unchanged {
            runWorker({store.target(page,original)},::openTarget)
        }
        pair("Read original","Read English",{open(true)},{open(false)})
        page.comparison?.let{proof->
            button("See context · "+proof.compared+" English alternatives compared"){
                AlertDialog.Builder(activity).setTitle("Preceding passage in this draft")
                    .setMessage(proof.prior.original+"\n\n"+proof.prior.english+
                        "\n\nThe translator compared possible wordings using this passage. This isn’t a quality check.")
                    .setPositiveButton("Close",null).show()
            }
        }
        p.paragraph?.let { span->
            note("Paragraph range in UTF-8 bytes\nOriginal "+span.origin.bytes+"–"+(span.sourceEnd.bytes-1)+
                " · Draft "+span.draft.bytes+"–"+(span.draftEnd.bytes-1))
        }

        button("All linked editions") { unchanged { editions() } }
        scroll.scrollTo(0,0)
    }
}
