package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.widget.ImageView
import android.widget.ProgressBar
import org.json.JSONArray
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
    private fun dp(value:Int)=(value*activity.resources.displayMetrics.density+0.5f).toInt()
    private val charcoal=Color.rgb(24,25,28)
    private val silver=Color.rgb(224,226,230)
    private val body=LinearLayout(activity).apply{
        orientation=LinearLayout.VERTICAL
        setPadding(dp(16),dp(10),dp(16),dp(16));setBackgroundColor(charcoal)
    }
    private val bitmaps=ArrayList<Bitmap>()
    private data class Visual(val pixels:IntArray?,val problem:String?)
    private data class ObservationView(val observations:JSONObject?,val issue:String?,val visual:Visual)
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
        dialog.setOnDismissListener{open=false;cancel.cancel();clear();closed()}
        dialog.show()
        job("Checking exact selected original…",{capture()}){original=it;tasks(null)}
    }
    fun dismiss(){if(open)dialog.dismiss()}
    private fun capture()=NexusNativeArtworkProvider.reviewOriginal(activity.applicationContext,uri,name,session.reviewReadBytes,cancel)
    private fun clear(){
        body.removeAllViews()
        bitmaps.forEach{it.recycle()};bitmaps.clear()
        scroll.scrollTo(0,0)
    }
    private fun text(value:String){
        body.addView(TextView(activity).apply{
            text=value;setTextColor(silver);textSize=14f;setTextIsSelectable(true)
            setPadding(0,dp(6),0,dp(6))
        })
    }
    private fun heading(value:String){
        body.addView(TextView(activity).apply{
            text=value;setTextColor(silver);textSize=18f;setTypeface(typeface,Typeface.BOLD)
            setPadding(0,dp(12),0,dp(6))
        })
    }
    private fun button(label:String,action:()->Unit){
        body.addView(Button(activity).apply{text=label;isAllCaps=false;setOnClickListener{if(open)action()}})
    }
    private fun frame(request:JSONObject):Visual{
        return try{
            cancel.throwIfCanceled()
            session.runtime.request(request.toString())
            val pixels=session.runtime.objectFrame(request.toString(),640,420)
            require(pixels.size==640*420){"Native frame extent changed"}
            cancel.throwIfCanceled()
            Visual(pixels,null)
        }catch(e:Exception){
            cancel.throwIfCanceled()
            Visual(null,e.message?:"Native visual evidence unavailable")
        }
    }
    private fun picture(label:String,visual:Visual){
        heading(label)
        val pixels=visual.pixels
        if(pixels==null){text("Native visual evidence unavailable within the current session.");visual.problem?.let{problem->button("Visual evidence details"){details("Visual evidence",problem)}};return}
        val bitmap=Bitmap.createBitmap(pixels,640,420,Bitmap.Config.ARGB_8888)
        bitmaps.add(bitmap)
        body.addView(ImageView(activity).apply{
            setImageBitmap(bitmap);scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription=label
            layoutParams=LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,dp(228))
        })
    }
    private fun scalar(key:String,value:Any?){
        text(NexusNativeReviewPresentation.label(key)+" · "+NexusNativeReviewPresentation.display(value))
        if(key=="probability"){
            NexusNativeReviewPresentation.probability(value)?.let{number->
                body.addView(ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply{
                    max=1000;progress=(number*1000).toInt()
                    contentDescription="Native reported probability "+NexusNativeReviewPresentation.display(value)
                })
            }
        }
    }
    private fun summary(value:JSONObject,keys:List<String>){
        for(key in keys)if(value.has(key)){
            val field=value.opt(key)
            if(field is JSONObject||field is JSONArray)button(NexusNativeReviewPresentation.label(key)+" · "+NexusNativeReviewPresentation.display(field)){
                details(NexusNativeReviewPresentation.label(key),field)
            }else scalar(key,field)
        }
    }
    /** Exact data remains inspectable, with nested fields expanded on demand
     * and a bounded number of views per page. Never dump JSON into the UI. */
    private fun details(title:String,value:Any?){
        val panel=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(12));setBackgroundColor(charcoal)}
        val pageScroll=ScrollView(activity).apply{addView(panel)}
        val window=AlertDialog.Builder(activity).setTitle(title).setView(pageScroll).setNegativeButton("Close",null).create()
        fun render(labelTitle:String,current:Any?,offset:Int,trail:List<Pair<String,Any?>>){
            panel.removeAllViews();pageScroll.scrollTo(0,0)
            fun line(value:String){panel.addView(TextView(activity).apply{text=value;setTextColor(silver);setTextIsSelectable(true);setPadding(0,dp(6),0,dp(6))})}
            fun action(label:String,run:()->Unit){panel.addView(Button(activity).apply{text=label;isAllCaps=false;setOnClickListener{if(open)run()}})}
            if(trail.isNotEmpty())action("Back to parent"){val parent=trail.last();window.setTitle(parent.first);render(parent.first,parent.second,0,trail.dropLast(1))}
            val total=when(current){is JSONObject->current.length();is JSONArray->current.length();else->0}
            if(current !is JSONObject&&current !is JSONArray)line(NexusNativeReviewPresentation.display(current))
            else{
                val keys=if(current is JSONObject)current.keys().asSequence().sorted().toList() else emptyList()
                for(i in offset until minOf(total,offset+20)){
                    val key=if(current is JSONObject)keys[i] else (i+1).toString()
                    val child=if(current is JSONObject)current.opt(key) else (current as JSONArray).opt(i)
                    val label=NexusNativeReviewPresentation.label(key)
                    if(child is JSONObject||child is JSONArray)action(label+" · "+NexusNativeReviewPresentation.display(child)){
                        window.setTitle(label);render(label,child,0,trail+Pair(labelTitle,current))
                    }else line(label+" · "+NexusNativeReviewPresentation.display(child))
                }
                if(offset>0)action("Previous entries"){render(labelTitle,current,maxOf(0,offset-20),trail)}
                if(offset+20<total)action("Next entries"){render(labelTitle,current,offset+20,trail)}
                line("Entries "+(if(total==0)0 else offset+1)+"–"+minOf(total,offset+20)+" of "+total)
            }
        }
        render(title,value,0,emptyList());window.show()
    }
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
        clear();heading(name)
        text(android.text.format.Formatter.formatFileSize(activity,original.bytes))
        button("Original evidence"){details("Original evidence",JSONObject().put("sha256",original.sha256).put("bytes",original.bytes).put("sourceRevision",original.sourceRevision?:JSONObject.NULL))}
        text("Choose a completed native task. Only outputs whose actual source digest and extent match this original can be reviewed.")
        if(page.items.isEmpty())text("No completed tasks in this page.")
        for((index,task) in page.items.withIndex())button(if(task.label==task.id)"Completed task "+(index+1) else task.label){outputs(task)}
        page.next?.let{button("Next task page"){tasks(it)}}
        if(after!=null)button("First task page"){tasks(null)}
        button("Saved owner reviews"){history(Long.MAX_VALUE)}
        button("Retained reinspection tasks"){reinspectionLinks("")}
    }
    private fun outputs(task:NexusNativeRecognitionReview.Task):Unit=job("Restoring exact completed task…",{review.outputs(task,original)}){items->
        clear();text("Actual original-bound outputs")
        if(items.isEmpty())text("No local recognition output matches these exact original bytes.")
        for((index,output) in items.withIndex())button("Result "+(index+1)){subjects(output,0,0)}
        button("Back to retained tasks"){tasks(null)}
    }
    private fun subjects(output:NexusNativeRecognitionReview.Output,reading:Int,after:Long):Unit=job("Reading protected native subject scope…",{review.subjects(output,reading,after)}){page->
        clear();heading("Interpretation "+(reading+1)+" of "+page.readingCount)
        button("Checkpoint evidence"){details("Checkpoint evidence",output.witness)}
        if(page.page.items.isEmpty())text("No observed subject in this interpretation.")
        for(subject in page.page.items)button("Observed region "+(subject.offer.getLong("region")+1)){decision(output,reading,subject)}
        page.page.next?.let{button("Next subjects"){subjects(output,reading,it)}}
        if(after>0)button("First subjects"){subjects(output,reading,0)}
        if(reading>0)button("Previous interpretation"){subjects(output,reading-1,0)}
        if(reading+1<page.readingCount)button("Next interpretation"){subjects(output,reading+1,0)}
        button("Back to outputs"){outputs(output.task)}
    }
    private fun decision(output:NexusNativeRecognitionReview.Output,reading:Int,subject:NexusNativeRecognitionReview.Subject):Unit=
        job("Reading actual native identity decision…",{review.decision(output,reading,subject)}){renderDecision(it)}
    private fun renderDecision(d:NexusNativeRecognitionReview.Decision){
        job("Reading actual subject evidence…",{
            val observation=runCatching{review.observations(d)}
            cancel.throwIfCanceled()
            ObservationView(observation.getOrNull(),observation.exceptionOrNull()?.message,frame(review.subjectView(d)))
        }){view->
            clear()
            picture("Observed region "+(d.subject.offer.getLong("region")+1),view.visual)
            val value=d.value
            if(value==null)text("No retained identity decision for this region.")
            else{
                heading("Identity hypothesis")
                value.optJSONObject("alternateViewReview")?.takeIf{it.optString("scope")=="review-first-not-identity"&&!it.optBoolean("canonicalWrite")}?.let{
                    val basis=when(it.optString("basis")){
                        "geometry-and-reviewed-retrieval"->"alternate viewpoint and reviewed identity evidence"
                        "unscored-reference-and-reviewed-retrieval"->"reference geometry and reviewed evidence; calibrated comparison unavailable"
                        "independent-index-and-reviewed-contrast"->"K07 observed attributes and reviewed visual contrast; no linked Character reference"
                        else->"corroborated alternate viewpoint"
                    }
                    text("Review first · "+it.getString("identity")+" · "+basis+"; identity remains undecided")
                    val hint=it
                    button("Review suggested candidate"){reviewSuggestedCandidate(d,hint)}
                }
                summary(value,listOf("identity","status","complete","knownness","calibration","probability","rankSummary","missing_comparison_knowledge","continuation"))
                button("Decision evidence"){details("Retained decision",value)}
                if((value.optJSONArray("candidates")?.length()?:0)>0)button("Inspect inline candidates"){candidatePage(d,null)}
                val pages=value.optJSONArray("candidatePages")?.length()?:0
                if(pages>0)button("Inspect candidate evidence · "+pages+" pages"){candidatePage(d,0)}
            }
            heading("Observed attributes")
            val observations=view.observations
            if(observations==null){
                text("The exact observation record could not be retrieved.")
                view.issue?.let{issue->button("Observation access details"){details("Observation access",issue)}}
            }else if(observations.length()==0)text("No observation families retained.")
            else for(family in observations.keys().asSequence().sorted()){
                val row=observations.opt(family)
                heading(NexusNativeReviewPresentation.label(family))
                if(row is JSONObject){
                    summary(row,listOf("values","status","visibility","applicability","probability","resolutionState","conflicts"))
                    button("Evidence"){attributeEvidence(d,family,row)}
                }else scalar(family,row)
            }
            button("Teach an attribute from current Knowledge"){chooseTaxonomyTeaching(d)}
            button("Subject provenance"){details("Subject provenance",d.subject.offer)}
            heading("Owner decision")
            text("Local observations only. Canonical and learning authority are not granted.")
            button("Confirm observation"){save(d,"confirm-observation",null)}
            button("Reject observation"){save(d,"reject",null)}
            button("Abstain"){save(d,"abstain",null)}
            button("Review protected correction"){chooseScope(d)}
            button("Back to observed subjects"){subjects(d.output,d.reading,0)}
        }
    }
    private fun attributeEvidence(d:NexusNativeRecognitionReview.Decision,family:String,row:JSONObject){
        val terms=review.observedAttributeTerms(family,row)
        if(terms.isEmpty()){details(NexusNativeReviewPresentation.label(family),row);return}
        clear();heading(NexusNativeReviewPresentation.label(family))
        summary(row,listOf("values","status","visibility","applicability","probability","resolutionState","conflicts"))
        button("Inspect full evidence"){details(NexusNativeReviewPresentation.label(family),row)}
        val shown=NexusNativeRecognitionReview.digest(row)
        for(term in terms){
            button("Confirm $term"){saveAttribute(d,family,term,true,shown)}
            button("Reject $term"){saveAttribute(d,family,term,false,shown)}
        }
        button("Return to decision"){renderDecision(d)}
    }
    private fun saveAttribute(d:NexusNativeRecognitionReview.Decision,family:String,term:String,positive:Boolean,shown:String){
        val event=java.util.UUID.randomUUID().toString();val reviewedAt=System.currentTimeMillis()
        job("Rechecking the selected observed attribute…",{
            val now=capture();require(now==original){"Selected original or source location changed; reopen review"}
            val receipt=review.reviewAttribute(now,d,family,term,positive,shown,event,reviewedAt)
            val id=persist(now,event,receipt)
            val taught=try{retainTeaching(now,review.attributeTeaching(now,d,receipt))}catch(_:Exception){false}
            id to taught
        }){saved->
            clear();text("Selected attribute review saved · local receipt ${saved.first}\n"+
                if(saved.second)"The selected term alone was retained for future recognition learning. No canonical write." else "No canonical write was made.")
            button("Return to decision"){renderDecision(d)}
        }
    }

    private fun chooseTaxonomyTeaching(d:NexusNativeRecognitionReview.Decision){
        clear();heading("Teach this visible region")
        text("Choose an existing K07 subject term, including newly added ones. Teach only what is visible and applicable; leave uncertain details alone.")
        val nameInput=EditText(activity).apply{hint="Tag name, alias or code";setSingleLine(true);setTextColor(silver)}
        body.addView(nameInput)
        button("Find term"){
            val name=nameInput.text.toString().trim();if(name.isBlank())return@button
            val engine=NexusCoreRecognitionNative(activity.applicationContext)
            job("Looking up current signed K07 subject terms…",{
                val ref=(engine.selection() as? com.ailm.android.runtime.CoreOwnerArtworkAnalysis.Selection.Selected)?.ref
                    ?:error("Current E08 recognition edition unavailable")
                val terms=engine.reviewableSubjectTerms(ref,name,cancel,cancel::throwIfCanceled)
                ref to terms
            }){(ref,terms)->
                clear();heading("Choose exact Knowledge term")
                if(terms.isEmpty())text("No active subject term matches. Add it in Identification first if it is new.")
                for(term in terms)button(term.getString("name")+" · "+term.getString("family")+" · "+term.getString("term")){
                    clear();heading(term.getString("name"))
                    text("This is your observation of the selected original region, not a native confidence decision.")
                    button("Present in this visible region"){saveTaxonomyTeaching(d,ref,term,true)}
                    button("Absent from this visible region"){saveTaxonomyTeaching(d,ref,term,false)}
                    button("Back"){chooseTaxonomyTeaching(d)}
                }
                button("Search another term"){chooseTaxonomyTeaching(d)}
                button("Return to decision"){renderDecision(d)}
            }
        }
        button("Return to decision"){renderDecision(d)}
    }
    private fun saveTaxonomyTeaching(d:NexusNativeRecognitionReview.Decision,ref:com.ailm.android.runtime.CoreOwnerArtworkAnalysis.Ref,
                                      shown:JSONObject,positive:Boolean){
        val event=java.util.UUID.randomUUID().toString();val reviewedAt=System.currentTimeMillis()
        job("Rechecking the exact source, subject and current Knowledge term…",{
            val now=NexusNativeArtworkProvider.revalidateReviewOriginal(activity.applicationContext,uri,name,session.reviewReadBytes,original,cancel)
            require(now==original){"Selected source changed; reopen review"}
            val engine=NexusCoreRecognitionNative(activity.applicationContext)
            val term=engine.reviewableSubjectTerms(ref,shown.getString("term"),cancel,cancel::throwIfCanceled)
                .singleOrNull{NexusNativeRecognitionReview.digest(it)==NexusNativeRecognitionReview.digest(shown)}
                ?:error("Current K07 term revision changed; select it again")
            val receipt=review.reviewTaxonomyTerm(now,d,term,positive,event,reviewedAt)
            val id=persist(now,event,receipt)
            val taught=try{retainTeaching(now,review.taxonomyTeaching(now,d,receipt,term))}catch(_:Exception){false}
            id to taught
        }){saved->
            clear();text("Selected term review saved · local receipt ${saved.first}\n"+
                if(saved.second)"The visible-region cue can now teach future recognition. No canonical write." else "No canonical write was made.")
            button("Return to decision"){renderDecision(d)}
        }
    }

    private fun reviewSuggestedCandidate(d:NexusNativeRecognitionReview.Decision,hint:JSONObject):Unit=
        job("Opening exact suggested candidate evidence…",{
            val identity=hint.getString("identity")
            val evidence=hint.optJSONObject("evidence")
            if(evidence!=null){
                require(evidence.getString("field")=="candidates")
                val pages=checkNotNull(d.value?.optJSONArray("candidatePages"))
                val page=(0 until pages.length()).single{pages.getJSONObject(it).getString("resource")==evidence.getString("resource")}
                review.candidates(d,page).single{it.index==evidence.getInt("row")&&it.row.optString("identity")==identity}
            }else review.candidates(d,null).single{it.row.optString("identity")==identity}
        }){candidate->
            clear();heading("Suggested candidate · "+candidate.row.getString("identity"))
            text("Review only. The native identity decision is unchanged.")
            summary(candidate.row,listOf("identity","status","probability","character","alternateViewEvidence","independentIndexEvidence"))
            button("Inspect exact candidate evidence"){details("Candidate evidence",candidate.row)}
            button("Propose "+candidate.row.getString("identity")){save(d,"propose-candidate",candidate)}
            val identity=candidate.row.getString("identity")
            if(identity.matches(Regex("CH[0-9]+")))button("Not this Character · "+identity){save(d,"reject",candidate)}
            button("Back to native decision"){renderDecision(d)}
        }

    private fun candidatePage(d:NexusNativeRecognitionReview.Decision,page:Int?):Unit=
        job("Reading actual retained candidate evidence…",{review.candidates(d,page)}){items->
            clear();text(if(page==null)"Inline candidate evidence" else "Native evidence page ${page+1}")
            if(items.isEmpty())text("No retained candidates on this page.")
            for((index,candidate) in items.withIndex()){
                val row=candidate.row
                val identity=row.opt("identity") as? String
                heading("Candidate "+(index+1))
                summary(row,listOf("identity","status","probability","score","complete","knownness","character","conflicts","evidence","calibration"))
                button("Inspect candidate evidence"){details("Candidate evidence",row)}
                if(!identity.isNullOrBlank()){
                    button("Propose "+identity){save(d,"propose-candidate",candidate)}
                    if(identity.matches(Regex("CH[0-9]+")))button("Not this Character · "+identity){save(d,"reject",candidate)}
                }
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
        clear();heading(NexusNativeReviewPresentation.label(scope.label()));text("Observed region "+(d.subject.offer.getLong("region")+1))
        button("Compare with an actual retained alternative"){alternativeTasks(d,scope,null)}
        button("Request scoped native reinspection"){requestReinspection(d,scope)}
        button("Back to scope"){chooseScope(d)}
    }
    private fun alternativeTasks(d:NexusNativeRecognitionReview.Decision,scope:NexusNativeRecognitionReview.Scope,after:Long?):Unit=
        job("Reading completed native tasks…",{review.tasks(after)}){page->
            clear();text("Choose a completed native task with the same original evidence.")
            for((index,task) in page.items.withIndex())button(if(task.label==task.id)"Completed task "+(index+1) else task.label){alternativeOutputs(d,scope,task)}
            page.next?.let{button("Next task page"){alternativeTasks(d,scope,it)}}
            if(after!=null)button("First task page"){alternativeTasks(d,scope,null)}
            button("Back"){correctionActions(d,scope)}
        }
    private fun alternativeOutputs(d:NexusNativeRecognitionReview.Decision,scope:NexusNativeRecognitionReview.Scope,task:NexusNativeRecognitionReview.Task):Unit=
        job("Recovering actual alternative outputs…",{review.outputs(task,original)}){outputs->
            clear();text("Actual original-bound alternatives")
            for((index,output) in outputs.withIndex())button("Result "+(index+1)){alternativeReading(d,scope,output,0)}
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
        job("Rendering verified retained comparison…",{
            Pair(frame(review.subjectView(value.baseline)),frame(review.alternativeView(value)))
        }){views->
            clear();heading(NexusNativeReviewPresentation.label(value.scope.label()))
            text(if(value.reinspection==null)"Retained alternative" else "Verified scoped reinspection")
            picture("Original observation",views.first)
            val before=value.proof.get("before")
            if(before is JSONObject)summary(before,before.keys().asSequence().sorted().toList()) else scalar("observation",before)
            picture("Alternative observation",views.second)
            val after=value.proof.get("after")
            if(after is JSONObject)summary(after,after.keys().asSequence().sorted().toList()) else scalar("observation",after)
            heading("Protected evidence")
            summary(value.proof.getJSONObject("verification"),listOf("sourceEvidence","unselectedSemanticFields","actualSemanticChanges","protectedFieldsCompared","selectedProjectionsCompared","verifiedActualEvidencePages","newInference","independentAcceptance"))
            button("Comparison certificate"){details("Comparison certificate",value.proof)}
            text("Independent acceptance remains pending. No canonical write or learning grant.")
            for((label,choice) in listOf("Propose verified correction" to "propose-protected-correction",
                "Reject correction" to "reject-protected-correction","Abstain" to "abstain-protected-correction")){
                button(label){saveCorrection(value,choice)}
            }
            button("Back to retained alternatives"){alternativeTasks(value.baseline,value.scope,null)}
        }
    }
    private fun saveCorrection(value:NexusNativeRecognitionReview.Comparison,choice:String){
        val event=java.util.UUID.randomUUID().toString();val reviewedAt=System.currentTimeMillis()
        job("Revalidating original and native correction certificate…",{
            val now=capture();require(now==original){"Selected source changed"}
            val receipt=review.reviewComparison(now,value,choice,event,reviewedAt)
            val id=persist(now,event,receipt)
            val taught=try{retainTeaching(now,review.correctionTeaching(now,value,receipt))}catch(_:Exception){false}
            id to taught
        }){saved->
            clear();text("Protected owner review saved · local receipt ${saved.first}\n"+
                if(saved.second)"Visible attribute correction retained for future recognition learning." else "No canonical write was made.")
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
        for((index,link) in links.withIndex())button("Reinspection "+(index+1)+" · "+NexusNativeReviewPresentation.label(link.getJSONObject("selection").getString("kind"))){reinspectionState(link,"state")}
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
        heading(NexusNativeReviewPresentation.label(status));text("Stage "+task.optLong("stage"))
        button("Task evidence"){details("Retained task",task)}
        state.optJSONObject("checkpoint")?.let{checkpoint->button("Checkpoint evidence"){details("Native checkpoint",checkpoint)}}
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
    private fun retainTeaching(now:NexusNativeRecognitionReview.Original,observations:List<JSONObject>):Boolean{
        if(observations.isEmpty())return false
        val pin=NexusIntegratedExecutables.coreRecognitionPin(activity.applicationContext)?:return false
        if(observations.any{it.getString("namespace")!=pin.namespace||it.getString("revision")!=pin.revision||it.getString("source")!=now.sha256||it.optString("sourceLocation")!=now.sourceKey})return false
        NexusVisualLessonVault.enforceBoundaries(activity.applicationContext,setOf(now.sha256),emptySet(),cancel)
        NexusCreatorPersonalVault.enforceBoundaries(activity.applicationContext,setOf(now.sha256),emptySet(),cancel)
        val ref=com.ailm.android.runtime.CoreOwnerArtworkAnalysis.Ref(
            NexusCorpusProtocol.digest("core-native-e08:"+pin.sha+":"+pin.revision),1L)
        val sourceBound=NexusCoreRecognitionNative(activity.applicationContext).pinReviewedAttributes(observations,cancel)
        com.ailm.android.runtime.StandaloneRuntime.retainNativeE08RegionTeaching(ref,sourceBound)
        return true
    }
    private fun save(d:NexusNativeRecognitionReview.Decision,choice:String,candidate:NexusNativeRecognitionReview.Candidate?){
        val event=java.util.UUID.randomUUID().toString()
        // Generate the event identity once; retries of this operation may
        // never replace an existing receipt with differing reviewed evidence.
        val reviewedAt=System.currentTimeMillis()
        job("Rechecking original and exact native checkpoint…",{
            val now=NexusNativeArtworkProvider.revalidateReviewOriginal(activity.applicationContext,uri,name,session.reviewReadBytes,original,cancel)
            require(now==original){"Selected original or source location changed; reopen review"}
            val receipt=review.review(now,d,choice,candidate,event,reviewedAt)
            val id=persist(now,event,receipt)
            val teaching=try{review.teaching(now,d,receipt)}catch(_:Exception){emptyList()}
            val taught=try{retainTeaching(now,teaching)}catch(_:Exception){false}
            // Independently observed consumer use can inform Creator's
            // evidence priority later, with no change to the review decision,
            // K01/K07 record, or E08 teaching authority.
            runCatching{NexusCreatorRecognitionUse.capture(activity.applicationContext,receipt,teaching,id,cancel)}
            id to taught
        }){saved->
            clear();text("Owner review saved · local receipt ${saved.first}\n"+
                if(saved.second&&choice=="reject")"The exact rejected Character is retained as a contrast for future recognition. No canonical write."
                else if(saved.second)"Selected subject retained for future recognition learning. No canonical write."
                else "No canonical write was made.")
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
            heading(NexusNativeReviewPresentation.label(row.getString("choice")))
            text("Observed region "+(row.getJSONObject("subject").getLong("region")+1))
            button("Inspect saved receipt"){details("Saved review evidence",row)}
        }
        if(rows.size==16)button("Older reviews"){history(rows.last().getLong("localEventRow"))}
        if(before!=Long.MAX_VALUE)button("Newest reviews"){history(Long.MAX_VALUE)}
        button("Back to retained tasks"){tasks(null)}
    }
}
