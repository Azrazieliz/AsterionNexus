package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Only E04 creates or projects frames. Nexus owns shot selection, exact
 * source pins, window durability, byte-stream encoding and readback. */
internal object NexusAnimationSequence {
    private val p=NexusCorpusProtocol
    private val store=NexusAnimationTakes
    private val digits="0123456789abcdef"
    internal fun hex(data:ByteArray)=buildString(Math.multiplyExact(data.size,2)){
        for(b in data){append(digits[(b.toInt() ushr 4) and 15]);append(digits[b.toInt() and 15])}
    }
    internal fun unpack(data:String,size:Int):ByteArray {
        require(data.length==Math.multiplyExact(size,2))
        return ByteArray(size){i->((data[i*2].digitToInt(16) shl 4) or data[i*2+1].digitToInt(16)).toByte()}
    }
    internal fun sha(bytes:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    internal fun characterAnchorRoster(c:Context,selected:List<JSONObject>,width:Int,height:Int,stride:Int,layout:JSONObject,signal:CancellationSignal,ordinary:Boolean):JSONArray{
        val result=JSONArray();val characters=selected.filter{it.optString("profile")=="K01"}
        if(!ordinary||characters.size<2)return result
        require(layout.optString("appearanceMemory")=="observed-causal-appearance-regions/1"){"This Animation edition has not acquired independent Character appearance pages yet."}
        val available=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
        val retained=Math.multiplyExact(characters.size.toLong(),Math.multiplyExact(stride.toLong(),6L))
        require(retained<available){"The actual Character reference bank needs more available memory."}
        for(character in characters){
            signal.throwIfCanceled()
            val source=NexusVisualKnowledge.animationAnchor(c,character,width,height,signal)
            val data=unpack(source.getString("rgba"),stride)
            result.put(JSONObject().put("characterSha256",character.getString("sha256"))
                .put("canonicalResourceSha256",source.getString("canonicalResourceSha256")).put("projectionSha256",sha(data)).put("rgba",source.getString("rgba")))
        }
        return result
    }
    internal fun verifyCharacterAnchorReceipt(request:JSONArray,pages:JSONArray){
        val observed=mutableSetOf<String>()
        for(i in 0 until pages.length()){
            val page=pages.getJSONObject(i)
            if(page.optString("role")=="character-reference"){
                val character=page.getString("characterSha256")
                val matching=(0 until request.length()).map{request.getJSONObject(it)}.single{it.getString("characterSha256")==character}
                require(observed.add(character)&&page.getString("firstSha256")==matching.getString("projectionSha256")&&
                    page.getString("canonicalResourceSha256")==matching.getString("canonicalResourceSha256"))
            }
        }
        require(observed.size==request.length())
    }
    private data class Window(val bytes:ByteArray,val frames:Int,val id:String,val direction:JSONObject?=null,val adaptiveMotion:JSONObject?=null)

    /** Address the unframed plate by only its content inputs. Changing a
     * lens or a different shot never invalidates it. A changed identity
     * reference DOES invalidate every shot that actually consumes it. */
    private fun plate(base:File,request:JSONObject,stride:Int,maximum:Int,
                      continued:Boolean,writing:NexusAnimationWriting.Evidence?,transport:E04Transport.Witness?,
                      invoke:(JSONObject)->JSONObject):Window{
        require(request.has("transport")== (transport!=null))
        val key=p.digest(request)
        val index=File(store.directory(base,"index"),key)
        val appearance=request.optJSONObject("layout")?.optString("appearanceMemory")=="observed-causal-appearance-regions/1"&&
            (request.has("anchor")||request.has("previous")||request.has("keys")||request.has("characterAnchors"))
        val registered=request.optJSONObject("registeredDrawingResidual")
        val nativeLawSources=JSONArray()
        val roster=request.optJSONArray("knowledge")?:JSONArray()
        for(i in 0 until roster.length()){
            val row=roster.getJSONObject(i);val law=row.optJSONObject("motionNativeLaw")?:continue
            nativeLawSources.put(JSONObject().put("namespace",row.getString("namespace")).put("revision",row.getString("revision"))
                .put("sha256",row.getString("sha256")).put("manifestChunk",row.getString("manifestChunk"))
                .put("lawSha256",law.getString("sha256")).put("intervals",law.getLong("intervals")).put("verifiedCompleteSource",true))
        }
        fun nativeLawReceipt(row:JSONObject):String{
            if(nativeLawSources.length()==0)return ""
            val observed=row.getJSONArray("motionNativeLawSources")
            require(p.canonical(observed)==p.canonical(nativeLawSources)){"Saved E04 window lacks exact consumed native Motion source"}
            return p.canonical(observed)
        }
        val studio=nativeLawSources.length()>0||registered!=null||request.has("animationConstruction")||request.has("steps")||appearance||request.optJSONObject("motionClock")?.optString("schema")==E04Take.FILM_MOTION_CLOCK
        fun appearanceReceipt(row:JSONObject){
            val result=row.getJSONObject("appearanceMemoryReceipt")
            require(result.getString("schema")=="observed-causal-appearance-regions/1"&&!result.getBoolean("futureFramesUsed")&&!result.getBoolean("identityEstablished"))
            val pages=result.getJSONArray("pages");val characters=request.optJSONArray("characterAnchors")
            val count=characters?.length()?:0
            val historical=request.optJSONObject("appearanceHistory")?.getJSONArray("frames")?:JSONArray()
            val expectedHistory=(0 until historical.length()).associate{j->val r=historical.getJSONObject(j);r.getString("sha256") to r.getInt("sourceFrame")}
            require(expectedHistory.size==historical.length())
            require(pages.length() in maxOf(1,count)..Math.addExact(Math.addExact(2,count),historical.length()))
            val recalled=hashSetOf<String>()
            verifyCharacterAnchorReceipt(characters?:JSONArray(),pages)
            for(i in 0 until pages.length()){
                val page=pages.getJSONObject(i);require(p.sha.matches(page.getString("firstSha256"))&&page.getInt("knownFrames") in 1..2)
                if(page.getInt("knownFrames")==2)require(p.sha.matches(page.getString("secondSha256")))
                if(page.optString("role")=="historical-source-plane"){
                    val sha=page.getString("firstSha256")
                    require(page.getInt("knownFrames")==1&&page.getBoolean("priorGeneratedOrAuthoredSourcePlane")&&
                        expectedHistory[sha]==page.getInt("sourceFrame")&&recalled.add(sha))
                }
            }
        }
        fun registeredReceipt(row:JSONObject,n:Int?=null):JSONObject?=registered?.let{policy->
            val result=row.getJSONObject("registeredDrawingResidual")
            val keys=request.getJSONObject("keys");val remaining=keys.getInt("duration")-keys.getInt("offset")
            val used=result.getInt("consumedFrames")
            require(result.getString("schema")==E04Take.KEY_CONTINUITY&&used in 1..minOf(remaining,policy.getInt("consumedDirectionFrames"))&&
                (n==null||used==minOf(n,remaining,policy.getInt("consumedDirectionFrames")))&&
                result.getBoolean("openingPinned")== (keys.getInt("offset")==0)&&
                result.getBoolean("closingPinned")== (keys.has("to")&&used==remaining)&&result.getBoolean("discardedTailUnchanged")&&
                result.getLong("supportedPixelFrames") in 0..2L*used*(stride/4)&&
                (result.getBoolean("registeredCorrectionCompleted")||result.getLong("supportedPixelFrames")==0L)){"The Animation runtime did not confirm registered drawing continuity"}
            result
        }
        val extraPages=Math.addExact(request.optJSONArray("characterAnchors")?.length()?:0,request.optJSONObject("appearanceHistory")?.optJSONArray("frames")?.length()?:0)
        val receiptExtent=Math.addExact(8192L,Math.multiplyExact(extraPages.toLong(),1024L))
        fun directional(row:JSONObject):JSONObject?=row.optJSONObject("directionalMotionAlignment")?.also{
            require(request.optJSONObject("motionClock")?.optString("schema")==E04Take.FILM_MOTION_CLOCK&&
                it.getString("schema")=="asterion.e04-signed-trajectory-alignment/1"&&it.getBoolean("actualReciprocalRasterMotion")&&
                !it.getBoolean("unobservedDirectionInvented")&&it.getBoolean("authoredEndpointsRetained")&&
                it.getDouble("fitRegionalDirectionalLossAfter")<it.getDouble("fitRegionalDirectionalLossBefore")&&
                it.getDouble("heldoutRegionalDirectionalLossAfter")<it.getDouble("heldoutRegionalDirectionalLossBefore"))
        }
        fun adaptive(row:JSONObject):JSONObject?=row.optJSONObject("adaptiveMotionAlignment")?.also{
            val clock=checkNotNull(request.optJSONObject("motionClock"))
            val source=it.getJSONObject("sourceClock")
            val attempted=it.getLong("attemptedSourceLocations");val complete=it.getLong("completeActualRecipientTracks")
            val unsupported=it.getLong("unsupportedOrIncompleteLocations");val duplicates=it.getLong("duplicateRecipientOpeningLocations")
            require(clock.optString("schema")==E04Take.FILM_MOTION_CLOCK&&request.optString("motionAdaptiveRetimePolicy")=="reciprocal-anchor-clock/1"&&
                it.getString("schema")=="asterion.e04-adaptive-original-local-alignment/1"&&it.getBoolean("actualRecipientReciprocalPixels")&&
                it.getBoolean("recipientCoordinateAssociationOnly")&&!it.getBoolean("semanticIdentityEstablished")&&
                !it.getBoolean("unobservedLocationsInvented")&&it.getBoolean("authoredEndpointsRetained")&&
                it.getBoolean("heldoutSameRasterNotIndependentCapture")&&source.getLong("firstProjectFrame")==clock.getLong("offset")&&
                source.getLong("sourceIntervalNumerator")>0&&source.getLong("sourceIntervalDenominator")>0&&
                complete>0&&unsupported>=0&&duplicates>=0&&Math.addExact(Math.addExact(complete,unsupported),duplicates)<=attempted&&
                it.getLong("admittedRecipientRegistrationHints")>=0&&it.getLong("verifiedAdaptiveRegistrationCellUses")>=0)
            if(it.getBoolean("clockChanged")){
                require(it.getDouble("fitLocalLossAfter")<it.getDouble("fitLocalLossBefore")&&
                    it.getDouble("heldoutLocalLossAfter")<it.getDouble("heldoutLocalLossBefore"))
                val matched=it.getJSONArray("matchedIntervals");require(matched.length()==2&&matched.getLong(0)>0&&matched.getLong(1)>0)
            }
        }
        val blobs=store.directory(base,"plates")
        fun checked(data:ByteArray,id:String,direction:JSONObject?=null,adaptiveMotion:JSONObject?=null):Window {
            require(sha(data)==id&&data.size%stride==0){"A saved Animation window changed"}
            val n=data.size/stride
            require(if(continued)n in (maximum-maximum/2)..(maximum-2) else n==maximum)
            return Window(data,n,id,direction,adaptiveMotion)
        }
        if(index.exists()){
            var direction:JSONObject?=null;var adaptiveMotion:JSONObject?=null
            require(index.isFile&&index.canonicalFile==index)
            val id=if(transport!=null){
                require(index.length() in 1..receiptExtent)
                val row=JSONObject(index.readText())
                val blob=row.getString("blob")
                val receipt=row.remove("receipt")
                require(row.get("scope")==key&&receipt==p.digest(row)&&row.has("writing")== (writing!=null))
                nativeLawReceipt(row)
                transport.observe(key,blob,request,row.getJSONObject("transport"))
                if(appearance)appearanceReceipt(row)
                registeredReceipt(row)
                direction=directional(row);adaptiveMotion=adaptive(row)
                writing?.observe(row.getJSONObject("writing"))
                blob
            }else if(studio&&writing==null){
                require(index.length() in 1..receiptExtent)
                val row=JSONObject(index.readText());val receipt=row.remove("receipt")
                require(row.getString("scope")==key&&receipt==p.digest(row))
                nativeLawReceipt(row)
                if(request.has("steps"))require(row.getInt("steps")==request.getInt("steps"))
                if(request.has("animationConstruction"))require(row.getInt("pages")>0&&p.sha.matches(row.getString("construction")))
                if(appearance)appearanceReceipt(row)
                registeredReceipt(row)
                direction=directional(row);adaptiveMotion=adaptive(row)
                row.getString("blob")
            }else if(writing==null){
                require(index.length()==64L)
                index.readText()
            }else{
                require(index.length() in 1..receiptExtent)
                val row=JSONObject(index.readText())
                require(row.get("scope")==key)
                val evidence=row.getJSONObject("writing")
                val blob=row.getString("blob")
                val memory=if(appearance){appearanceReceipt(row);p.canonical(row.getJSONObject("appearanceMemoryReceipt"))}else ""
                direction=directional(row);adaptiveMotion=adaptive(row)
                val registration=registeredReceipt(row)?.let{p.canonical(it)}?:""
                require(row.getString("receipt")==p.digest(key+blob+p.canonical(evidence)+memory+(direction?.let{p.canonical(it)}?:"")+(adaptiveMotion?.let{p.canonical(it)}?:"")+registration+nativeLawReceipt(row)))
                writing.observe(evidence)
                blob
            }
            require(p.sha.matches(id))
            val source=File(blobs,id)
            require(source.isFile&&source.canonicalFile==source&&source.length() in 1..Math.multiplyExact(stride,maximum).toLong())
            return checked(source.readBytes(),id,direction,adaptiveMotion)
        }
        val out=invoke(request)
        val lawReceipt=nativeLawReceipt(out)
        if(appearance)appearanceReceipt(out)
        if(request.has("steps"))require(out.getInt("integrationSteps")==request.getInt("steps"))
        if(request.has("animationConstruction"))require(out.getInt("nativeConstructionPages")>0&&p.sha.matches(out.getString("nativeConstructionDigest")))
        if(request.has("motionClock"))require(p.same(request.getJSONObject("motionClock"),out.getJSONObject("motionClock"))){
            "The Animation runtime did not confirm the requested cut clock"
        }
        if(request.has("motionAdaptiveRetimePolicy"))require(out.optString("motionAdaptiveRetimePolicy")==request.getString("motionAdaptiveRetimePolicy")){
            "The Animation runtime did not confirm adaptive local Motion retiming"
        }
        require(out.getInt("frames")==maximum&&out.getBoolean("sourceConditioned")==(request.has("anchor")||request.has("keys")))
        if(request.has("keys"))require(out.optString("keyframeSpace")=="unprojected-scene-plate/1"){
            "This Animation runtime does not support authored keyframes"
        }
        val n=maximum-out.getInt("splice")
        require(n in 1..maximum)
        val registration=registeredReceipt(out,n)
        val result=checked(unpack(out.getString("orderedRgba"),Math.multiplyExact(n,stride)),out.getString("sha256"),directional(out),adaptive(out))
        store.write(File(blobs,result.id),result.bytes)
        if(transport!=null){
            val matches=out.getJSONObject("transport")
            transport.observe(key,result.id,request,matches)
            val row=JSONObject().put("scope",key).put("blob",result.id).put("transport",matches)
            if(appearance)row.put("appearanceMemoryReceipt",out.getJSONObject("appearanceMemoryReceipt"))
            if(writing!=null){
                val evidence=out.getJSONObject("writing")
                writing.observe(evidence)
                row.put("writing",evidence)
            }
            result.direction?.let{row.put("directionalMotionAlignment",it)}
            result.adaptiveMotion?.let{row.put("adaptiveMotionAlignment",it)}
            registration?.let{row.put("registeredDrawingResidual",it)}
            if(lawReceipt.isNotEmpty())row.put("motionNativeLawSources",out.getJSONArray("motionNativeLawSources"))
            row.put("receipt",p.digest(row))
            store.write(index,p.utf8(p.canonical(row)))
        }else if(studio&&writing==null){
            val row=JSONObject().put("scope",key).put("blob",result.id)
            if(request.has("steps"))row.put("steps",out.getInt("integrationSteps"))
            if(request.has("animationConstruction"))row.put("pages",out.getInt("nativeConstructionPages")).put("construction",out.getString("nativeConstructionDigest"))
            if(appearance)row.put("appearanceMemoryReceipt",out.getJSONObject("appearanceMemoryReceipt"))
            result.direction?.let{row.put("directionalMotionAlignment",it)}
            result.adaptiveMotion?.let{row.put("adaptiveMotionAlignment",it)}
            registration?.let{row.put("registeredDrawingResidual",it)}
            if(lawReceipt.isNotEmpty())row.put("motionNativeLawSources",out.getJSONArray("motionNativeLawSources"))
            row.put("receipt",p.digest(row));store.write(index,p.utf8(p.canonical(row)))
        }else if(writing==null)store.write(index,p.utf8(result.id)) else{
            val evidence=out.getJSONObject("writing")
            writing.observe(evidence)
            val row=JSONObject().put("scope",key).put("blob",result.id).put("writing",evidence)
            val memory=if(appearance){val receipt=out.getJSONObject("appearanceMemoryReceipt");row.put("appearanceMemoryReceipt",receipt);p.canonical(receipt)}else ""
            result.direction?.let{row.put("directionalMotionAlignment",it)}
            result.adaptiveMotion?.let{row.put("adaptiveMotionAlignment",it)}
            registration?.let{row.put("registeredDrawingResidual",it)}
            if(lawReceipt.isNotEmpty())row.put("motionNativeLawSources",out.getJSONArray("motionNativeLawSources"))
            row.put("receipt",p.digest(key+result.id+p.canonical(evidence)+memory+(result.direction?.let{p.canonical(it)}?:"")+(result.adaptiveMotion?.let{p.canonical(it)}?:"")+(registration?.let{p.canonical(it)}?:"")+lawReceipt))
            store.write(index,p.utf8(p.canonical(row)))
        }
        return result
    }

    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,take:E04Take,signal:CancellationSignal,
            consent:String?=null,permit:String?=null,draft:NexusAnimationDraft.Selection?=null,
            onSaved:(String)->Unit={},
            approvedTask:NexusSignedE04File.Authority?=null,
            controlTask:NexusControlAnimation.OrdinaryRun?=null,
            ordinaryCurrent:(()->Unit)?=null,
            report:(String)->Unit):String=NexusPhoneBudget.exclusive(c,signal){
        val total=take.check()
        val authoredMotion=take.studioAuthoredMotion
        if(authoredMotion)require(draft==null&&permit==null&&approvedTask==null&&controlTask==null)
        val generatedRigGuide=NexusAnimationRigGuide.verify(c,pin,take)
        if(ordinaryCurrent!=null){require(take.studioBrief!=null&&approvedTask==null&&controlTask==null&&permit==null&&draft==null);ordinaryCurrent()}
        draft?.check(take)
        val route=NexusMeasuredProduction.current(c,pin,permit)
        val bracket=route?.drawnInterval==true&&NexusDirectorReview.bracket(pin,take)
        val gate=if(bracket)null else NexusDirectorReview.gate(pin,take)
        require((approvedTask==null)==(take.signedTask==null)){"Choose this exact signed Animation file to run or resume it."}
        if(approvedTask==null)require(consent==gate){"Confirm this edition and the exact unqualified draft before production"}
        else{
            require(route==null&&permit==null&&consent==null&&draft==null)
            approvedTask.current(c,pin,take,signal)
        }
        if(controlTask!=null){
            require(approvedTask==null&&route==null&&permit==null&&draft==null&&take.brief!=null)
            controlTask.current(c,pin,take,signal)
        }
        if(draft!=null)require(route==null){"Open the general Director for picture drafts"}
        if(route!=null)require(consent==null&&take.seed=="0"&&(bracket||take.shots.all{it.from!=it.to&&'/' !in it.instruction})){
            "Use moving cameras, or one neutral shot with two drawings if separately reviewed. Open the general Director for other controls."
        }
        val base=store.base(c,pin)
        val key=store.save(base,take)
        onSaved(key)
        if(draft!=null){
            require(!store.published(base,key)){"This exact sequence is complete. Play its saved shot instead."}
            require(!NexusAnimationPublication.pending(base,key)){"Resume the completed sequence before requesting another picture draft."}
        }
        // A plain cut has no dependency on the optional Knowledge shelf.
        // An explicitly selected revision is still mandatory, never skipped.
        val selected=approvedTask?.knowledge(c)?:kotlin.run{
            val available=if(take.knowledge.isEmpty())emptyList()else NexusVisualKnowledge.list(c,"E04",signal,responsiveRig=take.studioBrief!=null||authoredMotion||take.shots.all{it.surface?.let{surface->surface.skin!=null||surface.generalRigClip!=null}==true},typedConstruction=take.studioBrief!=null)
            take.knowledge.map{sha->available.singleOrNull{it.getString("sha256")==sha}
                ?:error("A selected Knowledge revision is no longer available")}
        }
        val pagedMotion=route==null&&take.shotMotion
        val knowledge=route?.operators(c,signal)?:NexusVisualKnowledge.production(c,"E04",selected,signal,pagedMotion=pagedMotion)
        val pagedPins=(0 until knowledge.length()).map{knowledge.getJSONObject(it)}.filter{it.has("motionNativeLaw")}.map{rule->
            selected.single{it.getString("sha256")==rule.getString("sha256")}
        }
        val adaptiveFilm=route==null&&approvedTask==null&&controlTask==null&&take.shotMotion&&take.studioMotionTimeline&&
            (0 until knowledge.length()).any{i->knowledge.getJSONObject(i).optJSONObject("model")?.has("adaptiveRasterAnchors")==true}
        // Select this implementation for a whole take at its first actual
        // new plate. An old partial take keeps its exact existing request
        // namespace rather than regenerating its committed prior windows.
        var retimingPolicy:String?=null
        fun bindRetimingPolicy(request:JSONObject){
            if(!adaptiveFilm)return
            val policyFile=File(store.directory(base,"motion-retiming"),key)
            val chosen=retimingPolicy?:if(policyFile.isFile){
                require(policyFile.canonicalFile==policyFile&&policyFile.length() in 1..64L)
                policyFile.readText()
            }else{
                val previousIndex=File(store.directory(base,"index"),p.digest(request))
                val mode=if(previousIndex.isFile)"legacy-regional-clock/1"else "reciprocal-anchor-clock/1"
                store.write(policyFile,p.utf8(mode));mode
            }
            require(chosen=="legacy-regional-clock/1"||chosen=="reciprocal-anchor-clock/1")
            retimingPolicy=chosen
            if(chosen=="reciprocal-anchor-clock/1")request.put("motionAdaptiveRetimePolicy",chosen)
        }

        if(authoredMotion)require(selected.isNotEmpty()&&selected.all(NexusResponsiveMotion::accepts))
        val composedScreen=if(!authoredMotion&&take.studioBrief!=null&&take.shots.all{it.surface==null})selected.filter(NexusResponsiveMotion::accepts)else emptyList()
        require(!take.studioScreenComposition||composedScreen.isNotEmpty()){"The retained exact screen Motion is unavailable"}
        val sceneKnowledge=selected.filterNot{it in composedScreen}
        val phaseSources=if(route==null&&!authoredMotion)selected.filter(NexusMotionPhaseCooperation::accepts).map{NexusMotionPhaseCooperation.source(c,it,signal)}else emptyList()
        val closure=JSONArray()
        for(i in 0 until knowledge.length()){
            val entry=knowledge.getJSONObject(i)
            closure.put(JSONObject().apply{
                for(k in listOf("profile","namespace","revision","sha256","manifestChunk"))put(k,entry.getString(k))
            })
        }
        // A responsive authored law has already generated the retained
        // actual rig timeline. It is not a visual optical-flow operator.
        // Keep its exact source revision in delivery/readback without
        // misrepresenting it as a learned plate conditioning tensor.
        for(row in selected.filter{NexusResponsiveMotion.accepts(it)||NexusSignedRigMotion.accepts(it)}){
            require(row in composedScreen||(authoredMotion||take.shots.all{it.surface?.let{surface->surface.skin!=null||surface.generalRigClip!=null}==true})&&!take.shotMotion)
            NexusKnowledgeFiles.requireStudySelection(c,row)
            closure.put(NexusResponsiveMotion.pin(row))
        }
        for(source in phaseSources){
            val sha=source.getString("sha256")
            if((0 until closure.length()).none{closure.getJSONObject(it).getString("sha256")==sha}){
                closure.put(JSONObject().apply{for(key in listOf("profile","namespace","revision","sha256","manifestChunk"))put(key,source.get(key))})
            }
        }
        for(row in selected.filter{NexusArtworkKnowledge.typedConstruction(it)&&(!it.optBoolean("visual")||
            it.optString("profile")=="K03"&&selected.count{source->source.optString("profile")=="K03"}>1)}){
            require(take.studioBrief!=null&&!authoredMotion&&route==null){
                "Use the ordinary Animation construction studio for this typed Theme or Art Style."
            }
            NexusKnowledgeFiles.requireStudySelection(c,row)
            if((0 until closure.length()).none{closure.getJSONObject(it).getString("sha256")==row.getString("sha256")})
                closure.put(JSONObject().apply{for(key in listOf("profile","namespace","revision","sha256","manifestChunk"))put(key,row.get(key))})
        }
        E04PhaseRigBinding.verify(take,phaseSources)
        NexusControlAnimation.validateClosure(c,take,pin,closure,signal)
        approvedTask?.closure(closure)
        if(take.shotMotion){
            require(route==null&&(0 until knowledge.length()).any{knowledge.getJSONObject(it).get("profile")=="K06"}){
                "The continuous shot clock requires an explicitly chosen Motion revision in the general Director."
            }
        }
        fun current(){
            NexusPhoneBudget.ready(c,signal)
            ordinaryCurrent?.invoke()
            controlTask?.current(c,pin,take,signal)
            NexusControlAnimation.validateClosure(c,take,pin,closure,signal)
            if(route!=null)route.check(c) else NexusMeasuredProduction.current(c,pin,null)
            if(approvedTask!=null){
                approvedTask.current(c,pin,take,signal)
                approvedTask.knowledge(c)
                approvedTask.checkAssets(c,signal)
            }
        }
        val beforePublish:()->Unit=if(approvedTask==null&&controlTask==null&&ordinaryCurrent==null)({}) else ::current
        if(draft==null){
            fun authorize(recovered:NexusAnimationResult){
                val record=recovered.record
                require(p.same(recovered.take.json(),take.json())&&
                    p.canonical(record.getJSONArray("knowledge"))==p.canonical(closure)){
                    "The retained cut belongs to a different plan or Knowledge closure."
                }
                NexusSignedE04Contract.publication(take,record)
                val reviewed=record.optJSONObject("measuredProduction")
                if(route!=null){
                    require(reviewed?.optString("certificate")==route.certificate&&
                        reviewed?.optString("general")==route.general){"The retained cut belongs to distinct review authority."}
                }else require(reviewed==null){"Reopen this cut with its exact reviewed authority."}
                if(take.cues.isNotEmpty())NexusAnimationMovie.verified(base,recovered,signal)
                current()
                signal.throwIfCanceled()
            }
            val recovered=NexusIntegratedResults.recoverSequenceCapture(c,pin,key,signal,
                beforePublish=beforePublish)
            if(recovered!=null){
                authorize(recovered)
                store.write(File(store.directory(base,"published"),key),p.utf8(recovered.saved.id))
                NexusAnimationPublication.complete(base,key,recovered.saved,signal)
                report("Reopened the exact completed take without generating new frames.")
                return@exclusive key
            }
            require(!store.published(base,key)){"The retained result is missing. Keep its saved plan and make a new revision."}
            val sealed=NexusAnimationPublication.open(base,pin,take,key)
            if(sealed!=null){
                report("Checking the finished pictures and sound before completing publication")
                val id=NexusIntegratedResults.resumeSequenceCapture(c,pin,take,sealed,signal,::authorize,
                    beforePublish=beforePublish)
                val finished=NexusIntegratedResults.recoverSequenceCapture(c,pin,key,signal)
                require(finished!=null&&finished.saved.id==id&&p.same(finished.record,sealed.record))
                store.write(File(store.directory(base,"published"),key),p.utf8(id))
                NexusAnimationPublication.complete(base,key,finished.saved,signal)
                report("Recovered the exact finished take without rendering it again.")
                return@exclusive key
            }
        }
        NexusVisualKnowledge.readAnimation<Unit>(c,pin,signal,pagedPins){native->
            approvedTask?.verify(native,signal)
            fun invoke(q:JSONObject):JSONObject {
                NexusPhoneBudget.ready(c,signal)
                val response=JSONObject(native.request(q.put("method","nativeAnimationSequence")
                    .put("expected",pin.revision).toString()))
                require(response.getString("revision")==pin.revision&&response.getString("namespace")==pin.namespace&&
                    response.getString("schema")=="asterion.e04-window/1"&&!response.getBoolean("qualityAccepted"))
                if(q.has("cameraKeys")||q.has("focus"))
                    require(response.getString("cameraMotion")=="keyed-staged/1"){"This runtime did not confirm the keyed E04 camera path"}
                return response
            }
            val layout=if(authoredMotion){val resolution=checkNotNull(take.studioResolution)
                JSONObject().put("width",resolution.first).put("height",resolution.second).put("frames",1).put("family",E04Take.AUTHORED_SCREEN)
            }else invoke(JSONObject().put("mode","inspect").apply{if(take.studioBrief!=null)put("studioControls",true)})
            val width=layout.getInt("width");val height=layout.getInt("height")
            val window=layout.getInt("frames");require(authoredMotion||window>=4)
            val screenMotionPages=if(authoredMotion||composedScreen.isNotEmpty())store.directory(base,"screen-motion-pages")else null
            val screenFields=if(composedScreen.isEmpty())emptyList()else{
                composedScreen.map{NexusResponsiveMotion.openScreen(c,it,width,height,total,take.fps,take.studioLoop,signal,checkNotNull(screenMotionPages))}
            }
            if(route!=null)require(take.shots.all{it.frames>window}){"Each reviewed camera shot must exceed $window frames."}
            val pictureCount=draft?.frames?:total
            val binding=NexusAnimationDraft.scope(pin.sha,key,layout,closure)
            val detail=take.studioResolution?.takeUnless{authoredMotion}?.let{size->NexusAnimationDetail.layout(layout,size.first,size.second)}
            // The Director and original learned plates retain their exact
            // native geometry. The ordinary studio can produce a larger
            // temporal lattice without changing the model's signed tile.
            if(detail!=null)require(take.studioBrief!=null&&draft==null&&take.reviseOnly==null)
            val codec=NexusAnimationFrames(detail?.w?:width,detail?.h?:height,pictureCount,take.fps)
            val stride=Math.multiplyExact(Math.multiplyExact(width,height),4)
            val publicationReserve=NexusIntegratedResults.PUBLICATION_RESERVE
            val pictureReserve=Math.addExact(codec.stride.toLong(),publicationReserve)
            val windowBytes=Math.multiplyExact(stride,window)
            require(windowBytes.toLong()*40<Runtime.getRuntime().maxMemory()){"Animation window exceeds managed memory allowance"}
            val grant=NexusIntegratedResults.animationGrant(c,pin,take)
            val maximum=minOf(grant,codec.limit,NexusCreatorSpans.STORAGE_LIMIT)
            val record=JSONObject().put("schema",store.SCHEMA).put("revision",pin.revision).put("executable",pin.sha)
                .put("project",take.project).put("sequence",take.sequence).put("plan",key).put("previous",take.parent)
                .put("layout",if(detail==null)layout else JSONObject(layout.toString()).put("width",detail.w).put("height",detail.h)).put("frames",total).put("fps",take.fps).put("maximumApngBytes",maximum)
                .put("knowledge",closure).put("scope",if(authoredMotion)E04Take.AUTHORED_SCREEN else "learned-scene-plates").put("qualityAccepted",false)
            if(detail!=null)record.put("nativeLayout",layout).put("temporalDetailSchema",NexusAnimationDetail.SCHEMA)
            generatedRigGuide?.let{record.put("rigGuidance",it)}
            route?.mark(record)
            approvedTask?.let{record.put("signedTask",it.receipt())}
            if(route!=null)record.getJSONObject("measuredProduction").put("operation",
                if(bracket)NexusAnimationReview.BRACKET else NexusAnimationReview.condition(take.shots.size))
            if(take.shotMotion)record.put("motionClock",E04Take.MOTION_CLOCK)
            if(take.studioMotionTimeline)record.put("studioMotionTimeline",E04Take.FILM_MOTION_CLOCK)
            val causalCuts=take.studioPlateContinuations.isNotEmpty()
            val observedHistory=take.studioAppearanceHistory&&layout.optString("appearanceMemory")=="observed-causal-appearance-regions/1"
            if(observedHistory)record.put("studioAppearanceHistory",NexusAnimationAppearanceHistory.SCHEMA)
            if(causalCuts)record.put("studioPlateContinuations",take.json().getJSONObject("studioPlateContinuations"))
            val work=store.directory(base,"work")
            NexusAnimationPublication.scratch(base,key,draft!=null,signal).use{scratch->
            val animation=File(scratch.directory,"pictures.apng")
            require(animation.canonicalFile==animation&&animation.createNewFile())
            // The codec limit is a worst-case compressed envelope, not
            // its measured size. Reserve real bytes as each chunk is ready.
            var accounted=0L
            var windowBytesAvailable=0L
            var leaseUntil=0L
            fun pictureRoom(encoded:Long){
                signal.throwIfCanceled()
                require(encoded in accounted..maximum){"The encoded picture exceeds this edition’s output allowance"}
                val extra=encoded-accounted
                val now=android.os.SystemClock.elapsedRealtime()
                if(extra>windowBytesAvailable||now>=leaseUntil){
                    val physical=(NexusPhoneBudget.spendable(work)-pictureReserve).coerceAtLeast(0L)
                    require(physical>=extra){"Not enough room for the next verified picture chunk above the phone reserve"}
                    windowBytesAvailable=minOf(physical,maxOf(extra,4L shl 20))
                    leaseUntil=now+1000L
                }
                windowBytesAvailable-=extra;accounted=encoded
            }
            record.put("appearanceSource",take.reference?.json())
            if(take.studioBrief!=null)record.put("studioBriefDigest",p.digest(take.studioBrief)).put("studioLoop",take.studioLoop).put("studioSteps",take.studioSteps?:layout.optInt("flowSteps",0))
            val parent=take.reviseOnly?.let{
                val saved=NexusIntegratedResults.sequence(c,pin,checkNotNull(take.parent))
                take.checkTarget(saved.take)
                take.repair?.check(take.shots.single{it.id==take.reviseOnly}.frames,width,height)
                require(saved.codec.w==width&&saved.codec.h==height&&p.same(saved.record.getJSONObject("layout"),layout))
                require(p.canonical(saved.record.getJSONArray("knowledge"))==p.canonical(closure)){"The original Knowledge closure changed"}
                NexusIntegratedResults.verify(saved.file,saved.saved,signal)
                record.put("protectedSource",saved.saved.sha).put("revisedShot",it)
                saved
            }
            record.put("brief",take.brief)
            val identities=store.directory(base,"anchors")
            var identity:ByteArray?=parent?.let{
                val digest=it.record.getString("identityReference")
                require(p.sha.matches(digest))
                val original=File(identities,digest)
                require(original.canonicalFile==original&&original.isFile&&original.length()==stride.toLong()){
                    "The opening identity is unavailable. Reopen or regenerate the parent before targeting a cut."
                }
                original.readBytes().also{data->require(sha(data)==digest)}
            }?:take.reference?.sample(c,width,height,signal)?:take.shots.firstOrNull()?.originalKeys?.firstOrNull()?.original?.sample(c,width,height,signal)
            if(identity==null&&take.studioBrief!=null&&take.shots.none{it.surface!=null}){
                selected.singleOrNull{it.optString("profile")=="K01"}?.let{character->
                    val source=NexusVisualKnowledge.animationAnchor(c,character,width,height,signal)
                    val data=unpack(source.getString("rgba"),stride)
                    require(data.size==stride)
                    identity=data
                    record.put("knowledgeAppearanceAnchor",JSONObject().put("characterSha256",character.getString("sha256"))
                        .put("canonicalResourceSha256",source.getString("canonicalResourceSha256")).put("projectionSha256",sha(data)))
                }
            }
            val characterAnchors=characterAnchorRoster(c,selected,width,height,stride,layout,signal,take.studioBrief!=null)
            if(characterAnchors.length()>0)record.put("knowledgeCharacterAppearanceAnchors",JSONArray(
                (0 until characterAnchors.length()).map{JSONObject(characterAnchors.getJSONObject(it).toString()).apply{remove("rgba")}}))
            val scripts=NexusAnimationWriting.Selection(c,take.project,signal)
            val pulses=E04PulseSession.Sources(c,take,total,signal)
            val shotEvidence=JSONArray()
            // In a fresh causal-memory edition, use one actual selected
            // Knowledge construction across the authored film, rather than
            // resampling its thematic/material identity on every cut. A cut
            // changes direction and camera, not the underlying selected file.
            val stablePrepared=if(!authoredMotion&&layout.optString("appearanceMemory")=="observed-causal-appearance-regions/1"&&take.studioBrief!=null&&sceneKnowledge.isNotEmpty()){
                NexusArtworkKnowledge.prepare(c,sceneKnowledge,p.digest(take.seed+"/film-construction"),NexusArtworkPlan(themeSelections=take.themeSelections),signal,"E04",pagedMotion=pagedMotion)
            }else null
            var methodology:NexusMethodologyProduction.VisualExecution?=null
            fun methodPlan(args:JSONObject):JSONObject=JSONObject(native.request(args.put("method","nativeMethodologyTask")
                .put("expected",pin.revision).toString()))

            val exactAvatarSpeechClock by lazy { NexusAvatarSpeechClock.prepare(c,take,signal)?.let(p::digest) }
            var unseen=0L;var opaque=true
            val proof=parent?.let{it.codec.open(it.file,it.digest)}.use{prior->
                codec.write(animation,::pictureRoom){sink->
                var done=0;var nextFrame=0
                var sharedPlateTail:ByteArray?=null
                val generatedClosure=take.studioGeneratedClosure&&draft==null
                var openingPlane:ByteArray?=null;var closingFrom:ByteArray?=null
                var openingCoarse:ByteArray?=null;var openingOutput:ByteArray?=null
                var loopSourceClosed=false;var loopCoarseClosed=false;var loopDetailReused=false;var loopOutputCount=0
                val retainedClosure=parent?.record?.optJSONObject("generatedLoopClosure")
                if(generatedClosure&&retainedClosure!=null&&take.reviseOnly!=take.shots.first().id){
                    val digest=retainedClosure.getString("openingPlane");require(p.sha.matches(digest))
                    val file=File(identities,digest);require(file.isFile&&file.canonicalFile==file&&file.length()==stride.toLong())
                    openingPlane=file.readBytes().also{require(sha(it)==digest)}
                }
                val detailBoundary=if(take.studioDetailContinuity)NexusAnimationDetail.Boundary()else null
                val planeAnchors=if(causalCuts)store.directory(base,"source-plane-boundaries")else null
                val historyAnchors=if(observedHistory)store.directory(base,"observed-appearance-history")else null
                fun availableHistoryMemory():Long=Runtime.getRuntime().let{r->
                    minOf(NexusResidentBudget.unclaimed(c)/16,(r.maxMemory()-r.totalMemory()+r.freeMemory()).coerceAtLeast(0L)/8)
                }
                val history=if(observedHistory){
                    val parent=store.directory(base,"observed-appearance-stage")
                    val stage=store.directory(parent,p.digest(key+(draft?.let{"draft:"+it.index+":"+it.frames}?:"complete")))
                    val backing=NexusAnimationAppearanceHistory.Backing(stage,checkNotNull(historyAnchors),
                        {directory,bytes->NexusPhoneBudget.spendable(directory)>=bytes})
                    NexusAnimationAppearanceHistory(stride,availableHistoryMemory(),width,backing)
                }else null
                fun retainHistory(shot:E04Shot):JSONObject?=history?.let{bank->
                    val frames=bank.snapshot{digest,bytes->store.write(File(checkNotNull(historyAnchors),digest),bytes)}
                    if(frames.length()==0)null else JSONObject().put("schema",NexusAnimationAppearanceHistory.SCHEMA).put("shot",shot.id)
                        .put("producer",pin.sha).put("layout",p.digest(layout)).put("frames",frames)
                }
                fun reopenHistory(shot:E04Shot,old:JSONObject,before:Int){
                    history?.clear()
                    val proof=old.optJSONObject("terminalAppearanceHistory")?:return
                    require(proof.getString("schema")==NexusAnimationAppearanceHistory.SCHEMA&&proof.getString("shot")==shot.id&&
                        proof.getString("producer")==pin.sha&&proof.getString("layout")==p.digest(layout))
                    history?.restore(proof.getJSONArray("frames"),before,{digest->
                        require(p.sha.matches(digest))
                        val file=File(checkNotNull(historyAnchors),digest)
                        require(file.canonicalFile==file&&file.isFile&&file.length()==stride.toLong())
                        file.readBytes()
                    },signal::throwIfCanceled)
                }
                fun retainPlane(shot:E04Shot,tail:ByteArray):JSONObject{
                    require(tail.size==stride||tail.size==Math.multiplyExact(2,stride))
                    val digest=sha(tail)
                    store.write(File(checkNotNull(planeAnchors),digest),tail)
                    return JSONObject().put("schema",E04Take.PLATE_CONTINUITY).put("shot",shot.id).put("producer",pin.sha)
                        .put("layout",p.digest(layout)).put("sha256",digest).put("frames",tail.size/stride).put("bytes",tail.size)
                }
                fun reopenPlane(shot:E04Shot,old:JSONObject):ByteArray?{
                    val proof=old.optJSONObject("terminalSourcePlane")?:return null
                    require(proof.getString("schema")==E04Take.PLATE_CONTINUITY&&proof.getString("shot")==shot.id&&
                        proof.getString("producer")==pin.sha&&proof.getString("layout")==p.digest(layout))
                    val n=proof.getInt("frames");require(n in 1..2&&proof.getInt("bytes")==Math.multiplyExact(n,stride))
                    val digest=proof.getString("sha256");require(p.sha.matches(digest))
                    val file=File(checkNotNull(planeAnchors),digest)
                    require(file.canonicalFile==file&&file.isFile&&file.length()==proof.getLong("bytes"))
                    return file.readBytes().also{require(sha(it)==digest)}
                }
                for((i,shot) in take.shots.withIndex()){
                    val first=nextFrame
                    nextFrame=Math.addExact(first,shot.frames)
                    if(authoredMotion){
                        val rest=checkNotNull(identity);val original=shot.originalKeys.first().original
                        val restSha=sha(rest);val restWire=hex(rest)
                        val fields=selected.map{NexusResponsiveMotion.openScreen(c,it,width,height,total,take.fps,take.studioLoop,signal,checkNotNull(screenMotionPages))}
                        val content=MessageDigest.getInstance("SHA-256");val law=MessageDigest.getInstance("SHA-256");var gaps=0L
                        var opening:ByteArray?=null
                        var lastCheck=0L
                        repeat(total){j->
                            signal.throwIfCanceled()
                            val now=android.os.SystemClock.elapsedRealtime()
                            if(j==0||j==total-1||now-lastCheck>=750L){current();report("Enacting Motion · ${j+1} of $total frames");lastCheck=now}
                            val displacement=JSONArray()
                            for(k in 0 until 16){val values=fields.mapNotNull{it.positions[j][k]}
                                displacement.put(if(values.isEmpty())JSONObject.NULL else JSONArray(listOf(values.sumOf{it[0]},values.sumOf{it[1]})))}
                            val input=JSONObject().put("mode","authored-screen-motion").put("outputWidth",width).put("outputHeight",height)
                                .put("restRgba",restWire).put("restSha256",restSha).put("displacements",displacement).put("fieldFrame",j)
                            val result=invoke(input)
                            require(result.getString("projection")==E04Take.AUTHORED_SCREEN&&result.getInt("fieldFrame")==j&&
                                result.getString("restSha256")==restSha&&!result.getBoolean("inventedSourcePixels")&&p.canonical(result.getJSONArray("displacements"))==p.canonical(displacement))
                            val rgba=unpack(result.getString("orderedRgba"),stride);require(sha(rgba)==result.getString("sha256"))
                            val missing=result.getJSONArray("unobservedPixels").getLong(0);require(missing in 0..stride.toLong()/4)
                            gaps=Math.addExact(gaps,missing);law.update(p.utf8(p.canonical(displacement)));content.update(rgba)
                            if(j==0&&take.studioLoop)opening=rgba.copyOf()
                            if(j==total-1&&take.studioLoop)require(checkNotNull(opening).contentEquals(rgba)){"The authored Motion does not yield the same opening and closing pixels."}
                            if(opaque)for(a in 3 until rgba.size step 4){if(rgba[a].toInt()!=-1){opaque=false;break}}
                            sink.frame(rgba);done++
                        }
                        unseen=Math.addExact(unseen,gaps)
                        val rendered=p.hex(content.digest())
                        shotEvidence.put(JSONObject().put("id",shot.id).put("frames",total).put("coverageGaps",gaps).put("rgbaSha256",rendered).put("plateSha256",rendered)
                            .put("authoredScreenMotion",JSONObject().put("schema",E04Take.AUTHORED_SCREEN).put("originalSha256",original.sha).put("restProjectionSha256",restSha)
                                .put("motionSources",closure).put("fieldSha256",p.hex(law.digest())).put("clock",JSONObject().put("fps",take.fps).put("frames",total))
                                .put("inventedSourcePixels",false).put("closedPlayback",take.studioLoop)))
                        continue
                    }
                    // A later shot depends on the same opening appearance
                    // as a full run, never its own invented first frame.
                    val openingOnly=draft?.needsOpening(i,identity!=null)==true
                    if(draft!=null&&i!=draft.index&&!openingOnly)continue
                    val semantic=if(take.studioBrief!=null&&sceneKnowledge.isNotEmpty()&&(prior==null||shot.id==take.reviseOnly)){
                        val prepared=stablePrepared?:NexusArtworkKnowledge.prepare(c,sceneKnowledge,p.digest(take.seed+"/"+shot.id+"/construction"),NexusArtworkPlan(themeSelections=take.themeSelections),signal,"E04",pagedMotion=pagedMotion)
                        val construction=JSONObject(prepared.construction.toString())
                        if(methodology==null&&route==null&&approvedTask==null&&draft==null&&prior==null){
                            prepared.methodologySource?.let{source->
                                methodology=NexusMethodologyProduction.VisualExecution(source,checkNotNull(construction.optJSONObject("methodologyProcedure")))
                                methodology?.runBindings(::methodPlan)
                            }
                        }
                        methodology?.let{construction.put("methodologyProcedure",it.guidance())}
                        construction.put("shot",JSONObject().put("direction",shot.instruction).put("frames",shot.frames).put("fps",take.fps))
                        if(phaseSources.isNotEmpty())construction.put("authoredMotionPhaseIntent",NexusMotionPhaseCooperation.context(phaseSources))
                        construction
                    }else null
                    val limit=if(openingOnly)1 else draft?.frames?:shot.frames
                    val incomingPlane=causalCuts&&shot.id in take.studioPlateContinuations&&shot.surface==null&&take.shots.getOrNull(i-1)?.surface==null&&shot.originalKeys.isEmpty()&&shot.keyIn==null
                    val outgoingPlane=causalCuts&&shot.surface==null&&take.shots.getOrNull(i+1)?.let{next->next.id in take.studioPlateContinuations&&next.surface==null&&next.originalKeys.isEmpty()&&next.keyIn==null}==true
                    val promotion=if(generatedClosure||openingOnly||prior!=null||approvedTask!=null||take.studioRigTimeline&&i>0||incomingPlane||observedHistory)null else
                        NexusAnimationDraft.latest(base,key,shot,take.fps){signal.throwIfCanceled()}?.let{saved->
                            require(route==null){"This draft belongs to the general Director. Start a new reviewed take."}
                            report("Rechecking the retained draft for shot "+(i+1))
                            val match=NexusAnimationDraft.Guard(saved,binding,codec,limit)
                            saved.verify{signal.throwIfCanceled()}
                            match
                        }
                    val before=parent?.record?.getJSONArray("shotEvidence")?.getJSONObject(i)
                    if(before!=null)require(before.getString("id")==shot.id&&before.getInt("frames")==shot.frames)
                    val content=MessageDigest.getInstance("SHA-256")
                    val plates=MessageDigest.getInstance("SHA-256")
                    val screenEvidence=MessageDigest.getInstance("SHA-256");var screenGaps=0L;var screenFrames=0;var screenAnchorsChecked=0
                    val screenAnchors=if(take.studioScreenComposition)NexusScreenMotionComposition.anchors(shot,first,total,take.studioGeneratedClosure)else emptyList()
                    val screenComposition=if(take.studioScreenComposition)NexusScreenMotionComposition.Cursor(screenFields,screenAnchors)else null
                    val detailDigest=MessageDigest.getInstance("SHA-256");var detailWindows=0
                    var detailSeams=0;var detailAccepted=0;var detailDeferred=0;var detailCells=0L;var detailBefore=0L;var detailAfter=0L
                    var gaps=0L
                    var directionalWindows=0;var heldoutDirectionalBefore=0.0;var heldoutDirectionalAfter=0.0
                    var adaptiveWindows=0;var adaptiveClockWindows=0;var adaptiveVerifiedCells=0L;var adaptiveTracks=0L
                    fun emit(bytes:ByteArray){
                        signal.throwIfCanceled()
                        val actual=if(generatedClosure){
                            if(loopOutputCount==0){
                                val free=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
                                if(free<2L*bytes.size)throw NexusResidentBudget.MemoryPressure()
                                openingOutput=bytes.copyOf();if(prior!=null&&take.reviseOnly!=shot.id)openingCoarse=bytes.copyOf()
                            }
                            if(loopOutputCount==total-1){
                                val opening=checkNotNull(openingOutput)
                                if(prior!=null&&shot.id!=take.reviseOnly){
                                    require(bytes.contentEquals(opening)&&retainedClosure?.getString("openingPlane")==openingPlane?.let(::sha)){
                                        "The repaired opening no longer matches the retained loop closure. Regenerate the whole loop."
                                    }
                                    loopSourceClosed=true;loopCoarseClosed=true;bytes
                                }else{
                                    require(loopSourceClosed&&loopCoarseClosed)
                                    // Exact source-plane and coarse closure have already been generated and observed.
                                    // Preserve the established opening's fine-detail identity at this same terminal picture.
                                    if(detail!=null&&!bytes.contentEquals(opening)){loopDetailReused=true;opening}
                                    else bytes.also{require(it.contentEquals(opening))}
                                }
                            }else bytes
                        }else bytes
                        loopOutputCount++
                        require(NexusPhoneBudget.spendable(work)>pictureReserve){"Storage reserve reached. The completed Animation windows are safe."}
                        promotion?.accept(actual)
                        if(opaque)for(alpha in 3 until actual.size step 4){if((alpha and 0xffff)==3)signal.throwIfCanceled();if(actual[alpha].toInt()!=-1){opaque=false;break}}
                        content.update(actual)
                        sink.frame(actual)
                        require(animation.length()<=maximum){"The animation exceeds this edition's output allowance"}
                    }
                    if(prior!=null&&shot.id!=take.reviseOnly){
                        report("Preserving shot ${i+1} of ${take.shots.size}")
                        repeat(shot.frames){j->
                            if(j%window==0)NexusPhoneBudget.ready(c,signal)
                            emit(prior.next())
                        }
                        val old=checkNotNull(before)
                        require(p.hex(content.digest())==old.getString("rgbaSha256")){"An unchanged shot differs from the original"}
                        shotEvidence.put(old)
                        // A preserved cut is reopened from its own exact
                        // previously published source-plane evidence. Never
                        // substitute final camera-composited APNG samples.
                        if(causalCuts)sharedPlateTail=if(outgoingPlane)reopenPlane(shot,old)else null
                        if(observedHistory){if(outgoingPlane)reopenHistory(shot,old,nextFrame)else history?.clear()}
                        unseen=Math.addExact(unseen,old.getLong("coverageGaps"))
                        done+=shot.frames
                        continue
                    }
                    val guard=take.repair?.let{NexusAnimationRepair(it,shot.frames)}
                    val writing=shot.writing?.let{NexusAnimationWriting.Evidence(it)}
                    val transport=shot.transport?.let{E04Transport.Witness(it)}
                    val script=shot.writing?.let{scripts.resolve(it).put("duration",shot.frames)}
                    val stage=if(openingOnly)null else E04Stage.prepare(c,shot,take.project,width,height,windowBytes,signal,
                        take.fps,pulses.open(shot,first))
                    val general=if(openingOnly)null else shot.surface?.generalRigClip?.let{clip->
                        val surface=checkNotNull(shot.surface)
                        require(take.studioBrief!=null&&shot.layers.isEmpty()&&shot.focus==null){"The current general rig stage uses the actual model and declared backdrop, not unknown foreground layer depths."}
                        if(!surface.generalRigStage)require(shot.cameraKeys.isEmpty()&&shot.from==E04Shot.neutral&&shot.to==E04Shot.neutral){"This retained general rig uses its original fixed model camera."}
                        NexusAnimationGeneralRig.Reader(NexusAnimationGeneralRig.open(c,pin,clip,surface.sha,signal,if(surface.ownerOriginal)E04OriginalModel(surface.sha,surface.size) else null).also{
                            if(take.studioRigTimeline)require(it.receipt.getInt("frames")==total)
                            it.receipt.optJSONObject("avatarSpeech")?.let{proof->require(proof.getString("hostSpeechClockDigest")==exactAvatarSpeechClock){
                                "The retained avatar pronunciation changed; regenerate this exact take before rendering."
                            }}
                        },signal,shot,if(take.studioRigTimeline)first else 0,take.studioRigTimeline)
                    }
                    if(!openingOnly)NexusSpeechShape.verify(c,take,shot,first,total,signal)
                    val mesh=if(openingOnly||general!=null)null else NexusAnimationSurface.prepare(c,shot.surface,take.project,width,height,windowBytes,pin,signal,
                        pulses.stem(shot,first))
                    val keys=NexusAnimationKeys(shot,stride,bracket,sampleOriginal={art->
                        NexusPhoneBudget.ready(c,signal);art.sample(c,width,height,signal)
                    }){art->
                        NexusPhoneBudget.ready(c,signal)
                        art.sample(c,width,height,signal,project=take.project.takeIf{it.isNotBlank()&&shot.drawings.isNotEmpty()})
                    }
                    // A long authored physical shot may need several native
                    // text windows. They share exactly the same shot clock,
                    // reference keys and actual preceding motion; only a
                    // deliberate cut starts a new physical shot.
                    val directions=if(take.studioBrief!=null&&shot.writing==null)
                        NexusAnimationStudioPlan.timedDirections(shot.instruction,layout.getInt("contextCapacity")-2,shot.frames)
                        else listOf(NexusAnimationStudioPlan.Direction(shot.instruction,0,shot.frames))
                    // Only carry actual source-plane frames across a shared rig cut.
                    // A new authored reference supersedes that boundary; no
                    // projected camera pixels feed back into the learned head.
                    val boundary=if(draft==null&&(incomingPlane||take.studioRigTimeline&&prior==null&&shot.originalKeys.isEmpty()&&shot.keyIn==null))
                        sharedPlateTail?.takeIf{it.size==Math.multiplyExact(2,stride)}else null
                    var previous:ByteArray?=boundary
                    if(observedHistory&&!incomingPlane)history?.clear()
                    if(!incomingPlane&&!(take.studioRigTimeline&&i>0&&shot.originalKeys.isEmpty()))detailBoundary?.clear()
                    if(causalCuts&&!incomingPlane)sharedPlateTail=null
                    if(take.studioRigTimeline&&(shot.originalKeys.isNotEmpty()||shot.keyIn!=null||prior!=null||draft!=null))sharedPlateTail=null
                    var offset=0;var directionIndex=0
                    val closureStart=if(generatedClosure&&i==take.shots.lastIndex&&!openingOnly)2 else -1
                    while(offset<limit){
                        while(offset>=directions[directionIndex].end)directionIndex++
                        val direction=directions[directionIndex];require(offset in direction.first until direction.end)
                        NexusPhoneBudget.ready(c,signal)
                        ordinaryCurrent?.invoke()
                        report(if(openingOnly)"Establishing the opening appearance" else "Shot ${i+1} of ${take.shots.size}  ·  $done of $pictureCount frames")
                        val shotAddress=if(route==null)shot.id else NexusAnimationReview.identifier(i)
                        val seed=p.digest("${take.seed}/$shotAddress/$offset")
                        val source=JSONObject().put("schema","nexus.e04-plate/3").put("producer",pin.sha)
                            .put("layout",layout).put("mode","generate").put("instruction",if(phaseSources.isEmpty()||semantic!=null)direction.text else NexusMotionPhaseCooperation.condition(direction.text,phaseSources,layout.getInt("contextCapacity")))
                            .put("seed",seed).put("knowledge",knowledge)
                        take.studioSteps?.let{source.put("steps",it)}
                        semantic?.let{source.put("animationConstruction",it)}
                        if(take.shotMotion)source.put("motionClock",if(take.studioMotionTimeline)
                            JSONObject().put("schema",E04Take.FILM_MOTION_CLOCK).put("offset",Math.addExact(first,offset)).put("frames",total)
                                .put("fps",take.fps).put("shotOffset",offset).put("shotFrames",shot.frames)
                                .put("directionRemaining",minOf(direction.end-offset,if(closureStart>=0&&offset<closureStart)closureStart-offset else Int.MAX_VALUE)).put("closedPlayback",take.studioLoop)
                            else JSONObject().put("offset",offset).put("frames",shot.frames).put("fps",take.fps))
                        identity?.let{source.put("anchor",hex(it))}
                        if(characterAnchors.length()>0)source.put("characterAnchors",characterAnchors)
                        keys.attach(source,offset)
                        if(closureStart>=0&&offset>=closureStart){
                            val from=closingFrom?:checkNotNull(previous).copyOfRange(stride,2*stride).also{closingFrom=it}
                            source.put("keys",JSONObject().put("from",hex(from)).put("to",hex(checkNotNull(openingPlane)))
                                .put("duration",shot.frames-closureStart+1).put("offset",offset-closureStart+1))
                        }
                        if(take.studioKeyContinuity&&source.has("keys"))source.put("registeredDrawingResidual",JSONObject().put("schema",E04Take.KEY_CONTINUITY).put("consumedDirectionFrames",direction.end-offset))
                        shot.transport?.let{source.put("transport",it.json())}
                        previous?.let{source.put("previous",hex(it)).put("recall",take.recall)}
                        if(shot.surface==null&&!openingOnly)history?.request(Math.addExact(first,offset),identity,previous,
                            availableHistoryMemory(),signal::throwIfCanceled)?.let{source.put("appearanceHistory",it)}
                        script?.let{source.put("writing",it.put("offset",offset))}
                        bindRetimingPolicy(source)
                        val clip=plate(base,source,stride,window,previous!=null,writing,transport,::invoke)
                        if(!openingOnly)clip.direction?.let{directionalWindows++;heldoutDirectionalBefore+=it.getDouble("heldoutRegionalDirectionalLossBefore");heldoutDirectionalAfter+=it.getDouble("heldoutRegionalDirectionalLossAfter")}
                        if(!openingOnly)clip.adaptiveMotion?.let{
                            adaptiveWindows++
                            if(it.getBoolean("clockChanged"))adaptiveClockWindows++
                            adaptiveVerifiedCells=Math.addExact(adaptiveVerifiedCells,it.getLong("verifiedAdaptiveRegistrationCellUses"))
                            adaptiveTracks=Math.addExact(adaptiveTracks,it.getLong("completeActualRecipientTracks"))
                        }
                        if(identity==null)identity=clip.bytes.copyOfRange(0,stride)
                        // Consume only actual frames inside this direction's
                        // interval. The unused decoder tail is not a new
                        // motion history or an extra published frame.
                        val available=minOf(clip.frames,direction.end-offset,if(closureStart>=0&&offset<closureStart)closureStart-offset else Int.MAX_VALUE)
                        val emitted=keys.emitted(if(available==clip.frames)clip.bytes else clip.bytes.copyOf(available*stride))
                        if(openingOnly)break
                        val count=minOf(limit-offset,emitted.size/stride)
                        val used=if(count*stride==emitted.size)emitted else emitted.copyOf(count*stride)
                        if(generatedClosure&&first==0&&offset==0){openingPlane=used.copyOfRange(0,stride)}
                        if(closureStart>=0&&offset+count==shot.frames){
                            require(used.copyOfRange(used.size-stride,used.size).contentEquals(checkNotNull(openingPlane))){"The learned closing motion has not returned to the generated opening plane."}
                            loopSourceClosed=true
                        }
                        if(shot.surface==null)history?.observe(used,Math.addExact(first,offset),signal::throwIfCanceled)
                        if(offset+count<limit)previous=keys.prior(previous,used)
                        if(draft==null&&(take.studioRigTimeline&&prior==null||causalCuts&&(incomingPlane||outgoingPlane)))
                            sharedPlateTail=NexusAnimationRigTimeline.tail(sharedPlateTail,used,stride)
                        plates.update(used)
                        stage?.prepareWindow(offset,count)
                        val camera=shot.camera(offset,count,stage?.target)
                        val surface=mesh?.project(base,camera,signal,::invoke,report)
                        val projectedPlates=if(screenFields.isEmpty())used else used.copyOf().also{composed->
                            repeat(count){j->
                                val clock=Math.addExact(first,Math.addExact(offset,j))
                                val rest=used.copyOfRange(j*stride,(j+1)*stride);val restSha=sha(rest)
                                val displacements=if(take.studioScreenComposition)
                                    checkNotNull(screenComposition).displacements(clock)else JSONArray().apply{
                                    for(k in 0 until 16){val values=screenFields.mapNotNull{it.positions[clock][k]}
                                        put(if(values.isEmpty())JSONObject.NULL else JSONArray(listOf(values.sumOf{it[0]},values.sumOf{it[1]})))}}
                                val response=invoke(JSONObject().put("mode","authored-screen-motion").put("outputWidth",width).put("outputHeight",height)
                                    .put("restRgba",hex(rest)).put("restSha256",restSha).put("displacements",displacements).put("fieldFrame",clock).apply{if(take.studioScreenComposition)put("learnedPlateFallback","geometric-coverage/1")})
                                require(response.getString("projection")==E04Take.AUTHORED_SCREEN&&response.getInt("fieldFrame")==clock&&
                                    response.getString("restSha256")==restSha&&!response.getBoolean("inventedSourcePixels")&&p.canonical(response.getJSONArray("displacements"))==p.canonical(displacements))
                                val warped=unpack(response.getString("orderedRgba"),stride);require(sha(warped)==response.getString("sha256"))
                                val missing=response.getJSONArray("unobservedPixels").getLong(0);require(missing in 0..stride.toLong()/4)
                                if(take.studioScreenComposition){
                                    require(response.getString("learnedPlateFallback")=="geometric-coverage/1"&&response.getLong("retainedUnobservedPlatePixels")==missing)
                                    if(screenAnchors.binarySearch(clock)>=0){require(warped.contentEquals(rest)){"The exact authored animation key was displaced"};screenAnchorsChecked++}
                                    warped.copyInto(composed,j*stride)
                                }else{
                                    // Historical admitted takes keep their exact older compositing semantics.
                                    for(at in 0 until stride step 4)if(warped[at+3].toInt()!=0)System.arraycopy(warped,at,composed,j*stride+at,4)
                                }
                                screenGaps=Math.addExact(screenGaps,missing);screenFrames++;screenEvidence.update(p.utf8(restSha+response.getString("sha256")+p.canonical(displacements)))
                            }
                        }
                        val projection=invoke(camera.put("plates",hex(projectedPlates)).put("layers",stage?.input)
                            .put("surface",surface))
                        val backdrop=unpack(projection.getString("orderedRgba"),used.size)
                        require(sha(backdrop)==projection.getString("sha256"))
                        val pixels=general?.composite(offset,count,width,height,take.fps,backdrop,::invoke)?:backdrop
                        if(generatedClosure&&first==0&&offset==0)openingCoarse=pixels.copyOfRange(0,stride)
                        if(closureStart>=0&&offset+count==shot.frames){
                            require(pixels.copyOfRange(pixels.size-stride,pixels.size).contentEquals(checkNotNull(openingCoarse))){"The rendered camera/motion does not close on the opening picture."}
                            loopCoarseClosed=true
                        }
                        if(bracket)require(pixels.contentEquals(used)){"Neutral projection changed a measured plate."}
                        if(mesh==null){
                            require(!projection.has("surfaceEvidence")&&projection.getString("projection")==
                                if(stage==null)"perspective-z0-plane/1" else E04Stage.SCHEMA)
                        }else mesh.observe(projection,checkNotNull(surface),count)
                        if(stage==null)require(!projection.has("stageEvidence"))else stage.observe(projection,offset,count)
                        val missing=projection.getJSONArray("unobservedPixels");require(missing.length()==count)
                        if(detail!=null){
                            val detailReceipt=NexusAnimationDetail.render(detail,base,pixels,count,direction.text,semantic,pin.sha,seed,
                                take.studioSteps?:layout.getInt("flowSteps"),signal,::invoke,report,::emit,detailBoundary)
                            detailDigest.update(p.utf8(p.canonical(detailReceipt)));detailWindows++
                            detailReceipt.optJSONArray("temporalBoundaryEvidence")?.let{rows->for(k in 0 until rows.length()){
                                val seam=rows.getJSONObject(k);if(seam.optBoolean("resourceDeferred")){detailDeferred++;continue}
                                detailSeams++;if(seam.getBoolean("accepted"))detailAccepted++
                                detailCells=Math.addExact(detailCells,seam.getLong("reciprocalCells"));detailBefore=Math.addExact(detailBefore,seam.getLong("residualLossBefore"));detailAfter=Math.addExact(detailAfter,seam.getLong("residualLossEmitted"))
                            }}
                        }
                        repeat(count){j->
                            val missingPixels=missing.getLong(j)
                            require(missingPixels in 0 until stride.toLong()/4)
                            if(route!=null)require(missingPixels==0L){"Reviewed production requires complete camera coverage. Adjust the framing or open the general Director."}
                            gaps=Math.addExact(gaps,missingPixels)
                            val parentFrame=prior?.next()
                            val frame=pixels.copyOfRange(stride*j,stride*(j+1))
                            if(guard!=null){
                                val original=checkNotNull(parentFrame)
                                val mask=if(guard.scope.needsMask(offset+j)){
                                    NexusPhoneBudget.ready(c,signal)
                                    NexusAnimationRepair.localize(base,shot,offset+j,original,script,::invoke)
                                }else null
                                guard.enforce(offset+j,original,frame,mask){signal.throwIfCanceled()}
                            }
                            if(detail==null)emit(frame)
                        }
                        done+=count;offset+=count
                    }
                    if(openingOnly)continue
                    val promoted=promotion?.finish(sha(checkNotNull(identity)))
                    unseen=Math.addExact(unseen,gaps)
                    if(draft!=null){
                        require(offset==draft.frames&&done==draft.frames)
                        stage?.evidence(limit)
                        mesh?.evidence(limit,signal)
                        general?.evidence(limit)
                        continue
                    }
                    val terminalPlane=if(outgoingPlane)sharedPlateTail?.let{retainPlane(shot,it)}else null
                    val terminalHistory=if(outgoingPlane&&observedHistory)retainHistory(shot)else null
                    if(observedHistory&&!outgoingPlane)history?.clear()
                    if(causalCuts&&!outgoingPlane)sharedPlateTail=null
                    shotEvidence.put(keys.finish(JSONObject().put("id",shot.id).put("frames",shot.frames)
                        .put("matchedDraft",promoted)
                        .put("repair",guard?.evidence(checkNotNull(parent).saved.sha))
                        .put("writing",writing?.result())
                        .put("transport",transport?.finish())
                        .put("stage",stage?.evidence(shot.frames)).put("surface",mesh?.evidence(shot.frames,signal)).put("generalRig",general?.evidence(shot.frames))
                        .apply{if(boundary!=null)put("precedingSourcePlaneSha256",sha(boundary));if(terminalPlane!=null)put("terminalSourcePlane",terminalPlane);if(terminalHistory!=null)put("terminalAppearanceHistory",terminalHistory)}.put("coverageGaps",gaps).put("rgbaSha256",p.hex(content.digest()))
                        .apply{if(directionalWindows>0)put("directionalMotionAlignment",JSONObject().put("acceptedWindows",directionalWindows).put("heldoutRegionalDirectionalLossBefore",heldoutDirectionalBefore).put("heldoutRegionalDirectionalLossAfter",heldoutDirectionalAfter).put("sourceWindowAlignmentOnly",true))
                            if(adaptiveWindows>0)put("adaptiveMotionAlignment",JSONObject().put("observedWindows",adaptiveWindows)
                                .put("acceptedLocalClockWindows",adaptiveClockWindows).put("completeRecipientTrackUses",adaptiveTracks)
                                .put("verifiedAdaptiveRegistrationCellUses",adaptiveVerifiedCells)
                                .put("sourceWindowAlignmentOnly",true).put("semanticIdentityEstablished",false))}
                        .put("plateSha256",p.hex(plates.digest())).put("keyIn",shot.keyIn?.json()).put("keyOut",shot.keyOut?.json())
                        .apply{if(screenFrames>0)put("composedScreenMotion",JSONObject().put("schema","nexus.e04.learned-screen-composition/1").put("lawSources",JSONArray(composedScreen.map(NexusResponsiveMotion::pin))).put("frames",screenFrames).put("unobservedTransformPixels",screenGaps).put("digest",p.hex(screenEvidence.digest())).put("semanticCorrespondenceEstablished",false).apply{if(take.studioScreenComposition)put("composition",NexusScreenMotionComposition.SCHEMA).put("unobservedRaysUseCurrentLearnedPlate",true).put("exactAnchorFramesVerified",screenAnchorsChecked)});semantic?.let{put("nativeConstructionDigest",p.digest(it))};if(detail!=null)put("temporalDetail",JSONObject().put("windows",detailWindows).put("digest",p.hex(detailDigest.digest())).apply{if(take.studioDetailContinuity)put("boundary",JSONObject().put("schema",NexusAnimationDetail.Boundary.SCHEMA).put("comparedFrames",detailSeams).put("acceptedFrames",detailAccepted).put("resourceDeferred",detailDeferred).put("reciprocalCells",detailCells).put("residualLossBefore",detailBefore).put("residualLossEmitted",detailAfter).put("semanticIdentityEstablished",false))}) }))
                    methodology?.let{state->
                        val evidence=shotEvidence.getJSONObject(shotEvidence.length()-1)
                        state.advanceObserved("render-shot-"+(i+1),JSONObject().put("shot",shot.id).put("rgbaSha256",evidence.getString("rgbaSha256")),
                            JSONObject().put("renderedShotCount",i+1).put("renderedFrames",done).put("fps",take.fps)
                                .put("coverageGaps",unseen),::methodPlan)
                    }
                }
                history?.finish()
                prior?.finish()
                if(generatedClosure){
                    require(loopOutputCount==total&&loopSourceClosed&&loopCoarseClosed)
                    val opening=checkNotNull(openingPlane);val openingSha=sha(opening)
                    store.write(File(identities,openingSha),opening)
                    record.put("generatedLoopClosure",JSONObject().put("schema","learned-opening-closure/1").put("openingPlane",openingSha)
                        .put("openingOutput",sha(checkNotNull(openingOutput))).put("exactTerminalOutput",true)
                        .put("detailOpeningReused",loopDetailReused).put("learnedClosingFrames",take.shots.last().frames-2)
                        .put("semanticMotionOrArtisticQualityEstablished",false))
                }
                }
            }
            report("Checking the picture clock and every frame")
            require(animation.length()<=maximum)
            codec.readback(animation,proof){signal.throwIfCanceled()}
            methodology?.let{state->
                state.advanceObserved("verify-film-clock",JSONObject().put("orderedRgbaSha256",p.hex(proof)),
                    JSONObject().put("filmClockVerified",true).put("renderedFrames",pictureCount).put("fps",take.fps),::methodPlan)
                record.put("methodologyExecution",state.receipt())
            }

            if(draft!=null){
                NexusPhoneBudget.ready(c,signal)
                NexusAnimationDraft.save(base,key,take.shots[draft.index],codec,animation,proof,binding,
                    sha(checkNotNull(identity)),unseen){signal.throwIfCanceled()}
                return@readAnimation
            }
            val encodedHash=MessageDigest.getInstance("SHA-256")
            val extent=animation.length()
            animation.inputStream().use{input->
                val bytes=ByteArray(131072)
                var read=0L
                while(read<extent){
                    signal.throwIfCanceled()
                    val n=input.read(bytes,0,minOf(bytes.size.toLong(),extent-read).toInt())
                    require(n>0)
                    encodedHash.update(bytes,0,n);read+=n
                }
                require(input.read()==-1)
            }
            record.put("encodedApngSha256",p.hex(encodedHash.digest()))
            if(take.cues.isNotEmpty()){
                val remaining=minOf(grant,NexusCreatorSpans.STORAGE_LIMIT)-animation.length()
                record.put("movie",NexusAnimationMovie.render(c,base,take,animation,codec,proof,
                    record.getString("encodedApngSha256"),remaining,signal,::invoke,report))
            }
            store.write(File(identities,sha(checkNotNull(identity))),checkNotNull(identity))
            record.put("orderedRgbaSha256",p.hex(proof)).put("shotEvidence",shotEvidence)
                .put("coverageGaps",unseen).put("exactTiming",true).put("opaque",opaque)
                .put("projection",when{
                    authoredMotion->E04Take.AUTHORED_SCREEN
                    take.shots.any{it.surface?.generalRigStage==true}->"native-general-rig-stage/1"
                    take.shots.any{it.surface?.generalRigClip!=null}->"native-general-rig-layer/1"
                    take.shots.any{it.surface?.skin!=null}->E04Rig.PROJECTION
                    take.shots.any{it.surface!=null}->NexusAnimationSurface.SCHEMA
                    take.shots.any{it.layers.isNotEmpty()}->E04Stage.SCHEMA
                    else->"perspective-z0-plane/1"
                })
                .put("identityReference",sha(checkNotNull(identity)))
            current()
            approvedTask?.verify(native,signal)
            val checked=NexusAnimationPublication.adopt(base,key,animation,scratch,signal)
            try{
                NexusAnimationPublication.seal(base,pin,take,key,checked,record,signal)
            }finally{
                // If sealing committed before the interruption, preserve
                // both names needed by the exact recovery path.
                if(!NexusAnimationPublication.pending(base,key)&&checked.canonicalFile==checked)checked.delete()
            }
            signal.throwIfCanceled()
            val id=NexusIntegratedResults.retainSequence(c,pin,checked,take.name,record,signal,
                beforePublish=beforePublish)
            store.write(File(store.directory(base,"published"),key),p.utf8(id))
            checked.delete()
            NexusAnimationPublication.complete(base,key)
            if(unseen>0)report("$unseen projected samples fell outside the scene before any protected pixels were restored.")
            }
        }
        key
    }
}
