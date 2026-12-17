package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.abs

/** Prospective, reference-based fidelity evaluation. Never sends the reference,
 * an error, a case or a selection result to the acquisition machinery. */
internal object NexusImageComparison {
    private val store=NexusIntegratedExecutables
    private val p=NexusCorpusProtocol
    val dimensions=listOf("red","green","blue","alpha","horizontalEdges","verticalEdges","worstPixel")
    private fun JSONArray.rows()=(0 until length()).map{getJSONObject(it)}
    private fun JSONArray.texts()=(0 until length()).map{getString(it)}
    private fun normalized(s:String)=s.trim().lowercase().replace(Regex("\\s+")," ")
    private fun keys(row:JSONObject)=listOf(row.getString("sha256"),p.digest(row.getString("rgba")),p.digest(normalized(row.getString("brief"))))
    fun preserve(spec:JSONObject){
        val cases=spec.getJSONArray("cases")
        val used=spec.optJSONArray("used")?.texts()?.toMutableSet()?:mutableSetOf<String>()
        // All measured examples remain regression obligations, even when
        // a failed trial is archived. Never recycle an older unfamiliar case
        // or silently discard a protected scene to make room for a new one.
        for(row in cases.rows()){
            used.addAll(keys(row))
            if(row.getString("purpose")!="diagnostic")row.put("purpose","preserve")
        }
        spec.put("used",JSONArray(used.toList())).put("protectedCases",cases.length()).put("automatic",false)
    }
    fun reserve(c:Context,profile:String,brief:String,preserve:Boolean,uri:Uri,signal:CancellationSignal,diagnostic:Boolean=false):JSONObject{
        val baseline=checkNotNull(store.current(c,profile,signal)){"Learn a baseline first"}
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        val grid=if(diagnostic)null else NexusCanvasCapacity.inspect(c,baseline.binding,signal)
        val file=NexusRasterSurvey.capture(c,uri,signal,beforeRetain={part->
            BitmapFactory.decodeFile(part.path,bounds)
            require(bounds.outMimeType=="image/png"){"Choose the original PNG."}
            NexusCanvasCapacity.pixels(bounds.outWidth,bounds.outHeight)
            if(grid!=null)NexusCanvasCapacity.Plan(grid,bounds.outWidth,bounds.outHeight,false)
                .admit(c.noBackupFilesDir,0L,singleCopy=true)
        })
        val row=NexusVisualKnowledge.retainedProjection(c,file.nameWithoutExtension,signal)
        row.put("width",bounds.outWidth).put("height",bounds.outHeight)
        if(grid!=null)row.put(NexusCanvasComparisonPlan.KEY,NexusCanvasComparisonPlan.price(
            row.getString("sha256"),grid,bounds.outWidth,bounds.outHeight))
        val goal=NexusSceneGoals.parse(brief)
        val instruction=goal.getString("text")
        require(p.utf8(instruction).size<=46&&p.utf8(brief).size<=2048)
        if(goal.getJSONArray("parts").length()>0)row.put("sceneBrief",brief)
        row.put("brief",instruction.trim()).put("purpose",if(diagnostic)"diagnostic" else if(preserve)"preserve" else "novel")
        require(row.getString("rgba").chunked(8).all{it.endsWith("ff")}){"Opaque references required"}
        // The signed study may have arrived first in a different profile.
        // Capture, verify and project outside the lease. Only the exact file
        // hash crosses into custody, never the projected pixels or brief.
        val original=file.nameWithoutExtension
        require(original==row.getString("sha256"))
        return NexusLessonCustody.enroll(c,signal){
            val held=setOf(original)
            NexusCreatorPersonalVault.enforceBoundaries(c,emptySet(),held,signal)
            NexusVisualLessonVault.enforceBoundaries(c,emptySet(),held,signal)
            store.updateImageReview(c,profile,baseline.binding.sha){spec->
                val cases=spec.getJSONArray("cases")
                require(!spec.optBoolean("automatic")){"The comparison is already frozen"}
                val used=spec.optJSONArray("used")?.texts()?.toSet().orEmpty()
                require(keys(row).none{it in used}){"Previously measured references and instructions cannot be reserved as new works"}
                require(cases.rows().none{it.getString("sha256")==row.getString("sha256")||
                    it.getString("rgba")==row.getString("rgba")||normalized(it.getString("brief"))==normalized(instruction)}){"Duplicate comparison case"}
                cases.put(row)
                NexusComparisonRecord.admit(spec,profile)
                signal.throwIfCanceled()
            }
        }
    }
    fun configure(c:Context,profile:String,spec:JSONObject,freeze:Boolean,approveCanvases:Boolean=false)=store.updateImageReview(c,profile,spec.getString("baseline")){current->
        require(p.digest(spec)==p.digest(current))
        val cases=current.getJSONArray("cases")
        if(freeze){
            require(approveCanvases||NexusCanvasComparisonPlan.total(current).cases==0){
                "Review the original-size comparison allowance first."
            }
            require(cases.rows().count{it.getString("purpose")=="diagnostic"}!=1){"Reserve either zero or at least two separate diagnostic works"}
            require(cases.rows().count{it.getString("purpose")=="preserve"}>=2&&cases.rows().count{it.getString("purpose")=="novel"}>=2)
        }else if(!current.optBoolean("automatic")&&cases.length()>current.optInt("protectedCases")){
            cases.remove(cases.length()-1)
        }
        current.put("automatic",freeze)
    }

