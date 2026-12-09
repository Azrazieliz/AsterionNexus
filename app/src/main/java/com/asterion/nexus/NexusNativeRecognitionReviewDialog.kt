package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.os.CancellationSignal
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.Executor

/** Real host owner-review route for the selected artwork and trusted E08
 * durable session. No classifier, canonical mutation or automatic training. */
internal class NexusNativeRecognitionReviewDialog(private val activity:Activity,private val worker:Executor,
    private val session:NexusNativeDocumentSession,private val uri:Uri,private val name:String,private val closed:()->Unit){
    private val cancel=CancellationSignal()
    private val body=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(24,12,24,12)}
    private val scroll=ScrollView(activity).apply{addView(body)}
    private val dialog=AlertDialog.Builder(activity).setTitle("Native recognition review").setView(scroll).setNegativeButton("Close",null).create()
    private var open=false
    private lateinit var original:NexusNativeRecognitionReview.Original
    private val review=NexusNativeRecognitionReview(session.inspection.getString("namespace"),session.revision){q->
        cancel.throwIfCanceled()
        val raw=session.runtime.request(q.toString())
        require(raw.length<=8*1024*1024){"Native review reply exceeds host display budget; inspect in native result pane"}
        cancel.throwIfCanceled();JSONObject(raw)
    }
    fun show(){
        open=true
        dialog.setOnDismissListener{open=false;cancel.cancel();closed()}
        dialog.show()
        job("Checking exact selected original…",{capture()}){original=it;tasks(null)}
    }
    fun dismiss(){if(open)dialog.dismiss()}
    private fun capture()=NexusNativeArtworkProvider.reviewOriginal(activity.applicationContext,uri,name,session.reviewReadBytes,cancel)
    private fun clear(){body.removeAllViews();scroll.scrollTo(0,0)}
    private fun text(value:String){body.addView(TextView(activity).apply{text=value;setTextIsSelectable(true);setPadding(4,8,4,8)})}
    private fun button(label:String,action:()->Unit){body.addView(Button(activity).apply{text=label;isAllCaps=false;setOnClickListener{if(open)action()}})}
    private fun <T> job(message:String,action:()->T,retry:Boolean=true,done:(T)->Unit){
        clear();text(message)
        worker.execute{
            val result=runCatching{cancel.throwIfCanceled();action()}
            activity.runOnUiThread{
                if(!open||cancel.isCanceled||activity.isDestroyed)return@runOnUiThread
                result.fold(onSuccess={done(it)},onFailure={
                    clear();text(it.message?:"Native review unavailable")
                    if(retry)button("Retry"){job(message,action,true,done)}
                    else text("Do not resubmit an uncertain native request. Check the retained task journal in the native surface.")
                    if(::original.isInitialized)button("Back to retained tasks"){tasks(null)}
                })
            }
        }
    }
    private fun tasks(after:Long?):Unit=job("Reading retained native tasks…",{review.tasks(after)}){page->
        clear();text("Selected original: $name\nSHA-256: ${original.sha256}\n${original.bytes} bytes")
        text("Choose a completed native task. Only outputs whose actual source digest and extent match this original can be reviewed.")
        if(page.items.isEmpty())text("No completed tasks in this page.")
        for(task in page.items)button(task.label+" · "+task.id){outputs(task)}
        page.next?.let{button("Next task page"){tasks(it)}}
        if(after!=null)button("First task page"){tasks(null)}
        button("Saved owner reviews"){history(Long.MAX_VALUE)}
        button("Retained reinspection tasks"){reinspectionLinks("")}
    }
    private fun outputs(task:NexusNativeRecognitionReview.Task):Unit=job("Restoring exact completed task…",{review.outputs(task,original)}){items->
        clear();text("Actual original-bound outputs")
        if(items.isEmpty())text("No local recognition output matches these exact original bytes.")
        for(output in items)button(output.id){subjects(output,0,0)}
        button("Back to retained tasks"){tasks(null)}
    }
    private fun subjects(output:NexusNativeRecognitionReview.Output,reading:Int,after:Long):Unit=job("Reading protected native subject scope…",{review.subjects(output,reading,after)}){page->
        clear();text("Interpretation ${reading+1} of ${page.readingCount}\nCheckpoint: ${output.witness.getString("checkpoint")}")
        if(page.page.items.isEmpty())text("No observed subject in this interpretation.")
        for(subject in page.page.items)button("Region "+subject.offer.getLong("region")+" · "+subject.offer.getString("subject")){decision(output,reading,subject)}
        page.page.next?.let{button("Next subjects"){subjects(output,reading,it)}}
        if(after>0)button("First subjects"){subjects(output,reading,0)}
        if(reading>0)button("Previous interpretation"){subjects(output,reading-1,0)}
        if(reading+1<page.readingCount)button("Next interpretation"){subjects(output,reading+1,0)}
        button("Back to outputs"){outputs(output.task)}
    }
    private fun decision(output:NexusNativeRecognitionReview.Output,reading:Int,subject:NexusNativeRecognitionReview.Subject):Unit=
        job("Reading actual native identity decision…",{review.decision(output,reading,subject)}){renderDecision(it)}
    private fun renderDecision(d:NexusNativeRecognitionReview.Decision){
        clear();text(d.subject.offer.toString(2))
        val value=d.value
        if(value==null)text("No actual identity decision for this region.")
        else{
            val summary=JSONObject()
            for(key in listOf("identity","status","complete","knownness","calibration","taxonomyRevision","missing_comparison_knowledge","continuation"))
                if(value.has(key))summary.put(key,value.get(key))
            text("Native result (not canonical)\n"+summary.toString(2))
            if((value.optJSONArray("candidates")?.length()?:0)>0)button("Inspect inline candidates"){candidatePage(d,null)}
            val pages=value.optJSONArray("candidatePages")?.length()?:0
            if(pages>0)button("Inspect actual candidate evidence ($pages pages)"){candidatePage(d,0)}
        }
        text("These actions save local owner evidence only. They do not assign canonical tags, approve Knowledge, move originals or authorize learning.")
        button("Confirm observation"){save(d,"confirm-observation",null)}
        button("Reject observation"){save(d,"reject",null)}
        button("Abstain"){save(d,"abstain",null)}
        button("Review protected correction"){chooseScope(d)}
        button("Back to observed subjects"){subjects(d.output,d.reading,0)}
    }
    private fun candidatePage(d:NexusNativeRecognitionReview.Decision,page:Int?):Unit=
        job("Reading actual retained candidate evidence…",{review.candidates(d,page)}){items->
            clear();text(if(page==null)"Inline candidate evidence" else "Native evidence page ${page+1}")
            for(candidate in items){
                val row=candidate.row
                val identity=row.opt("identity") as? String
                // The exact row remains accessible in the native pane when
                // its extent is not suitable for this Android review surface.
                val displayed=row.toString(2)
                if(displayed.length<=32768){
                    text(displayed)
                    if(!identity.isNullOrBlank())button("Propose "+identity){save(d,"propose-candidate",candidate)}
                }else text("Candidate evidence exceeds this review display extent. Inspect its actual resource in the native result pane.")
            }
            val total=d.value?.optJSONArray("candidatePages")?.length()?:0
            if(page!=null&&page>0)button("Previous evidence page"){candidatePage(d,page-1)}
            if(page!=null&&page+1<total)button("Next evidence page"){candidatePage(d,page+1)}
            button("Back to native decision"){renderDecision(d)}
        }
    private fun chooseScope(d:NexusNativeRecognitionReview.Decision){
        clear();text("Select exactly which observed region, identity hypothesis or observation family may change.")
        val choices=ArrayList<NexusNativeRecognitionReview.Scope>()
        choices.add(NexusNativeRecognitionReview.Scope("region"))
        if(d.subject.offer.getBoolean("hasDecision"))choices.add(NexusNativeRecognitionReview.Scope("hypothesis"))
        val families=d.subject.offer.getJSONArray("families")
        for(i in 0 until families.length())choices.add(NexusNativeRecognitionReview.Scope("attribute",families.getString(i)))
        for(scope in choices)button(scope.label()){correctionActions(d,scope)}
        button("Back"){renderDecision(d)}
    }
    private fun correctionActions(d:NexusNativeRecognitionReview.Decision,scope:NexusNativeRecognitionReview.Scope){
        clear();text("Protected scope: "+scope.label()+"\nSubject: "+d.subject.offer.getString("subject"))
        button("Compare with an actual retained alternative"){alternativeTasks(d,scope,null)}
        button("Request scoped native reinspection"){requestReinspection(d,scope)}
        button("Back to scope"){chooseScope(d)}
    }
    private fun alternativeTasks(d:NexusNativeRecognitionReview.Decision,scope:NexusNativeRecognitionReview.Scope,after:Long?):Unit=
        job("Reading completed native tasks…",{review.tasks(after)}){page->
            clear();text("Choose a completed native task with the same original evidence.")
            for(task in page.items)button(task.label+" · "+task.id){alternativeOutputs(d,scope,task)}
            page.next?.let{button("Next task page"){alternativeTasks(d,scope,it)}}
            if(after!=null)button("First task page"){alternativeTasks(d,scope,null)}
            button("Back"){correctionActions(d,scope)}
        }
    private fun alternativeOutputs(d:NexusNativeRecognitionReview.Decision,scope:NexusNativeRecognitionReview.Scope,task:NexusNativeRecognitionReview.Task):Unit=
        job("Recovering actual alternative outputs…",{review.outputs(task,original)}){outputs->
            clear();text("Actual original-bound alternatives")
            for(output in outputs)button(output.id){alternativeReading(d,scope,output,0)}
            if(outputs.isEmpty())text("No matching original-bound result.")
            button("Back to tasks"){alternativeTasks(d,scope,null)}
        }
    private fun alternativeReading(d:NexusNativeRecognitionReview.Decision,scope:NexusNativeRecognitionReview.Scope,
                                   output:NexusNativeRecognitionReview.Output,reading:Int):Unit=
        job("Reading native alternative interpretation…",{review.subjects(output,reading,0)}){result->
            clear();text("Alternative interpretation ${reading+1} of ${result.readingCount}")
            if(output.id!=d.output.id||reading!=d.reading)button("Verify actual protected comparison"){
                job("Comparing exact native semantic evidence…",{review.compare(original,d,scope,output,reading)}){renderComparison(it)}
            }
            if(reading>0)button("Previous interpretation"){alternativeReading(d,scope,output,reading-1)}
            if(reading+1<result.readingCount)button("Next interpretation"){alternativeReading(d,scope,output,reading+1)}
            button("Back to outputs"){alternativeOutputs(d,scope,output.task)}
        }
    private fun renderComparison(value:NexusNativeRecognitionReview.Comparison){
        clear()
        text("Actual native protected correction · "+value.scope.label())
        text(if(value.reinspection==null)"Retained alternative comparison; no new inference established." else "Verified scoped native reinspection checkpoint.")
        text("Original observation\n"+value.proof.get("before").toString())
        text("Alternative observation\n"+value.proof.get("after").toString())
        text("Native verification\n"+value.proof.getJSONObject("verification").toString(2))
        text("A local correction proposal is not signed native acceptance, a canonical tag or learning permission.")
        for((label,choice) in listOf("Propose verified correction" to "propose-protected-correction",
            "Reject correction" to "reject-protected-correction","Abstain" to "abstain-protected-correction")){
            button(label){saveCorrection(value,choice)}
        }
        button("Back to retained alternatives"){alternativeTasks(value.baseline,value.scope,null)}
    }
    private fun saveCorrection(value:NexusNativeRecognitionReview.Comparison,choice:String){
        val event=java.util.UUID.randomUUID().toString();val reviewedAt=System.currentTimeMillis()
        job("Revalidating original and native correction certificate…",{
            val now=capture();require(now==original){"Selected source changed"}
            val receipt=review.reviewComparison(now,value,choice,event,reviewedAt)
            persist(now,event,receipt)
        }){id->
            clear();text("Protected owner review saved · local receipt $id\nNo canonical write was made.")
            button("Inspect saved reviews"){history(Long.MAX_VALUE)}
            button("Back to correction"){renderComparison(value)}
        }
    }
    private fun requestReinspection(d:NexusNativeRecognitionReview.Decision,scope:NexusNativeRecognitionReview.Scope){
        clear();text("Native reinspection preserves the original checkpoint and accepts only the selected scope.")
        val field=EditText(activity).apply{
            hint="Describe exactly what should be reconsidered"
            filters=arrayOf(android.text.InputFilter.LengthFilter(8192));minLines=3
        }
        body.addView(field)
        button("Authorize native reinspection"){
            val instruction=field.text.toString().trim()
            if(instruction.isBlank()){field.error="Enter an explicit instruction";return@button}
            AlertDialog.Builder(activity).setTitle("Submit exact scoped native task?")
                .setMessage("Uses the authorized native resource budget and current original evidence. No canonical write or learning grant is issued.")
                .setNegativeButton("Cancel",null).setPositiveButton("Submit"){_,_->
                    job("Submitting actual native reinspection…",{
                        val now=capture();require(now==original){"Original or location changed"}
                        val link=review.reinspect(now,d,scope,instruction)
                        // Persist the actual returned locator; never fabricate
                        // a task ID or replay an ambiguous submission.
                        NexusRegistry(activity.applicationContext).retainNativeReinspection(link.toString())
                        link
                    },retry=false){link->reinspectionState(link,"state")}
                }.show()
        }
        button("Back"){correctionActions(d,scope)}
    }
    private fun reinspectionLinks(after:String):Unit=job("Reading retained native task locators…",{
        NexusRegistry(activity.applicationContext).nativeReinspectionLinks(original.sourceKey,original.sha256,original.bytes,
            session.inspection.getString("namespace"),session.revision,after,16).map{JSONObject(it)}
    }){links->
        clear();text("Exact-source reinspection tasks. Execution status is read from the native journal.")
        if(links.isEmpty())text("No retained task locators. An interrupted submission can still be inspected in the native task journal.")
        for(link in links)button(link.getString("task")+" · "+link.getJSONObject("selection").getString("kind")){reinspectionState(link,"state")}
        if(links.size==16)button("Next page"){reinspectionLinks(links.last().getString("task"))}
        if(after.isNotEmpty())button("First page"){reinspectionLinks("")}
        button("Back to retained tasks"){tasks(null)}
    }
    private fun reinspectionState(link:JSONObject,operation:String):Unit=job("Reading or advancing exact native task…",{
        require(link.getString("sourceKey")==original.sourceKey&&link.getString("sha256")==original.sha256&&link.getLong("bytes")==original.bytes)
        // New work requires current original authority. Inspection, pause and
        // cancellation do not reopen source bytes.
        if(operation in setOf("run","recover","resume"))require(capture()==original){"Original changed or is no longer authorized"}
        review.taskState(link,operation)
    },retry=operation=="state"){state->
        clear();val task=state.getJSONObject("task");val status=task.getString("status")
        text("Native task "+task.getString("id")+"\n"+status+" · stage "+task.optLong("stage"))
        state.optJSONObject("checkpoint")?.let{text(it.toString(2))}
        when(status){
            "completed"->button("Inspect completed native outputs"){outputs(NexusNativeRecognitionReview.Task(task.getString("id"),"Scoped reinspection"))}
            "queued"->button("Execute next authorized stage"){reinspectionState(link,"run")}
            "paused"->button("Resume exact task"){reinspectionState(link,"resume")}
            "running"->button("Recover interrupted task"){reinspectionState(link,"recover")}
        }
        if(status !in setOf("completed","cancelled","failed","invalidated")){
            button("Pause"){reinspectionState(link,"pause")}
            button("Cancel task"){
                AlertDialog.Builder(activity).setTitle("Cancel exact native task?").setNegativeButton("Keep",null)
                    .setPositiveButton("Cancel task"){_,_->reinspectionState(link,"cancel")}.show()
            }
        }
        button("Refresh native state"){reinspectionState(link,"state")}
        button("Back to saved task locators"){reinspectionLinks("")}
    }
    private fun persist(now:NexusNativeRecognitionReview.Original,event:String,receipt:JSONObject):Long{
        cancel.throwIfCanceled()
        val location=checkNotNull(now.location)
        val row=NexusRegistry(activity.applicationContext).appendNativeRecognitionReview(event,now.sourceKey,now.sha256,now.bytes,
            location.kind,location.scope,location.identity,now.sourceRevision?:"",receipt.toString())
        // A dispatch failure does not invalidate a committed owner review.
        // Subsequent inventory reads use the durable proof frontier.
        NexusCorpusInventory.reviewEvidenceChanged(activity.applicationContext,location.kind,location.scope)
        return row
    }
    private fun save(d:NexusNativeRecognitionReview.Decision,choice:String,candidate:NexusNativeRecognitionReview.Candidate?){
        val event=java.util.UUID.randomUUID().toString()
        // Generate the event identity once; retries of this operation may
        // never replace an existing receipt with differing reviewed evidence.
        val reviewedAt=System.currentTimeMillis()
        job("Rechecking original and exact native checkpoint…",{
            val now=capture();require(now==original){"Selected original or source location changed; reopen review"}
            val receipt=review.review(now,d,choice,candidate,event,reviewedAt)
            persist(now,event,receipt)
        }){id->
            clear();text("Owner review saved · local receipt $id\nNo canonical write or learning grant was issued.")
            button("Return to decision"){renderDecision(d)}
            button("View saved reviews"){history(Long.MAX_VALUE)}
        }
    }
    private fun history(before:Long):Unit=job("Reading saved exact-source owner reviews…",{
        NexusRegistry(activity.applicationContext).nativeRecognitionReviews(original.sourceKey,original.legacyKey,original.sha256,original.bytes,before,16).map{JSONObject(it)}
    }){rows->
        clear();text("Retained local owner evidence for this exact source and content. Historical decisions are not canonical claims.")
        if(rows.isEmpty())text("No saved reviews in this page.")
        rows.forEach{row->
            text("Review "+row.getLong("localEventRow")+" · "+row.getString("choice")+"\nRevision "+row.getString("revision")+
                "\nSubject "+row.getJSONObject("subject").getString("subject"))
            button("Inspect saved receipt"){clear();text(row.toString(2));button("Back to saved reviews"){history(before)}}
        }
        if(rows.size==16)button("Older reviews"){history(rows.last().getLong("localEventRow"))}
        if(before!=Long.MAX_VALUE)button("Newest reviews"){history(Long.MAX_VALUE)}
        button("Back to retained tasks"){tasks(null)}
    }
}
