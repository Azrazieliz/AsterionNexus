package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import com.ailm.android.runtime.StandaloneRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A separate raw encoder concept edition. Train/query uses only actual
 * explicit reviewed labels and original bytes. Full E08 identity confidence,
 * localization, classification and canonical filing remain independent. */
internal object NexusE08RawApertures{
    private val p=NexusCorpusProtocol
    private fun store(c:Context)=AtomicFile(File(c.noBackupFilesDir.canonicalFile,"nexus-e08-raw-apertures.json"))
    private fun parent(c:Context)=NexusE08VisualTraining.head(c)
    fun status(c:Context)=c.getSharedPreferences("nexus-e08-raw-aperture-state",Context.MODE_PRIVATE).getString("message",null)
    fun afterRaw(c:Context,signal:CancellationSignal){
        c.getSharedPreferences("nexus-e08-raw-aperture-state",Context.MODE_PRIVATE).edit()
            .putString("message","Acquiring partial semantics from verified existing Review apertures…").commit()
        val message=try{train(c,signal)}catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(e:Exception){signal.throwIfCanceled();"Partial reviewed-aperture acquisition unavailable: "+(e.message?.take(180)?:"check current source and native resources")}
        c.getSharedPreferences("nexus-e08-raw-aperture-state",Context.MODE_PRIVATE).edit().putString("message",message).commit()
    }
    private fun stamp(pin:NexusPrivateReviewSource.Binding)=JSONObject().put("namespace",pin.namespace).put("revision",pin.revision).put("sha",pin.sha)
    private fun codec(raw:ByteArray):String=when{
        raw.size>=8&&p.hex(raw.copyOfRange(0,8))=="89504e470d0a1a0a"->"png"
        raw.size>=3&&p.hex(raw.copyOfRange(0,3))=="ffd8ff"->"jpeg"
        raw.size>=12&&String(raw,0,4,Charsets.US_ASCII)=="RIFF"&&String(raw,8,4,Charsets.US_ASCII)=="WEBP"->"webp"
        else->error("Exact reviewed original codec unavailable")
    }
    private fun codec(file:File):String=file.inputStream().use{input->
        val prefix=ByteArray(12);java.io.DataInputStream(input).readFully(prefix);codec(prefix)
    }
    private fun signedRows(c:Context,signal:CancellationSignal)=NexusCoreRecognitionNative(c).rawReviewTerms(StandaloneRuntime.e08RawReviewedApertures(),signal)
    private fun sameRows(rows:List<JSONObject>)=p.digest(JSONArray(rows).toString())
    private fun currentRows(c:Context,row:JSONObject,signal:CancellationSignal):List<JSONObject>?{
        val head=parent(c)?:return null
        if(row.optString("checkpoint")!=head.optString("checkpointSha256"))return null
        val pins=row.optJSONArray("sourcePins")?:return null
        for(i in 0 until pins.length()){
            val pin=pins.getJSONObject(i)
            if(!StandaloneRuntime.e08SemanticOriginalCurrent(StandaloneRuntime.E08SemanticOriginal(pin.getInt("imageId"),
                    pin.getString("sha"),pin.getLong("bytes"))))return null
        }
        val (taxonomy,rows)=signedRows(c,signal)
        return rows.takeIf{p.same(row.getJSONObject("taxonomy"),stamp(taxonomy))&&row.getString("reviewDigest")==sameRows(rows)}
    }
    private fun current(c:Context,row:JSONObject,signal:CancellationSignal)=currentRows(c,row,signal)!=null
    /** Exact native fields are immutable with respect to Review corrections.
     * Each independently emitted page is device-signed, and belongs to the
     * raw request/checkpoint and original SHA, not to an old label, group
     * assignment or holdout. The signed current original pin is still
     * verified before the page is used by a newly signed fitting request. */
    private fun fieldFile(c:Context,head:JSONObject,sha:String):AtomicFile{
        val checkpoint=head.getString("checkpointSha256")
        require(p.sha.matches(checkpoint)&&p.sha.matches(sha))
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-e08-raw-fields")
        require(root.canonicalFile==root.absoluteFile&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        val folder=File(root,checkpoint)
        require(folder.canonicalFile==folder.absoluteFile&&(folder.isDirectory||folder.mkdir()||folder.isDirectory))
        return AtomicFile(File(folder,sha+".json"))
    }
    private fun savedField(c:Context,head:JSONObject,source:StandaloneRuntime.E08SemanticOriginal,extent:JSONArray,
                           signal:CancellationSignal):JSONObject?{
        signal.throwIfCanceled()
        val path=fieldFile(c,head,source.sha)
        val saved=try{NexusPhoneReview.load(path,maximumBytes=NexusJournalWire.request.toLong()+1024)}
        catch(e:android.os.OperationCanceledException){throw e}
        catch(_:Exception){null}?:return null
        require(StandaloneRuntime.e08SemanticOriginalCurrent(source))
        val page=saved.optJSONObject("fieldPage")?:return null
        return saved.takeIf{it.optString("rawCheckpointSha256")==head.getString("checkpointSha256")&&
            it.optString("rawRequestSha256")==head.getString("requestSha256")&&
            it.optBoolean("reviewOnly")&&!it.optBoolean("calibrated")&&!it.optBoolean("canonicalWrite")&&
            !it.optBoolean("automaticFilingAuthority")&&
            page.optString("schema")=="asterion.e08-raw-original-field/1"&&page.optString("source")==source.sha&&
            page.optString("edition")==it.optString("edition")&&page.optJSONArray("extent")?.toString()==extent.toString()}
    }
    private fun cachedField(c:Context,head:JSONObject,source:StandaloneRuntime.E08SemanticOriginal,extent:JSONArray,signal:CancellationSignal):JSONObject?=
        savedField(c,head,source,extent,signal)?.getJSONObject("fieldPage")
    private fun acquireField(c:Context,head:JSONObject,source:StandaloneRuntime.E08SemanticOriginal,extent:JSONArray,signal:CancellationSignal,maximum:Long,
                             rawWitnessRequired:Boolean=false):JSONObject{
        savedField(c,head,source,extent,signal)?.let{saved->
            if(!rawWitnessRequired||namedWitness(saved,head,source,extent)!=null)return saved.getJSONObject("fieldPage")
        }
        var pixelWitness:String?=null
        val result=StandaloneRuntime.withE08SemanticOriginalFile(source,NexusPhoneBudget.spendable(c.cacheDir),signal){file->
            if(rawWitnessRequired){
                val orientation=android.media.ExifInterface(file.absolutePath).getAttribute(android.media.ExifInterface.TAG_ORIENTATION)
                require(orientation==null||orientation.toIntOrNull()==android.media.ExifInterface.ORIENTATION_NORMAL){
                    "Independent region annotation uses unrotated original coordinates"}
                val (w,h)=NexusE08VisualSamples.extent(file,signal)
                require(extent.length()==2&&extent.getLong(0)==h.toLong()&&extent.getLong(1)==w.toLong())
                val sampled=NexusE08VisualSamples.aperture(file,w,h,NexusE08VisualApertures.Rect(0,0,w,h))
                pixelWitness=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(sampled))
            }
            val original=JSONObject().put("source",source.sha).put("codec",codec(file)).put("extent",extent)
            val payload=JSONObject().put("schema","asterion.e08-raw-aperture-extract/1").put("canonicalWrite",false)
                .put("originals",JSONArray().put(original))
            NexusCreatorTraining.rawRecognitionApertures(c,head,payload,signal,originalFile=file)
        }
        val page=result.getJSONObject("fieldPage")
        require(page.getString("source")==source.sha&&page.getString("edition")==result.getString("edition")&&
            page.getJSONArray("extent").toString()==extent.toString()&&StandaloneRuntime.e08SemanticOriginalCurrent(source))
        pixelWitness?.let{pixel->
            result.put("independentRawWitness",JSONObject().put("schema","nexus.e08-independent-raw-witness/1")
                .put("source",source.sha).put("bytes",source.bytes).put("extent",extent)
                .put("coordinateFrame","original-top-left-y-down-unrotated").put("sampledRasterSha256",pixel)
                .put("fieldSha256",page.getString("fieldSha256")).put("fieldDigest",p.digest(page))
                .put("rawCheckpointSha256",head.getString("checkpointSha256")).put("rawRequestSha256",head.getString("requestSha256"))
                .put("semanticGroundTruth",false).put("canonicalWrite",false))
        }
        val file=fieldFile(c,head,source.sha)
        // Do not fill the phone merely to retain an optimization. Current
        // fit can still use the freshly measured field if caching is unsafe.
        if(NexusPhoneBudget.spendable(file.baseFile.parentFile!!)>p.utf8(result.toString()).size.toLong()+4096L){
            try{NexusPhoneReview.save(file,result,maximumBytes=NexusJournalWire.request)}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:java.io.IOException){signal.throwIfCanceled()} // Optional cache, original measurement remains usable.
        }
        return page
    }
    fun train(c:Context,signal:CancellationSignal):String{
        val head=parent(c)?:return "No raw visual acquisition checkpoint yet."
        val (taxonomy,rows)=signedRows(c,signal)
        if(rows.isEmpty())return "No verified existing subject-aperture labels under the current K07. Raw visual learning is not semantic identification."
        val reviewDigest=sameRows(rows)
        NexusPhoneReview.load(store(c),maximumBytes=NexusJournalWire.request.toLong()+1024)?.takeIf{it.getString("checkpoint")==head.getString("checkpointSha256")&&
            it.getString("reviewDigest")==reviewDigest&&p.same(it.getJSONObject("taxonomy"),stamp(taxonomy))&&
            it.optJSONObject("result")?.optString("spatialContrastEdition")=="streamed-group-modes/2"&&
            it.optJSONObject("result")?.optBoolean("streamedSpatialResourceDeferred")!=true&&it.optString("fieldAcquisition")=="joint-paged-original-fields/1"&&
            it.optJSONArray("sourcePins")?.length()==rows.map{r->r.getString("source_sha")}.distinct().size&&current(c,it,signal)}?.let{return it.getString("message")}
        val maximum=NexusJournalWire.request.toLong()
        val originals=mutableListOf<JSONObject>()
        val pins=JSONArray()
        val available=rows.groupBy{it.getString("source_sha")}
        // Acquire/cache every verified original first. Retain only its
        // small live teaching metadata in memory, then jointly fit exact
        // pages under the signed native work storage grant. No SHA prefix,
        // term-frequency selection or independently fitted cohort replaces
        // the complete available evidence population.
        val sources=mutableMapOf<String,StandaloneRuntime.E08SemanticOriginal>()
        for((sha,review) in available.toSortedMap()){
            signal.throwIfCanceled()
            val extent=review.map{it.getJSONObject("source_support_json").getJSONArray("sourceExtent").toString()}.distinct()
            val groups=review.map{it.getString("qualificationGroup")}.distinct()
            if(extent.size!=1||groups.size!=1)continue
            val source=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)?:continue
            try{
                NexusVisualLessonVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
                NexusCreatorPersonalVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();continue}
            // If an otherwise eligible original cannot actually be
            // extracted, leave the prior model and durable completed
            // fields intact; next Train resumes instead of substituting a
            // lossy fit over whichever earlier pages happened to finish.
            acquireField(c,head,source,JSONArray(extent.single()),signal,maximum)
            // A fresh uncached page cannot survive into the later joint
            // read. Fail without changing the prior model rather than
            // silently omitting this observed original due to disk pressure.
            require(cachedField(c,head,source,JSONArray(extent.single()),signal)!=null){
                "Insufficient local storage to retain the measured E08 original field for the joint fit."
            }
            originals.add(JSONObject().put("source",sha).put("qualificationGroup",groups.single())
                .put("extent",JSONArray(extent.single())).put("reviews",JSONArray(review)).put("partition","study"))
            sources[sha]=source
            pins.put(JSONObject().put("imageId",source.imageId).put("sha",source.sha).put("bytes",source.bytes))
        }
        if(originals.isEmpty())return "The reviewed originals need a larger exact source transport or an available Library source; no fabricated partial semantic targets were trained."
        // A whole group is withheld only when each of its explicit
        // term/polarity labels also occurs in another actual study group.
        fun keys(o:JSONObject):Set<Pair<String,Int>>{
            val a=o.getJSONArray("reviews");return (0 until a.length()).map{a.getJSONObject(it).let{r->r.getString("term") to r.getInt("positive")}}.toSet()
        }
        val grouped=originals.groupBy{it.getString("qualificationGroup")}
        val reserved=grouped.filterValues{items->items.any{NexusE08SemanticBootstrap.reserved(c,it.getString("source"))}}.keys
        reserved.forEach{g->grouped.getValue(g).forEach{it.put("partition","held")}}
        // Preserve actual study evidence for each observed polarity while
        // selecting held groups which add genuinely new evaluation labels.
        // One arbitrary held original often has only one polarity and
        // cannot test a local contrast. No fixed holdout count: stop when
        // no further independently observed label coverage can be added.
        val groupKeys=grouped.mapValues{(_,rows)->rows.flatMap(::keys).toSet()}
        val heldGroups=reserved.toMutableSet()
        val studyCounts=mutableMapOf<Pair<String,Int>,Int>()
        val termGroups=mutableMapOf<String,Int>()
        val heldKeys=reserved.flatMap{groupKeys.getValue(it)}.toMutableSet()
        for((g,evidence) in groupKeys)if(g !in heldGroups){
            evidence.forEach{key->studyCounts[key]=(studyCounts[key]?:0)+1}
            evidence.map{it.first}.distinct().forEach{term->termGroups[term]=(termGroups[term]?:0)+1}
        }
        val both=studyCounts.keys.groupBy{it.first}.filterValues{v->v.map{it.second}.distinct().size==2}.keys
        while(true){
            signal.throwIfCanceled()
            val candidate=groupKeys.entries.asSequence().filter{(g,observed)->
                g !in heldGroups&&observed.any{it !in heldKeys}&&observed.all{(studyCounts[it]?:0)>1}&&
                    observed.map{it.first}.distinct().all{term->term !in both||(termGroups[term]?:0)>2}
            }.sortedWith(compareByDescending<Map.Entry<String,Set<Pair<String,Int>>>>{(_,observed)->observed.count{it !in heldKeys}}
                .thenBy{(g,_)->p.digest("raw-review-hold:"+g)}).firstOrNull()?:break
            heldGroups.add(candidate.key)
            grouped.getValue(candidate.key).forEach{it.put("partition","held")}
            heldKeys.addAll(candidate.value)
            candidate.value.forEach{key->studyCounts[key]=checkNotNull(studyCounts[key])-1}
            candidate.value.map{it.first}.distinct().forEach{term->termGroups[term]=checkNotNull(termGroups[term])-1}
        }
        if(originals.none{it.getString("partition")=="study"})return "All currently available reviewed aperture originals are reserved for evaluation; a separate study original is needed."
        val payload=JSONObject().put("schema","asterion.e08-raw-aperture-paged-fit/1").put("canonicalWrite",false)
        val result=NexusCreatorTraining.rawRecognitionApertures(c,head,payload,signal,originals){metadata->
            val source=sources.getValue(metadata.getString("source"))
            require(StandaloneRuntime.e08SemanticOriginalCurrent(source))
            val field=checkNotNull(cachedField(c,head,source,metadata.getJSONArray("extent"),signal)){
                "The independently retained E08 field changed before the joint fit."
            }
            p.copy(metadata).put("cachedField",field)
        }
        val study=originals.count{it.getString("partition")=="study"};val testing=originals.size-study
        val model=result.getJSONObject("model")
        val spatial=model.optJSONObject("spatialContrast")?.optJSONArray("terms")
        val localized=spatial?.let{a->(0 until a.length()).count{a.getJSONObject(it).optBoolean("eligibleForTentativeRegions")}}?:0
        val message="Raw visual aperture concepts: ${model.getJSONArray("concepts").length()} from $study actual study originals; $testing disjoint label-evaluation originals. ${available.size-originals.size} originals deferred only by current source/evidence/extraction availability. Every available original entered the same joint fit. "+
            if(localized>0)"$localized local contrasts improved the matched whole-image control on observed held labels. Region suggestions are Review-only, not calibrated identity." else if(result.optBoolean("streamedSpatialResourceDeferred"))"Exact local group fitting could not finish within current resources; whole-image suggestions remain Review-only. Re-run Train when resources permit."
            else "No independently improved local contrast yet. Existing whole-image suggestions remain Review-only."
        val record=JSONObject().put("checkpoint",head.getString("checkpointSha256")).put("taxonomy",stamp(taxonomy))
            .put("reviewDigest",reviewDigest).put("fieldAcquisition","joint-paged-original-fields/1").put("sourcePins",pins).put("message",message).put("result",result)
        require(current(c,record,signal)){"Reviewed labels, taxonomy or raw checkpoint changed during extraction"}
        NexusPhoneReview.save(store(c),record,maximumBytes=NexusJournalWire.request)
        return message
    }
    /** Ordinary Core consumes a current, already acquired spatial contrast
     * only for actual visible/applicable unresolved signed families. There is
     * no fitting, raw training invocation, second cloud read, segmentation
     * claim or new semantic label in this route. */
    fun provisional(c:Context,file:File,sha:String,bytes:Long,taxonomy:NexusPrivateReviewSource.Binding,
                    families:Set<String>,signal:CancellationSignal,currentOriginal:()->Unit):JSONObject?{
        if(families.isEmpty()||!p.sha.matches(sha)||file.canonicalFile!=file||file.length()!=bytes)return null
        val modelRecord=NexusPhoneReview.load(store(c),maximumBytes=NexusJournalWire.request.toLong()+1024)?:return null
        if(!p.same(modelRecord.getJSONObject("taxonomy"),stamp(taxonomy)))return null
        val result=modelRecord.getJSONObject("result")
        val spatial=result.optJSONObject("model")?.optJSONObject("spatialContrast")?:return null
        val eligible=NexusRawAttributeEvidence.eligible(spatial,families)
        if(eligible.isEmpty())return null // no raw model work for ordinary resolved/unsupported families
        val head=parent(c)?:return null
        val actualRows=currentRows(c,modelRecord,signal)?:return null
        val terms=NexusRawAttributeEvidence.currentTerms(eligible,actualRows,taxonomy.namespace,result.getJSONArray("evaluated"))
        if(terms.isEmpty())return null
        val selected=JSONArray(terms.keys.sorted().map{eligible.getValue(it)})
        val localModel=p.copy(spatial).put("terms",selected)
        if(p.utf8(localModel.toString()).size>=NexusJournalWire.request-8192L)return null
        currentOriginal()
        val (w,h)=NexusE08VisualSamples.extent(file,signal)
        val extent=JSONArray(listOf(h,w))
        // Same raw reviewed field cache, if independently signed and current.
        // Otherwise measure the already staged exact Core original once.
        val sourcePin=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)
        val cached=sourcePin?.takeIf{it.bytes==bytes}?.let{cachedField(c,head,it,extent,signal)}
        val original=JSONObject().put("source",sha).put("qualificationGroup",StandaloneRuntime.e08ReviewSourceFamily(sha))
            .put("partition","query").put("extent",extent)
        if(cached!=null)original.put("cachedField",cached)
        else original.put("codec",codec(file))
        val output=NexusCreatorTraining.rawRecognitionApertures(c,head,JSONObject()
            .put("schema","asterion.e08-raw-aperture-local-review/1").put("canonicalWrite",false)
            .put("selectedTerms",JSONArray(terms.keys.sorted())).put("spatialModel",localModel)
            .put("heldGroupWitnesses",JSONObject().also{w->terms.forEach{(term,pin)->w.put(term,pin.getJSONObject("heldGroupWitness"))}})
            .put("originals",JSONArray().put(original)),signal,originalFile=if(cached==null)file else null)
        currentOriginal()
        require(output.getString("edition")==spatial.getString("edition")&&current(c,modelRecord,signal)&&
            StandaloneRuntime.e08ReviewSourceFamily(sha)==original.getString("qualificationGroup")){
            "Raw checkpoint, actual Review or source qualification group changed"}
        val rawSeen=result.optJSONArray("heldEncoderPreviouslyStudied")?:JSONArray()
        return NexusRawAttributeEvidence.provisional(output,sha,bytes,extent,terms,eligible,
            stamp(taxonomy),modelRecord.getString("reviewDigest"))?.put("qualificationGroup",original.getString("qualificationGroup"))
            ?.put("heldEncoderPreviouslyStudiedCount",rawSeen.length())?.put("heldEncoderPreviouslyStudiedDigest",p.digest(p.canonical(rawSeen)))
    }
    /** Recheck a retained provisional study before it participates in a
     * new taxonomy proposal. This does not re-encode or train an original. */
    fun currentProvisional(c:Context,study:JSONObject,signal:CancellationSignal):Boolean{
        if(study.optString("schema")!="nexus.core-provisional-local-attribute-evidence/1"||
            !study.optBoolean("provisionalOnly")||study.optBoolean("canonicalWrite",true))return false
        val model=NexusPhoneReview.load(store(c),maximumBytes=NexusJournalWire.request.toLong()+1024)?:return false
        if(study.optString("rawCheckpointSha256")!=model.optString("checkpoint")||
            study.optString("reviewDigest")!=model.optString("reviewDigest")||!p.same(study.getJSONObject("taxonomy"),model.getJSONObject("taxonomy")))return false
        val sha=study.optString("sourceSha256")
        return p.sha.matches(sha)&&StandaloneRuntime.e08ReviewSourceFamily(sha)==study.optString("qualificationGroup")&&current(c,model,signal)
    }
    private data class UnlabeledMember(val source:StandaloneRuntime.E08SemanticOriginal,val location:StandaloneRuntime.NexusRatingSource,
        val proof:String,val evidence:JSONObject,val review:JSONObject,val lineage:NexusDepictionIndependence.Lineage,val raster:String){
        val group get()=review.getString("qualificationGroup")
        val extent get()=review.getJSONObject("source_support_json").getJSONArray("sourceExtent")
        fun pin()=JSONObject().put("source",source.sha).put("imageId",source.imageId).put("bytes",source.bytes)
            .put("proof",proof).put("reviewDigest",p.digest(review)).put("group",group).put("raster",raster).put("lineage",lineage.wire())
    }
    private fun installUnlabeled(db:android.database.sqlite.SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_unlabeled_study(key TEXT PRIMARY KEY,family TEXT NOT NULL,raw_checkpoint TEXT NOT NULL,study TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_unlabeled_member(sha TEXT NOT NULL,key TEXT NOT NULL,PRIMARY KEY(sha,key)) WITHOUT ROWID")
    }
    /** Existing exact owner-reviewed source regions and cached native fields
     * only. The unresolved family selects investigation context; its semantic
     * identity is never inferred from recurrent cells. Three distinct source
     * groups per slice reserve one authentic unseen selection control. */
    @Synchronized fun investigateUnlabeled(c:Context,signal:CancellationSignal):Boolean{
        val head=parent(c)?:return false
        val model=NexusPhoneReview.load(store(c),maximumBytes=NexusJournalWire.request.toLong()+1024)?:return false
        val rows=currentRows(c,model,signal)?:return false
        val ref=(NexusCoreRecognitionNative(c).selection() as? com.ailm.android.runtime.CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:return false
        val catalog=model.getJSONObject("taxonomy")
        return com.ailm.android.runtime.LocalDatabase(c).use{local->
            val db=local.writableDatabase;installUnlabeled(db)
            val byFamily=linkedMapOf<String,MutableList<UnlabeledMember>>()
            val byAperture=rows.groupBy{it.getString("source_sha") to it.getString("aperture")}
            for((_,apertureReviews) in byAperture){
                val row=apertureReviews.first()
                signal.throwIfCanceled()
                if(row.optString("edition")!=ref.edition||row.optLong("authority")!=ref.authority)continue
                val sha=row.getString("source_sha");val source=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)?:continue
                val location=StandaloneRuntime.nexusRatingSource(source.imageId)?:continue
                val rev=com.ailm.android.runtime.exactReviewSourceRevision(source.imageId,location)?:continue
                val actual=db.rawQuery("SELECT proof,evidence FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND edition=? AND authority=?",
                    arrayOf(source.imageId.toString(),rev,ref.edition,ref.authority.toString()),signal).use{r->
                    if(!r.moveToFirst())null else (r.getString(0) to JSONObject(r.getString(1))).takeUnless{r.moveToNext()}
                }?:continue
                val (proof,evidence)=actual
                if(p.digest(evidence)!=proof||evidence.optJSONObject("original")?.optString("sha256")!=sha||
                    evidence.getJSONObject("original").getLong("size")!=source.bytes||
                    evidence.optJSONObject("taxonomy")?.optString("namespace")!=catalog.getString("namespace")||
                    evidence.optJSONObject("taxonomy")?.optString("revision")!=catalog.getString("revision"))continue
                // A known signed label already explicitly reviewed on the
                // same aperture is not an unfamiliar-family investigation.
                // This exclusion is not evidence that all other terms are
                // absent: the visual recurrence remains unnamed.
                val reviewedFamilies=apertureReviews.map{it.getString("term").takeWhile(Char::isLetter)}.toSet()
                val families=NexusRawAttributeEvidence.unresolved(evidence,row.getString("aperture"))-reviewedFamilies
                if(families.isEmpty())continue
                val lineage=NexusDownloadV11Store(c).use{it.publicDepictionLineage(sha,source.bytes)}?:continue
                val raster=com.ailm.android.runtime.CoreE08RasterWitness.key(evidence.optJSONObject("decodedRasterWitness"),sha)?:continue
                val member=UnlabeledMember(source,location,proof,evidence,row,lineage,raster)
                // No original acquisition or fresh encoder computation here.
                if(!fieldFile(c,head,sha).baseFile.isFile)continue
                families.forEach{byFamily.getOrPut(it){mutableListOf()}.add(member)}
            }
            for((family,members) in byFamily.toSortedMap()){
                val candidates=members.distinctBy{it.group}.sortedBy{p.digest("e08-unlabeled-source:"+family+":"+it.group)}
                // Sliding distinct-root cohorts keep every current evidence
                // group eligible without combinatorial rescanning. Not an
                // exhaustive semantic discovery claim.
                for(at in 0 until (candidates.size-2).coerceAtLeast(0)){
                    signal.throwIfCanceled();val cohort=candidates.subList(at,at+3)
                    if(cohort.map{it.raster}.distinct().size!=3||cohort.indices.any{i->(i+1 until cohort.size).any{j->
                        !NexusDepictionIndependence.different(cohort[i].lineage,cohort[j].lineage)}})continue
                    val key=p.digest(JSONObject().put("schema","nexus.unlabeled-source-cohort/1").put("checkpoint",head.getString("checkpointSha256"))
                        .put("familyContext",family).put("sourcePins",JSONArray(cohort.map{it.pin()})))
                    if(db.rawQuery("SELECT 1 FROM nx_e08_unlabeled_study WHERE key=?",arrayOf(key)).use{it.moveToFirst()})continue
                    fun currentMember(m:UnlabeledMember){
                        signal.throwIfCanceled()
                        require(StandaloneRuntime.e08SemanticOriginalCurrent(m.source)&&m.location.matchesRevision(StandaloneRuntime.nexusRatingSource(m.source.imageId))&&
                            StandaloneRuntime.e08ReviewSourceFamily(m.source.sha)==m.group&&NexusDownloadV11Store(c).use{it.publicDepictionLineage(m.source.sha,m.source.bytes)}==m.lineage&&
                            db.rawQuery("SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND edition=? AND authority=? AND proof=?",
                                arrayOf(m.source.imageId.toString(),ref.edition,ref.authority.toString(),m.proof)).use{it.moveToFirst()})
                    }
                    if(cohort.any{cachedField(c,head,it.source,it.extent,signal)==null})continue
                    for(m in cohort){currentMember(m);val actual=NexusCoreRecognitionNative(c).verifyTaxonomyStudySource(ref,m.proof,m.evidence,signal){currentMember(m)}
                        require(actual.getString("raster")==m.raster)}
                    val pages=cohort.mapIndexed{i,m->p.copy(m.review).put("source",m.source.sha).put("extent",m.extent).put("partition",if(i==2)"held" else "study")}
                    val result=NexusCreatorTraining.rawRecognitionApertures(c,head,JSONObject().put("schema","asterion.e08-raw-unlabeled-paged-study/1")
                        .put("canonicalWrite",false),signal,pages){metadata->
                        val m=cohort.single{it.source.sha==metadata.getString("source")};currentMember(m)
                        p.copy(metadata).put("cachedField",checkNotNull(cachedField(c,head,m.source,m.extent,signal)))
                    }
                    cohort.forEach(::currentMember);require(current(c,model,signal))
                    val study=result.getJSONObject("unlabeledRecurrence")
                    require(study.getString("edition")==result.getString("edition")&&NexusRawAttributeEvidence.recurrenceControls(study))
                    val actual=study.optJSONObject("hypothesis")
                    if(actual!=null){val observed=actual.getJSONArray("members")
                        require(observed.length()==3&&actual.get("heldParticipatedInSelection")==false&&cohort.indices.all{i->
                            observed.getJSONObject(i).let{m->m.getString("source")==cohort[i].source.sha&&m.getString("qualificationGroup")==cohort[i].group&&
                                m.getBoolean("held")== (i==2)&&m.getBoolean("wholeCellInsideReviewedSupport")&&
                                p.canonical(m.getJSONArray("sourceExtent"))==p.canonical(cohort[i].extent)&&m.getJSONArray("sourceBounds").let{b->
                                    b.length()==4&&b.getLong(0)>=0&&b.getLong(1)>=0&&b.getLong(2)>0&&b.getLong(3)>0&&
                                        b.getLong(0)<=cohort[i].extent.getLong(1)-b.getLong(2)&&b.getLong(1)<=cohort[i].extent.getLong(0)-b.getLong(3)
                                }}})}
                    val proof=JSONObject().put("schema","nexus.k07-unlabeled-recurrence-study/1").put("nativeResult",study)
                        .put("sourcePins",JSONArray(cohort.map{it.pin()})).put("contextFamily",family).put("familyAttributionEstablished",false)
                        .put("independentAuthorshipEstablished",false).put("rawCheckpointSha256",head.getString("checkpointSha256"))
                        .put("rawRequestSha256",result.getString("rawRequestSha256")).put("nativeSourcePayloadSha256",result.getString("sourcePayloadSha256"))
                        .put("nativeResultDigest",p.digest(study)).put("reviewDigest",model.getString("reviewDigest"))
                        .put("producerEdition",ref.edition).put("producerAuthority",ref.authority)
                    db.beginTransactionNonExclusive();try{
                        db.execSQL("INSERT OR IGNORE INTO nx_e08_unlabeled_study(key,family,raw_checkpoint,study) VALUES(?,?,?,?)",
                            arrayOf(key,family,head.getString("checkpointSha256"),proof.toString()))
                        if(actual!=null)cohort.forEach{db.execSQL("INSERT OR IGNORE INTO nx_e08_unlabeled_member(sha,key) VALUES(?,?)",arrayOf(it.source.sha,key))}
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                    return@use true
                }
            }
            false
        }
    }
    /** Re-open the exact prior recurrence custody, not an arbitrary first
     * same-family study. The source proof, raw model and review roster must
     * still agree before public source labels can contextualize the cells. */
    fun currentUnlabeledStudy(c:Context,db:android.database.sqlite.SQLiteDatabase,study:JSONObject,signal:CancellationSignal):Boolean{
        val head=parent(c)?:return false
        val model=NexusPhoneReview.load(store(c),maximumBytes=NexusJournalWire.request.toLong()+1024)?:return false
        val ref=(NexusCoreRecognitionNative(c).selection() as? com.ailm.android.runtime.CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:return false
        val native=study.getJSONObject("nativeResult")
        if(study.optString("rawCheckpointSha256")!=head.getString("checkpointSha256")||
            study.optString("reviewDigest")!=model.optString("reviewDigest")||study.optString("producerEdition")!=ref.edition||
            study.optLong("producerAuthority")!=ref.authority||study.optString("rawRequestSha256")!=head.optString("requestSha256")||
            !p.sha.matches(study.optString("nativeSourcePayloadSha256"))||study.optString("nativeResultDigest")!=p.digest(native)||
            native.optJSONObject("hypothesis")==null||!NexusRawAttributeEvidence.recurrenceControls(native))return false
        val pins=study.getJSONArray("sourcePins")
        val valid=(0 until pins.length()).all{i->val pin=pins.getJSONObject(i);val source=StandaloneRuntime.E08SemanticOriginal(pin.getInt("imageId"),pin.getString("source"),pin.getLong("bytes"))
            signal.throwIfCanceled()
            StandaloneRuntime.e08SemanticOriginalCurrent(source)&&StandaloneRuntime.e08ReviewSourceFamily(source.sha)==pin.getString("group")&&
                NexusDownloadV11Store(c).use{it.publicDepictionLineage(source.sha,source.bytes)}?.wire()?.let{p.same(it,pin.getJSONObject("lineage"))}==true&&
                db.rawQuery("SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND edition=? AND authority=? AND proof=?",
                    arrayOf(source.imageId.toString(),ref.edition,ref.authority.toString(),pin.getString("proof"))).use{it.moveToFirst()}}
        return valid&&current(c,model,signal)
    }
    /** Reuse one actual still-current unlabeled study in a subsequent
     * owner-label proposal. No term, family or identity inherits the visual
     * recurrence. A source change withdraws the context rather than label
     * an unrelated current original. */
    fun unlabeledContext(c:Context,db:android.database.sqlite.SQLiteDatabase,sha:String,family:String,signal:CancellationSignal,expectedLabel:String?=null):JSONObject?{
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_unlabeled_member'",null).use{it.moveToFirst()})return null
        val head=parent(c)?:return null
        if(!db.rawQuery("SELECT 1 FROM nx_e08_unlabeled_member m JOIN nx_e08_unlabeled_study s ON s.key=m.key WHERE m.sha=? AND s.family=? AND s.raw_checkpoint=? LIMIT 1",
            arrayOf(sha,family,head.getString("checkpointSha256")),signal).use{it.moveToFirst()})return null
        return db.rawQuery("SELECT s.key,s.study FROM nx_e08_unlabeled_member m JOIN nx_e08_unlabeled_study s ON s.key=m.key WHERE m.sha=? AND s.family=? AND s.raw_checkpoint=? ORDER BY s.key",
            arrayOf(sha,family,head.getString("checkpointSha256")),signal).use{r->
            while(r.moveToNext()){
                signal.throwIfCanceled();val key=r.getString(0);val study=JSONObject(r.getString(1))
                if(currentUnlabeledStudy(c,db,study,signal)){
                    // This is a separate unsigned source hypothesis, never
                    // a held semantic model or owner label. Re-open actual
                    // publication evidence before a taxonomy proposal uses it.
                    try{if(expectedLabel!=null)NexusPublicRegionHypothesis.context(c,db,key,study,signal)?.takeIf{context->
                        context.optJSONObject("candidate")?.let{it.getString("state")=="third-independent-publisher-source-corroboration"&&
                            NexusK07Wikidata.normalized(it.getString("name"))==NexusK07Wikidata.normalized(expectedLabel)}==true
                    }?.let{study.put("publicSourceLabelHypothesis",it)}}
                    catch(cancel:android.os.OperationCanceledException){throw cancel}
                    catch(_:Exception){signal.throwIfCanceled()}
                    return@use study
                }
            };null
        }
    }
    /** Named independent assertions are distinct from reviewed owner
     * teaching. Use the same exact learned field and signed native source
     * transport, without creating an owner-review row or changing weights. */
    /** Exact raw source witness independent of an already calibrated E08
     * interpretation. The raster digest measures true sampled RGB, and the
     * field digest binds the private native acquisition checkpoint. Neither
     * supplies the external signed semantic annotation. */
    data class NamedRawWitness(val proof:String,val raster:String)
    fun cachedNamedRawWitness(c:Context,head:JSONObject,source:StandaloneRuntime.E08SemanticOriginal,extent:JSONArray,
                              signal:CancellationSignal):NamedRawWitness?{
        val saved=savedField(c,head,source,extent,signal)?:return null
        return namedWitness(saved,head,source,extent)
    }
    private fun namedWitness(saved:JSONObject,head:JSONObject,source:StandaloneRuntime.E08SemanticOriginal,extent:JSONArray):NamedRawWitness?{
        val page=saved.getJSONObject("fieldPage")
        val witness=saved.optJSONObject("independentRawWitness")?:return null
        return runCatching{
            require(witness.getString("schema")=="nexus.e08-independent-raw-witness/1"&&witness.getString("source")==source.sha&&
                witness.getLong("bytes")==source.bytes&&p.canonical(witness.getJSONArray("extent"))==p.canonical(extent)&&
                witness.getString("coordinateFrame")=="original-top-left-y-down-unrotated"&&witness.getString("fieldDigest")==p.digest(page)&&
                witness.getString("fieldSha256")==page.getString("fieldSha256")&&witness.getString("rawCheckpointSha256")==head.getString("checkpointSha256")&&
                witness.getString("rawRequestSha256")==head.getString("requestSha256")&&witness.opt("semanticGroundTruth")==false&&witness.opt("canonicalWrite")==false)
            val raster=witness.getString("sampledRasterSha256");require(p.sha.matches(raster))
            NamedRawWitness(p.digest(witness),raster)
        }.getOrNull()
    }
    fun namedRawWitness(c:Context,head:JSONObject,source:StandaloneRuntime.E08SemanticOriginal,extent:JSONArray,
                       signal:CancellationSignal):NamedRawWitness?{
        NexusVisualLessonVault.enforceBoundaries(c,setOf(source.sha),emptySet(),signal)
        NexusCreatorPersonalVault.enforceBoundaries(c,setOf(source.sha),emptySet(),signal)
        acquireField(c,head,source,extent,signal,NexusJournalWire.request.toLong(),rawWitnessRequired=true)
        return cachedNamedRawWitness(c,head,source,extent,signal)
    }
    fun namedHead(c:Context):JSONObject?=parent(c)
    fun namedField(c:Context,head:JSONObject,source:StandaloneRuntime.E08SemanticOriginal,extent:JSONArray,signal:CancellationSignal):JSONObject{
        val maximum=NexusJournalWire.request.toLong()
        NexusVisualLessonVault.enforceBoundaries(c,setOf(source.sha),emptySet(),signal)
        NexusCreatorPersonalVault.enforceBoundaries(c,setOf(source.sha),emptySet(),signal)
        return acquireField(c,head,source,extent,signal,maximum)
    }
    fun namedCachedField(c:Context,head:JSONObject,source:StandaloneRuntime.E08SemanticOriginal,extent:JSONArray,signal:CancellationSignal):JSONObject?=
        cachedField(c,head,source,extent,signal)
    /** The ordinary Core original remains staged and SHA-verified. Compute
     * the learned field once for all named model queries; no second download. */
    fun namedQueryField(c:Context,head:JSONObject,file:File,sha:String,bytes:Long,extent:JSONArray,
                        signal:CancellationSignal,currentOriginal:()->Unit):JSONObject?{
        currentOriginal()
        val source=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)
        source?.takeIf{it.bytes==bytes}?.let{cachedField(c,head,it,extent,signal)}?.let{return it}
        if(file.canonicalFile!=file||file.length()!=bytes||bytes<=0)return null
        val original=JSONObject().put("source",sha).put("codec",codec(file)).put("extent",extent)
        val result=NexusCreatorTraining.rawRecognitionApertures(c,head,JSONObject()
            .put("schema","asterion.e08-raw-aperture-extract/1").put("canonicalWrite",false).put("originals",JSONArray().put(original)),signal,originalFile=file)
        currentOriginal()
        val field=result.getJSONObject("fieldPage")
        require(field.getString("source")==sha&&p.same(JSONObject().put("extent",field.getJSONArray("extent")),JSONObject().put("extent",extent)))
        // Ordinary closed-set queries can reuse the same verified field
        // when local storage admits it. This cache is not semantic evidence.
        if(source!=null&&source.bytes==bytes&&StandaloneRuntime.e08SemanticOriginalCurrent(source)){
            val target=fieldFile(c,head,sha)
            if(NexusPhoneBudget.spendable(target.baseFile.parentFile!!)>p.utf8(result.toString()).size.toLong()+4096L){
                try{NexusPhoneReview.save(target,result,maximumBytes=NexusJournalWire.request)}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(_:java.io.IOException){signal.throwIfCanceled()}
            }
        }
        return field
    }
    fun analyze(c:Context,uri:Uri,signal:CancellationSignal):JSONObject{
        // First-use ordinary self-supervised vocabulary is an independent
        // real raw-encoder path, not contingent on owner-labelled apertures.
        val record=NexusPhoneReview.load(store(c),maximumBytes=NexusJournalWire.request.toLong()+1024)
        if(record==null||!current(c,record,signal))return NexusRawOrdinaryE08Motifs.analyze(c,uri,signal)
        val head=checkNotNull(parent(c))
        val model=record.getJSONObject("result").getJSONObject("model")
        val modelFits=p.utf8(model.toString()).size<NexusJournalWire.request-8192L
        val storageMaximum=NexusPhoneBudget.spendable(c.cacheDir)
        require(storageMaximum>0){"Waiting for private original analysis storage"}
        return NexusIdentificationEvidence.capture(c,uri,c.cacheDir.canonicalFile,storageMaximum,signal){file,source->
            if(!modelFits){
                // The exact learned ordinary raw vocabulary uses measured
                // pixels, not the legacy whole-original inline wire. Keep
                // the source usable, clearly without claiming local labels.
                return@capture NexusRawOrdinaryE08Motifs.analyzeStaged(c,file,source,signal)
                    .put("localApertureHold","Exact labelled-aperture model wire unavailable; ordinary learned observations retained")
            }
            val (w,h)=NexusE08VisualSamples.extent(file,signal)
            val sha=source.getString("sha256")
            val original=JSONObject().put("source",sha).put("qualificationGroup",sha).put("partition","query")
                .put("codec",codec(file)).put("extent",JSONArray(listOf(h,w)))
                .put("apertures",JSONArray().put(JSONArray(listOf(0,0,w,h))))
            val result=NexusCreatorTraining.rawRecognitionApertures(c,head,JSONObject().put("schema","asterion.e08-raw-aperture-query/1")
                .put("canonicalWrite",false).put("model",model).put("originals",JSONArray().put(original)),signal,originalFile=file)
            require(current(c,record,signal))
            JSONObject().put("original",source).put("interpretation","review-only-raw-aperture")
                .put("rawReview",result).put("canonicalWrite",false).also{out->
                    try{NexusRawOrdinaryE08Motifs.semanticQuery(c,file,sha,source.getLong("size"),signal)
                        ?.let{out.put("ordinarySemanticCandidates",it)}}
                    catch(cancel:android.os.OperationCanceledException){throw cancel}
                    catch(_:Exception){signal.throwIfCanceled()}
                }
        }
    }
}