    private fun provenance(row:JSONObject):Set<String> = (row.getJSONArray("lineage").texts()+
        listOf("sha256","source","identity","work").map{row.getString(it)}).toSet()
    private fun independent(before:JSONObject,after:JSONObject,cases:List<JSONObject>,qualifiedDependencies:Boolean=false){
        require(after.getString("parent")==before.getString("checkpoint")){"Direct cumulative parent required"}
        val embedded=before.optString("schema") in setOf("nexus.embedded-learning-origin/1","nexus.embedded-learning-origin/2")
        require(!embedded||qualifiedDependencies){"Recovered provenance needs independently qualified completed-output evidence"}
        require(after.getString("resolver")==before.optString("resolver")||qualifiedDependencies){"The request interpreter changed without matched independent qualification"}
        val excluded=mutableSetOf<String>()
        val briefs=mutableSetOf<String>()
        val roots=after.getJSONArray("roots").texts().toSet()
        require(roots.containsAll(before.getJSONArray("roots").texts())){"Acquisition lineage is incomplete"}
        excluded.addAll(before.getJSONArray("roots").texts())
        for(edition in if(embedded)listOf(after)else listOf(before,after)){
            val raw=edition.getString("scope")
            require(p.digest(raw)==edition.getString("approval"))
            val scope=JSONObject(raw)
            for(row in scope.getJSONArray("selection").rows())excluded.addAll(provenance(row))
            excluded.addAll(edition.getJSONArray("roots").texts())
            excluded.addAll(edition.getJSONArray("resolverRoots").texts())
            briefs.add(normalized(edition.getString("brief")))
            briefs.addAll(edition.getJSONArray("previousBriefs").texts().map(::normalized))
            excluded.addAll(edition.getJSONArray("previousSources").texts())
        }
        val held=JSONObject(after.getString("scope")).getJSONArray("heldOut").rows().associateBy{it.getString("sha256")}
        val known=mutableSetOf<String>()
        val development=mutableSetOf<String>()
        val acceptance=mutableSetOf<String>()
        for(case in cases){
            val ref=checkNotNull(held[case.getString("sha256")]){"Comparison original missing from the approved held-out roster"}
            val lineage=provenance(ref)
            require(lineage.intersect(excluded).isEmpty()){"Evaluation overlaps acquisition evidence or its lineage"}
            require(ref.getString("work") !in known&&ref.getString("sha256") !in known){"Comparison cases must represent distinct works"}
            known.addAll(lineage)
            if(case.getString("purpose")=="diagnostic")development.addAll(lineage) else acceptance.addAll(lineage)
            require(development.intersect(acceptance).isEmpty()){"Diagnostic works share lineage with activation cases"}
            require(normalized(case.getString("brief")) !in briefs){"An evaluation instruction was used for acquisition"}
        }
    }

