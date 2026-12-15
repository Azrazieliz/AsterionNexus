package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.net.Uri
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.asterion.nexus.NexusProseDecisions.Action
import com.asterion.nexus.NexusProseDecisions.Move
import com.asterion.nexus.NexusProseDecisions.Page
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Owner review lives beside the existing Offline translation controls. */
internal class NexusProseReviewDialog(private val activity: Activity, private val uri: Uri) {
    private var store = NexusProseDecisions(activity,uri)
    private var readerAnchor = false

    fun showAt(pdfPage: Int, chapter: String?) {
        readerAnchor = pdfPage>=0 || chapter!=null
        store = NexusProseDecisions(activity,uri,pdfPage,chapter)
        show()
    }
    fun showText(number:Int,count:Int,bounds:LongArray?) {
        readerAnchor=true
        store=NexusProseDecisions(activity,uri,plainPage=NexusProseDecisions.TextPage(number,count,bounds?.clone()))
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
    private val dialog = AlertDialog.Builder(activity).setTitle("Review translation")
        .setView(scroll).setNegativeButton("Close",null).create()
    private var busy = false

    fun show() {
        dialog.setOnDismissListener { closed.set(true); worker.shutdownNow() }
        dialog.show()
        panel.addView(ProgressBar(activity))
        editions()
    }

    private fun note(value: String, bold: Boolean = false) {
        panel.addView(TextView(activity).apply {
            text = value; textSize = if (bold) 17f else 15f
            if (bold) setTypeface(typeface,Typeface.BOLD)
            setTextIsSelectable(true)
            val space = (6 * resources.displayMetrics.density).toInt()
            setPadding(0,space,0,space)
        })
    }

    private fun button(label: String, action: () -> Unit) {
        panel.addView(Button(activity).apply {
            text = label; isAllCaps = false
            setOnClickListener { if (!busy && !closed.get()) action() }
        })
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
            panel.removeAllViews()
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
                    val language = if (e.language=="ja") "Japanese" else "Korean"
                    button("$language · $date · "+e.total+" passages\n"+
                        e.source.take(8)+" → "+e.draft.take(8)) {
                        runWorker({
                            val page=if (readerAnchor) store.page(e,Move.READER)
                            else store.page(e,Move.UNREVIEWED) ?: store.page(e)
                            page to if(readerAnchor && page==null)store.pdfBridge(e) else null
                        }) { (page,bridge) ->
                            if (page!=null) render(page)
                            else if(bridge!=null) showBridge(bridge)
                            else if (readerAnchor) confirm("No translated passages here",
                                "The displayed page or chapter has no matching captured passages in this draft.",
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
        panel.removeAllViews()
        note("Finish this passage",true)
        note(issue.member+" · Part "+(issue.part+1)+" · Passage "+(issue.sequence+1))
        note("No usable wording matched the current rules. Earlier passages are saved.")
        request.prior?.let{prior->
            button("Preceding passage") {
                AlertDialog.Builder(activity).setTitle("Earlier in this draft")
                    .setMessage(prior.original+"\n\n"+prior.english).setPositiveButton("Close",null).show()
            }
        }
        note(if(source.language=="ja")"Japanese" else "Korean",true)
        note(issue.original)
        if(request.required.isNotEmpty())note("Required wording: "+request.required.joinToString(" · "))
        note(if(issue.suggestion.isBlank())"English" else "English · rejected wording, edit before continuing",true)
        val wording=EditText(activity).apply {
            setText(issue.suggestion);minLines=2;hint="Supply the English wording"
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions=android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        panel.addView(wording)
        note("This replaces any rejected correction here only. It won’t change future drafts, your glossary or the review status.")
        button("Use wording and resume draft") {
            val answer=wording.text.toString()
            runWorker({ store.answer(source,answer){closed.get() || Thread.currentThread().isInterrupted} }) {
                toast("Wording saved. Translation queued from the retained checkpoint.")
                dialog.dismiss()
            }
        }
        button("Back without saving") { editions() }
        scroll.scrollTo(0,0)
    }

    private fun openTarget(target:NexusProseDecisions.ReaderTarget){
        val item=target.item
        val handled=runCatching {
            val uri=NexusLibraryProvider.uriForItem(activity,item)
            if(target.textStart<0&&target.pdfPage<0&&target.chapter==null)
                NexusFileOpen.openNative(activity,uri,item.mime,item.displayName,-1L)
            else {
                val intent=android.content.Intent(activity,NexusReaderActivity::class.java)
                    .setDataAndType(uri,item.mime)
                    .putExtra("title",item.displayName)
                    .putExtra("reader_selected_identity",item.sha256)
                    .putExtra("review_text_start",target.textStart)
                    .putExtra("review_pdf_page",target.pdfPage)
                    .putExtra("review_member",target.chapter)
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
        panel.removeAllViews()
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

    private fun render(page: Page) {
        val e = page.edition
        val p = page.passage
        panel.removeAllViews()
        note(page.books.original.displayName,true)
        val language = if (e.language=="ja") "Japanese" else "Korean"
        val scope = if (e.mime=="application/pdf") " · Reflowed EPUB, not a replacement PDF" else ""
        note("$language → English$scope\n"+page.reviewed+" of "+e.total+" passages reviewed")
        if (page.accepted) note("You accepted the captured wording of this exact edition.",true)
        if (!page.current) note("Earlier edition · read only")
        else if (!page.policyMatches) note("Terminology changed. Prepare a fresh draft from the original.")
        else if (page.hasChanges) note("Corrections are saved separately until you prepare a new draft.")
        note(p.member+" · "+(p.part+1)+" / "+e.parts+" · Passage "+(p.sequence+1),true)
        page.pdf?.let(::pdfNote)
        p.paragraph?.let { span->
            note("Paragraph range in UTF-8 bytes\nOriginal "+span.origin.bytes+"–"+(span.sourceEnd.bytes-1)+
                " · Draft "+span.draft.bytes+"–"+(span.draftEnd.bytes-1))
        }
        if(page.ownerProvided)note("You supplied this wording while preparing the draft. Review it in context.")
        page.comparison?.let{proof->
            button("See context · "+proof.compared+" English alternatives compared"){
                AlertDialog.Builder(activity).setTitle("Preceding passage in this draft")
                    .setMessage(proof.prior.original+"\n\n"+proof.prior.english+
                        "\n\nThe offline translator compared possible wordings using this passage. This isn’t a quality check.")
                    .setPositiveButton("Close",null).show()
            }
        }
        note(p.original)
        note(when (p.decision) {
            "reviewed" -> "English · reviewed"
            "needs_revision" -> "English · needs revision"
            "corrected" -> "English · correction saved"
            else -> "English · not yet reviewed"
        },true)
        if (p.pending!=null && page.current) note("In this draft: "+p.english)
        val initial = if (page.current) p.pending ?: p.english else p.english
        val wording = EditText(activity).apply {
            setText(initial); minLines=2
            hint="English passage"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        if (page.canReview) panel.addView(wording) else note(p.english)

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
                } else render(next)
            }
        }
        fun move(step: Move) = unchanged {
            runWorker({ store.page(e,step,page) }) { next ->
                if (next==null) toast(if (step==Move.UNREVIEWED) "Every captured passage was reviewed." else "End of passages.")
                else render(next)
            }
        }

        if (page.canReview) {
            if (p.pending==null) button("Reviewed · next") { unchanged { decide(Action.REVIEW) } }
            button("Save correction") { decide(Action.CORRECT) }
            button("Needs revision") { unchanged { decide(Action.FLAG) } }
            if (page.hasChanges) button("Prepare corrected draft") { unchanged {
                confirm("Apply saved wording?", "Create a separate English draft with all saved corrections. Review that draft before accepting it.", "Queue") { decide(Action.REBUILD) }
            } }
            if (page.canAccept) button("Accept reviewed wording…") { unchanged {
                confirm("Accept this wording?", "Recheck both full files, including any cloud copies in use. This approves the English passages of this edition only, not layout or OCR quality.", "Verify and accept") { decide(Action.ACCEPT) }
            } }
        } else if (page.accepted && page.current) {
            button("Reopen wording review") { decide(Action.REOPEN) }
        }
        button("Previous passage") { move(Move.PREVIOUS) }
        button("Next passage") { move(Move.NEXT) }
        if (page.reviewed<e.total) button("First outstanding passage") { move(Move.UNREVIEWED) }
        fun open(original:Boolean) = unchanged {
            runWorker({store.target(page,original)},::openTarget)
        }
        button("Read original") { open(true) }
        button("Read English draft") { open(false) }
        button("All linked editions") { unchanged { editions() } }
        scroll.scrollTo(0,0)
    }
}
