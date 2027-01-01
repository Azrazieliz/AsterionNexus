package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

/** Independent ordinary Writing intent. The native executable actually
 * determines the premise, language and useful extent. Its two verified
 * planning receipts are retained before any section starts. No visible
 * prompt, fixed chapter count, or mandatory intermediary is used. */
internal object NexusAstraWritingPlanning {
    private val p=NexusCorpusProtocol
    data class Draft(val id:String,val kind:NexusWritingCreative.Kind,val genres:List<String>,
                     val sources:List<NexusWritingCreative.Source>,val prior:NexusWritingSequence.Parent?=null){
        init{require(p.uuid.matches(id));require(sources.map{it.namespace}.distinct().size==sources.size)}
        fun wire()=JSONObject().put("id",id).put("kind",kind.wire).put("genres",JSONArray(genres))
            .put("sources",JSONArray(sources.map{it.wire()})).apply{prior?.let{put("prior",it.json())}}
        companion object {
            fun read(row:JSONObject):Draft {
                val genres=row.getJSONArray("genres");val sources=row.getJSONArray("sources")
                return Draft(row.getString("id"),NexusWritingCreative.Kind.read(row.getString("kind")),
                    List(genres.length()){genres.getString(it)},List(sources.length()){NexusWritingCreative.Source.read(sources.getJSONObject(it))},
                    row.optJSONObject("prior")?.let{NexusWritingSequence.Parent.read(it)})
            }
        }
    }
    fun file(c:Context,id:String):AtomicFile {
        require(p.uuid.matches(id))
        val root=File(c.noBackupFilesDir.canonicalFile,"astra-writing-intents")
        require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        return AtomicFile(File(root,"$id.json").also{require(it.canonicalFile==it)})
    }
    fun pin(c:Context,profile:String,signal:CancellationSignal):NexusPrivateReviewSource.Binding {
        signal.throwIfCanceled()
        val current=NexusIntegratedExecutables.reopenSavedGeneralEdition(c,profile,signal)
            ?:error("No approved $profile edition is available on this phone.")
        require(!current.candidate&&current.binding.profile==profile)
        NexusIntegratedExecutables.ordinaryOpening(c,current.binding,signal)
        return current.binding
    }
    /** An interrupted ordinary intent keeps its actual approved producer.
     * A later training promotion must not replace the retained manuscript's
     * exact revision. New intents use the current general edition. */
    fun pinForDraft(c:Context,draft:Draft,project:String,selected:NexusPrivateReviewSource.Binding?,
                    signal:CancellationSignal):NexusPrivateReviewSource.Binding{
        signal.throwIfCanceled()
        val owner=NexusPhoneReview.load(file(c,draft.id))?.optJSONObject("owner")
        if(owner!=null){
            require(p.same(owner.getJSONObject("draft"),draft.wire())&&owner.getString("project")==project)
            val exact=NexusIntegratedExecutables.retainedBinding(c,"E07",owner.getString("producer"))
            require(exact.revision==owner.getString("revision")&&(selected==null||selected==exact))
            require(!NexusIntegratedExecutables.retained(c,exact).candidate)
            require(NexusMeasuredProduction.current(c,exact,null)==null)
            NexusIntegratedExecutables.file(c,exact,signal)
            return exact
        }
        return selected?.also{exact->
            require(exact.profile=="E07"&&exact.kind=="integrated")
            NexusIntegratedExecutables.ordinaryOpening(c,exact,signal)
        }?:pin(c,"E07",signal)
    }
    private fun prior(c:Context,ref:NexusWritingSequence.Parent,signal:CancellationSignal):Pair<NexusIntegratedResults.Saved,File>{
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath("E07").appendPath(ref.id).appendPath(ref.file).build()
        val actual=NexusIntegratedResults.resolve(c,uri)
        require(NexusWritingSequence.Parent.from(actual.first)==ref){"The selected manuscript revision is unavailable."}
        NexusIntegratedResults.verify(actual.second,actual.first,signal)
        return actual
    }
    /** Bounded continuation context is an exact suffix of the actual
     * retained manuscript, aligned to a UTF-8 code point. The immutable
     * parent identity remains on the resulting creative request. */
    private fun passage(c:Context,ref:NexusWritingSequence.Parent,signal:CancellationSignal):String {
        val (_,file)=prior(c,ref,signal)
        val budget=(NexusIntegratedExecutables.writingWindow(c).first/5).coerceAtLeast(1)
        val extent=minOf(file.length(),budget.toLong()).toInt()
        return RandomAccessFile(file,"r").use{r->
            val start=r.length()-extent;r.seek(start)
            val bytes=ByteArray(extent);r.readFully(bytes)
            var first=0
            if(start>0)while(first<bytes.size&&(bytes[first].toInt() and 0xc0) == 0x80)first++
            signal.throwIfCanceled()
            String(bytes,first,bytes.size-first,StandardCharsets.UTF_8)
        }
    }
    private fun verified(row:JSONObject,pin:NexusPrivateReviewSource.Binding):JSONObject{
        require(row.getString("schema")=="asterion.writing-section/1"&&row.getString("revision")==pin.revision&&row.getString("namespace")==pin.namespace&&
            !row.getBoolean("canonicalWrite")&&!row.getBoolean("qualityAccepted")&&
            row.getString("text").isNotBlank()&&p.digest(row.getString("text"))==row.getString("literalSha256")&&
            p.sha.matches(row.getString("operationDigest"))&&p.sha.matches(row.getString("capturedSha256")))
        return row
    }
    fun request(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,draft:Draft,signal:CancellationSignal,
                progress:(String)->Unit):NexusWritingCreative.Request=NexusPhoneBudget.exclusive(c,signal){
        require(pin.profile=="E07"&&pin.kind=="integrated")
        val owner=JSONObject().put("schema","nexus.astra-writing-intent/1").put("draft",draft.wire())
            .put("producer",pin.sha).put("revision",pin.revision).put("project",project)
        val journal=file(c,draft.id)
        val retained=NexusPhoneReview.load(journal)
        val state=retained?:JSONObject().put("owner",owner)
        require(p.same(state.getJSONObject("owner"),owner)){"The saved intent belongs to another exact edition or selection."}
        if(retained==null)NexusPhoneReview.save(journal,state)
        val selected=rows(c,draft,project,true)
        val knowledge=NexusVisualKnowledge.production(c,"E07",selected,signal)
        val continuity=draft.prior?.let{passage(c,it,signal)}
        state.optJSONObject("request")?.let{saved->
            val request=NexusWritingCreative.Request.read(saved)
            require(request.creation==draft.id&&request.kind==draft.kind&&request.genres==draft.genres&&
                request.sources==draft.sources&&request.continuity==draft.prior)
            return@exclusive request
        }
        fun native(brief:String,control:Boolean=false):JSONObject=NexusVisualKnowledge.read(c,pin,signal){engine->
            val route=NexusTextSpecialistRouting.plan(engine,pin)
            // Numerical extent is a private execution datum, not a prose
            // passage subject to a selected creative methodology's scores.
            val relevant=if(control)JSONArray().apply{
                for(i in 0 until knowledge.length()){
                    val row=knowledge.getJSONObject(i)
                    if(row.has("relations"))put(JSONObject(row.toString()).apply{
                        remove("writtenPolicy");remove("writtenSourceSha256");remove("authoredProcedureIntent");remove("procedureAlternatives")
                    })
                }
            }else knowledge
            val input=JSONObject().put("method","nativeWritingSection").put("expected",pin.revision).put("mode","open")
                .put("brief",brief).put("knowledge",relevant).put("retainNarrativeSemantic",true)
                .put("writingContext",JSONObject().put("phase",if(control)"extent" else "outline").put("kind",draft.kind.wire).put("genres",JSONArray(draft.genres)))
            route?.let{input.put("textSpecialistRoute",it)}
            val response=verified(JSONObject(engine.request(input.toString())),pin)
            NexusTextSpecialistRouting.writingReceipt(route,response)
            response
        }
        fun preserveAttempt(key:String,previous:JSONObject){
            val history=state.optJSONArray(key+"Attempts")?:JSONArray()
            history.put(previous);state.put(key+"Attempts",history)
            NexusPhoneReview.save(journal,state)
        }
        val previousConcept=state.optJSONObject("concept")?.let{verified(it,pin)}
        val concept=previousConcept?.takeIf{it.getBoolean("complete")}?:run{
            progress("Developing an original "+draft.kind.title.lowercase(java.util.Locale.ROOT)+"…")
            val brief=buildString{
                append(draft.kind.direction)
                append(" Independently invent the work, including an original title on the first line and a coherent creative premise. Choose its language, names, culture, scope and style according to the particular work, not the interface language.")
                if(draft.genres.isNotEmpty())append("\nSelected genres: ").append(draft.genres.joinToString(", "))
                if(continuity!=null)append("\nContinue from this exact retained manuscript passage without changing its established events:\n").append(continuity)
                previousConcept?.let{append("\nThe previous retained premise was unfinished. Complete its creative development without discarding the established details:\n").append(it.getString("text"))}
            }
            previousConcept?.let{preserveAttempt("concept",it)}
            native(brief).also{state.put("concept",it);NexusPhoneReview.save(journal,state)}
        }
        require(concept.getBoolean("complete")){"Native ideation has not completed; the exact proposed premise is retained."}
        val literal=concept.getString("text")
        val previousExtent=state.optJSONObject("extent")?.let{verified(it,pin)}
        val extent=previousExtent?.takeIf{NexusOriginalInitiative.positiveExtent(it)!=null}?:run{
            progress("Planning the work’s complete extent…")
            previousExtent?.let{preserveAttempt("extent",it)}
            val repair=previousExtent?.let{"\nThe previous internal extent answer could not be verified as one positive integer. Correct this numerical datum only."}.orEmpty()
            native("Decide the useful number of ordered writing sections for this particular "+draft.kind.title+
                ". No predetermined length. Return only the positive integer as an internal execution datum, distinct from the manuscript. Concept: "+literal+repair,control=true)
                .also{state.put("extent",it);NexusPhoneReview.save(journal,state)}
        }
        val count=NexusOriginalInitiative.positiveExtent(extent)
            ?:error("Native planning did not establish the work's extent. The concept and evidence remain retained.")
        val title=literal.lineSequence().firstOrNull{it.isNotBlank()}?.trim()?.takeIf{it.isNotBlank()}
        val idea=literal+(continuity?.let{"\nPrevious exact manuscript passage:\n"+it}.orEmpty())
        val built=NexusWritingCreative.Request(draft.kind,draft.genres,idea,count,draft.sources,draft.id,title,draft.prior)
        state.put("request",built.wire());NexusPhoneReview.save(journal,state)
        built
    }
    fun rows(c:Context,draft:Draft,project:String,current:Boolean):List<JSONObject> = draft.sources.map{source->
        val row=NexusKnowledgeFiles.resolve(c,source.namespace,source.sha)
        require(NexusWritingCreative.Source.read(row)==source&&NexusVisualKnowledge.accepts(row,"E07")&&
            row.optString("project").let{it.isBlank()||project.isBlank()||it==project})
        if(current)NexusKnowledgeFiles.file(c,NexusKnowledgeFiles.binding(row))
        row
    }
    fun saved(c:Context,pin:NexusPrivateReviewSource.Binding,native:JSONObject,signal:CancellationSignal):
        NexusIntegratedResults.Saved{
        val id=java.util.UUID.nameUUIDFromBytes(p.utf8("E07/"+pin.sha+"/"+native.getString("plan"))).toString()
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath("E07").appendPath(id).appendPath("output-0.txt").build()
        val (saved,file)=NexusIntegratedResults.resolve(c,uri)
        require(saved.producer==pin.sha&&saved.revision==pin.revision&&saved.sha==native.getString("literalSha256"))
        NexusAnimationWriting.index(native,saved);NexusIntegratedResults.verify(file,saved,signal)
        return saved
    }
}