    internal class Completed(val sha:String,val width:Int,val height:Int,val pixels:IntArray,
                             val originalPreview:Bitmap?=null){
        fun artPreviewCaption():String?{
            val preview=originalPreview?:return null
            return if(preview.width==width&&preview.height==height)
                "$width × $height · Verified output"
            else "$width × $height output · Reduced picture preview"
        }
    }

    private fun freeOutputMemory():Long=Runtime.getRuntime().let{
        (it.maxMemory()-(it.totalMemory()-it.freeMemory())).coerceAtLeast(0L)
    }
    internal fun complete(native:NativePackage,pin:NexusPrivateReviewSource.Binding,instruction:String,
                          seed:String,knowledge:JSONArray=JSONArray()):Completed=
        completeRaster(native,pin,instruction,seed,knowledge,previewOriginal=false)

    internal fun completeForArt(native:NativePackage,pin:NexusPrivateReviewSource.Binding,
                                instruction:String,seed:String):Completed=
        completeRaster(native,pin,instruction,seed,JSONArray(),previewOriginal=true)

    private fun completeRaster(native:NativePackage,pin:NexusPrivateReviewSource.Binding,
                               instruction:String,seed:String,knowledge:JSONArray,previewOriginal:Boolean):Completed{
        val rng=JSONArray((0 until 32).map{seed.substring(it*2,it*2+2).toInt(16)})
        val inputs=JSONObject().put("instruction",instruction).put("revision",pin.revision).put("seed",rng)
        if(knowledge.length()>0)inputs.put("visualKnowledge",knowledge)
        val q=JSONObject().put("method","nativeInvoke").put("operation","produce/image")
            .put("revision",pin.revision).put("seed",rng).put("inputs",inputs)
        val raw=native.request(q.toString())
        require(raw.length.toLong()*16L<=freeOutputMemory()){"Insufficient working memory to inspect this production response"}
        val reply=JSONObject(raw)
        require(reply.getString("revision")==pin.revision&&reply.getString("namespace")==pin.namespace)
        val artifact=reply.getJSONObject("result").getJSONArray("artifacts").rows().single()
        require(artifact.getString("mime")=="image/png")
        val bytes=artifact.optJSONObject("bytes")?.getJSONArray("nativeBytes")?:artifact.getJSONArray("bytes")
        require(bytes.length()>0&&bytes.length().toLong()<=freeOutputMemory()/4){"Insufficient room to reopen the signed PNG"}
        val png=ByteArray(bytes.length()){i->
            val value=bytes.get(i)
            require((value is Int||value is Long)&&(value as Number).toLong() in 0L..255L)
            (value as Number).toByte()
        }
        return decodeVerifiedOutput(png,artifact.getString("sha256"),previewOriginal)
    }

    /** Decode only the verified payload handed off by the pinned producer.
     * This bounded byte-input seam neither opens nor publishes a result, and
     * the digest cannot be substituted by a metadata or grid image check. */
    internal fun decodeVerifiedOutput(png:ByteArray,expectedSha:String,previewOriginal:Boolean):Completed{
        val sha=p.hex(MessageDigest.getInstance("SHA-256").digest(png))
        require(sha==expectedSha){"The verified output changed"}
        val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(png,0,png.size,options)
        require(options.outMimeType=="image/png"){"The verified output is not a PNG"}
        require(options.outWidth>=2&&options.outHeight>=2&&
            options.outWidth.toLong()*options.outHeight<=freeOutputMemory()/16){
            "Insufficient working memory for this decoded image"
        }
        val bitmap=checkNotNull(BitmapFactory.decodeByteArray(png,0,png.size))
        var originalPreview:Bitmap?=null
        try{
            val values=IntArray(1024)
            val small=Bitmap.createScaledBitmap(bitmap,32,32,true)
            try{small.getPixels(values,0,32,0,0,32,32)}finally{if(small!==bitmap)small.recycle()}
            // Preference display derives directly from the verified PNG,
            // never from the square measurement above. Independent
            // evaluation takes no additional display allocation.
            if(previewOriginal){
                val fit=NexusArtPreviewExtent.fit(bitmap.width,bitmap.height,
                    NexusDecodeBudget.region().perDecodePixels/2)
                if(fit!=null){
                    originalPreview=try{
                        Bitmap.createScaledBitmap(bitmap,fit.width,fit.height,true)
                    }catch(_:OutOfMemoryError){null}
                }
            }
            return Completed(sha,options.outWidth,options.outHeight,values,originalPreview)
        }finally{if(originalPreview!==bitmap)bitmap.recycle()}
    }
    private fun render(native:NativePackage,pin:NexusPrivateReviewSource.Binding,case:JSONObject,seed:String,knowledge:JSONArray):JSONObject{
        val image=complete(native,pin,case.getString("brief"),seed,knowledge)
        return JSONObject().put("outputSha256",image.sha).put("width",image.width).put("height",image.height)
            .put("absoluteErrors",errors(image.pixels,case.getString("rgba")))
            .apply{if(case.has(NexusCanvasComparisonPlan.KEY))put("revision",pin.revision)}
    }
    fun errors(values:IntArray,target:String):JSONObject{
        val error=LongArray(dimensions.size)
        val last=IntArray(1024*3)
        for(i in values.indices){
            var peak=0
            for(ch in 0..3){
                val offset=8*i+2*ch
                val delta=((values[i] ushr intArrayOf(16,8,0,24)[ch]) and 255)-target.substring(offset,offset+2).toInt(16)
                error[ch]=error[ch]+abs(delta)
                peak=maxOf(peak,abs(delta))
                if(ch<3){
                    val k=i*3+ch
                    if(i%32>0)error[4]=error[4]+abs(delta-last[k-3])
                    if(i>=32)error[5]=error[5]+abs(delta-last[k-96])
                    last[k]=delta
                }
            }
            error[6]=maxOf(error[6],peak.toLong())
        }
        return JSONObject().apply{dimensions.forEachIndexed{i,name->put(name,error[i])}}
    }

    fun assess(spec:JSONObject,report:JSONObject):JSONObject{
        val cases=spec.getJSONArray("cases").rows().filter{it.getString("purpose")!="diagnostic"}
        val measured=report.getJSONArray("measurements")
        require(cases.size>=4&&measured.length()==Math.multiplyExact(cases.size,2))
        require(cases.map{it.getString("sha256")}.distinct().size==cases.size)
        val migration=report.optJSONObject("capacityMigration")
        val wins=JSONObject()
        var regression:String?=null
        var uncertain=false
        val seen=mutableMapOf<String,Set<String>>()
        for((i,m) in measured.rows().withIndex()){
            val case=cases[i/2]
            val id=case.getString("sha256")
            require(m.getString("case")==id&&m.getString("purpose")==case.getString("purpose")&&
                m.getString("seed")==p.digest("nexus.image-fidelity/1/"+id+"/"+(i%2)))
            val strong=mutableSetOf<String>()
            val a=m.getJSONObject("before")
            val z=m.getJSONObject("after")
            require(migration?.optString("schema")=="asterion.visual-grid-growth/1"||
                a.getInt("width")==z.getInt("width")&&a.getInt("height")==z.getInt("height"))
            require(a.has("canvas")==case.has("width")&&z.has("canvas")==case.has("width"))
            if(a.has("canvas")||z.has("canvas")){
                NexusCanvasComparisonPlan.checkArm(case,a)
                NexusCanvasComparisonPlan.checkArm(case,z)
                val prior=a.getJSONObject("canvas");val next=z.getJSONObject("canvas")
                require(prior.getInt("width")==next.getInt("width")&&prior.getInt("height")==next.getInt("height"))
                val left=prior.getJSONObject("scene")
                val right=next.getJSONObject("scene")
                val change=NexusSceneGoals.changes(left,right)
                m.put("sceneChanges",change)
                for(k in change.getJSONArray("gains").texts()){
                    if(k.substringBefore('/') in setOf("relation","shape","absent")&&
                        right.getJSONObject("errors").getDouble(k)<=0.025)strong.add(k)
                }
                if(change.getJSONArray("losses").length()>0&&regression==null)
                    regression="Scene constraint or integrity loss "+change.getJSONArray("losses")
                if(right.getJSONArray("ambiguous").length()>0||right.getJSONObject("errors").let{e->
                    e.keys().asSequence().any{(it.startsWith("absent/")||it.startsWith("relation/")||it.startsWith("shape/"))&&e.getDouble(it)>0.025}
                })uncertain=true
                for(d in NexusCanvasFidelity.dimensions){
                    val old=prior.getJSONObject("errors").getLong(d)
                    val updated=next.getJSONObject("errors").getLong(d)
                    if(updated-old>old/500&&regression==null)regression=d+" worsened on "+m.getString("case").take(12)
                }
            }
            for(d in dimensions){
                val delta=a.getJSONObject("absoluteErrors").getLong(d)-z.getJSONObject("absoluteErrors").getLong(d)
                if(delta< -maxOf(8L,a.getJSONObject("absoluteErrors").getLong(d)/500)&&regression==null)regression=d+" worsened on "+m.getString("case").take(12)
                if(d in dimensions.take(3)&&delta>=1024)strong.add(d)
            }
            if(m.getString("purpose")=="novel"){
                if(i%2==0)seen[id]=strong else{
                    val common=seen.getValue(id).intersect(strong)
                    if(common.isNotEmpty())wins.put(id,JSONArray(common.sorted()))
                }
            }
        }
        return JSONObject().put("wins",wins).put("uncertain",uncertain).put("regression",regression?:"")
    }

    fun monitor(c:Context,pin:NexusPrivateReviewSource.Binding,suite:JSONObject,report:JSONObject,signal:CancellationSignal,
                progress:NexusCampaignMeasures?=null):JSONObject{
        val replay=NexusComparisonRecord.measurements(report)
        val cases=suite.getJSONArray("cases").rows().filter{it.getString("purpose")!="diagnostic"}
        val measured=replay.getJSONArray("measurements").rows()
        progress?.start(suite,Math.addExact(measured.size,Math.multiplyExact(2,cases.count{it.has("width")})))
        var changed=0
        val selected=NexusJointActivation.development(c,pin.profile,suite,"after")
        val knowledge=NexusVisualKnowledge.production(c,pin.profile,selected,signal)
        NexusVisualKnowledge.read(c,pin,signal){native->
            for((i,row) in measured.withIndex()){
                signal.throwIfCanceled()
                val case=cases[i/2]
                val seed=row.getString("seed")
                val observed=progress?.observe("after","raster",pin,case,seed){
                    render(native,pin,case,seed,knowledge)
                }?:render(native,pin,case,seed,knowledge)
                row.put("before",row.getJSONObject("after")).put("after",observed)
            }
        }
        for((i,row) in measured.withIndex()){
            signal.throwIfCanceled()
            val case=cases[i/2]
            val now=row.getJSONObject("after");val old=row.getJSONObject("before")
            if(case.has("width")){
                val seed=row.getString("seed")
                val canvas=progress?.observe("after","canvas",pin,case,seed){
                    NexusCanvasFidelity.run(c,pin,case,seed,signal,true,selected)
                }?:NexusCanvasFidelity.run(c,pin,case,seed,signal,true,selected)
                now.put("canvas",canvas)
            }
            if(now.getString("outputSha256")!=old.getString("outputSha256")||
                now.optJSONObject("canvas")?.getString("rgbaSha256")!=old.optJSONObject("canvas")?.getString("rgbaSha256"))changed++
        }
        progress?.complete()
        val evaluation=assess(suite,replay)
        val reason=evaluation.getString("regression")
        val summary=when{
            reason.isNotEmpty()->"Replay regression · "+reason+". Review the retained baseline "+report.getString("baseline").take(12)
            evaluation.getBoolean("uncertain")->"Replay has unresolved visual constraints."
            else->"No measured regression on replay."
        }
        return evaluation.put("revision",pin.revision).put("changed",changed).put("time",System.currentTimeMillis())
            .put("summary","$summary $changed paired outputs changed.")
    }
    fun evaluate(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                 expectedCertificate:String?=null,progress:NexusCampaignMeasures?=null):JSONObject{
        val row=store.evidence(c,pin)
        val baseline=row.getString("baselineSha256")
        val report=JSONObject().put("schema","nexus.image-fidelity-decision/1").put("baseline",baseline)
            .put("candidate",pin.sha).put("qualityScope","Reference colour, alpha, edges and peak error. New cases also compare whole canvases, curvature, chroma and detail layout.")
            .put("semanticQuality","Explicit part and relation evidence only. Free-form meaning unverified.").put("measurements",JSONArray())
        fun verdict(state:String,why:String):JSONObject{
            signal.throwIfCanceled()
            report.put("state",state).put("reason",why)
            if(state=="beneficial"){
                NexusCreatorTraining.verifyTrial(c,row.getJSONObject("journal"),pin.profile,signal)
                report.put("profile",pin.profile).put("afterRevision",pin.revision)
                NexusPairedDecision.seal(report)
            }
            store.decide(c,pin,report,signal)
            return report
        }
        val spec=store.imageReview(c,pin.profile)
        if(spec==null||!spec.optBoolean("automatic")||spec.getString("baseline")!=baseline)
            return verdict("incomplete","No independent suite was frozen for this baseline before learning.")
        report.put("specification",p.digest(spec)).put("frozenCases",p.copy(spec))
        val roster=spec.getJSONArray("cases").rows()
        val diagnostic=roster.filter{it.getString("purpose")=="diagnostic"}
        val cases=roster.filter{it.getString("purpose")!="diagnostic"}
        val migration=row.getJSONObject("journal").optJSONObject("capacityMigration")
        if(migration!=null)report.put("capacityMigration",migration)
        val current=checkNotNull(store.current(c,pin.profile,signal))
        if(current.binding.sha!=baseline||current.binding.namespace!=pin.namespace)
            return verdict("incomplete","The active revision or signing namespace differs from the trial baseline.")
        NexusCompetenceQualification.attach(c,pin,report,signal)
        if(expectedCertificate!=null)require(report.getJSONObject("qualification").getJSONObject("verification")
            .getString("certificateDigest")==expectedCertificate){"The campaign qualification changed before measurement"}
        try{
            require(cases.size>=4&&cases.count{it.getString("purpose")=="novel"}>=2&&cases.count{it.getString("purpose")=="preserve"}>=2)
            if(migration!=null)require(cases.all{it.has("width")&&it.has("height")}){
                "Capacity comparisons require original-size references for both revisions"
            }
            val evidence=row.getJSONObject("imageEvidence")
            val qualified=NexusCompetenceQualification.covers(report)
            val origin=row.getJSONObject("journal").optJSONObject("recoveryBase")
            val recovered=origin!=null&&origin.getString("sourceRevision")==current.binding.revision&&
                origin.getString("sourceNamespace")==current.binding.namespace&&qualified
            require((evidence.optBoolean("knownHistory")||recovered)&&evidence.getString("comparison")==p.digest(spec)){
                "Missing prospective comparison binding or independently qualified recovery history"
            }
            val prior=store.evidence(c,current.binding)
            val previous=prior.optJSONObject("imageEvidence")?:if(recovered)checkNotNull(prior.optJSONObject("embeddedLearningOrigin"))else
                error("The previous image acquisition history is unavailable")
            independent(previous,evidence,roster,qualified)
        }catch(problem:Exception){return verdict("incomplete",problem.message?:"Could not establish independent evidence")}
        val measured=report.getJSONArray("measurements")
        val regression:String?
        val uncertain:Boolean
        val wins:Int
        try{
            for(case in cases)for(stream in 0..1){
                val seed=p.digest("nexus.image-fidelity/1/"+case.getString("sha256")+"/"+stream)
                measured.put(JSONObject().put("case",case.getString("sha256")).put("purpose",case.getString("purpose")).put("seed",seed))
            }
            progress?.start(spec,Math.multiplyExact(2,Math.addExact(measured.length(),Math.multiplyExact(2,cases.count{it.has("width")}))))
            // Separate native sessions keep the simultaneous parameter working
            // set at one revision. Both executions use identical input bytes.
            for((name,revision) in listOf("before" to current.binding,"after" to pin)){
                val selected=NexusJointActivation.development(c,pin.profile,spec,name)
                val knowledge=NexusVisualKnowledge.production(c,pin.profile,selected,signal)
                NexusVisualKnowledge.read(c,revision,signal){native->
                    for((i,m) in measured.rows().withIndex()){
                        signal.throwIfCanceled()
                        val case=cases[i/2]
                        val seed=m.getString("seed")
                        val output=progress?.observe(name,"raster",revision,case,seed){
                            render(native,revision,case,seed,knowledge)
                        }?:render(native,revision,case,seed,knowledge)
                        m.put(name,output)
                    }
                }
                // Compare at the exact reference size, without keeping two
                // native sessions resident or feeding truth to the producer.
                for((i,m) in measured.rows().withIndex()){
                    val case=cases[i/2]
                    if(case.has("width")){
                        val seed=m.getString("seed")
                        val canvas=progress?.observe(name,"canvas",revision,case,seed){
                            NexusCanvasFidelity.run(c,revision,case,seed,signal,fresh=true,selected=selected)
                        }?:NexusCanvasFidelity.run(c,revision,case,seed,signal,selected=selected)
                        m.getJSONObject(name).put("canvas",canvas)
                    }
                }
            }
            progress?.complete()
            val assessment=assess(spec,report)
            report.put("assessment",assessment)
            regression=assessment.optString("regression").takeIf{it.isNotBlank()}
            uncertain=assessment.getBoolean("uncertain")
            wins=assessment.getJSONObject("wins").length()
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(problem:Exception){
            // Resource and cancellation refusals are not a negative quality
            // result. The signed campaign can resume completed arm slots.
            if(NexusResidentBudget.journalRefusal(problem)!=null)throw problem
            return verdict("failed",problem.message?.take(320)?:"Native comparison failed")
        }
        if(diagnostic.isNotEmpty()&&migration==null&&(regression!=null||wins<2)){
            try{
                report.put("intervention",NexusImageIntervention.diagnose(c,current.binding,pin,diagnostic,signal))
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(e:Exception){report.put("interventionUnavailable",e.message?.take(256)?:"Incompatible component handoff")}
        }
        return when{
            regression!=null->verdict("regression",regression)
            uncertain->verdict("inconclusive","Unresolved visual supports or constraints need review.")
            !NexusCompetenceQualification.covers(report)->verdict("inconclusive","Fidelity comparison recorded. Independent qualification of affected capabilities, dependencies and resources is required before replacing the operational revision.")
            wins<2->verdict("inconclusive","Fewer than two novel works showed a repeatable gain on the same axis.")
            else->verdict("beneficial","No measured regression. At least two unfamiliar works improved in the same dimension on both seeds per work.")
        }
    }
}
