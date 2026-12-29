package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** Incremental exact consumer measurement, separate from the K-file's own
 * evolution and the E09 optimizer. The index is merely a lookup accelerator;
 * the evidence used by curriculum selection is reopened signed proof. */
internal object NexusCreatorDownstreamFeedback {
    private val p=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-creator-downstream-evidence").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))
    }
    private fun proof(c:Context,knowledge:String,output:String)=AtomicFile(File(root(c),"$knowledge-$output.signed").also{
        require(p.sha.matches(knowledge)&&p.sha.matches(output)&&it.canonicalFile==it)
    })
    private fun regionalProof(c:Context,knowledge:String,output:String)=AtomicFile(File(root(c),"$knowledge-$output.regional.signed").also{
        require(p.sha.matches(knowledge)&&p.sha.matches(output)&&it.canonicalFile==it)
    })
    private fun checkedRegional(c:Context,pin:NexusPrivateReviewSource.Binding,output:String):JSONObject?{
        if(pin.profile!="K04")return null
        val value=NexusPhoneReview.load(regionalProof(c,pin.sha,output))?:return null
        require(value.getString("schema")==NexusCreatorRegionalStyleUseCore.SCHEMA&&value.getString("consumerProfile") in setOf("E01","E02")&&
            value.getString("knowledgeNamespace")==pin.namespace&&value.getString("knowledgeRevision")==pin.revision&&
            value.getString("knowledgeSha256")==pin.sha&&value.getString("outputSha256")==output&&
            !value.getBoolean("productionQualityAccepted")&&!value.getBoolean("causalUtilityEstablished"))
        return value
    }
    private fun sectionProof(c:Context,pin:NexusPrivateReviewSource.Binding,output:String,ordinal:Int)=AtomicFile(
        File(root(c),"${pin.sha}-$output-$ordinal.section.signed").also{
            require(p.sha.matches(pin.sha)&&p.sha.matches(output)&&ordinal>0&&it.canonicalFile==it)
        })
    private fun reopenSection(c:Context,pin:NexusPrivateReviewSource.Binding,output:String,ordinal:Int,receiptSha:String,literalSha:String):JSONObject?{
        val value=NexusPhoneReview.load(sectionProof(c,pin,output,ordinal))?:return null
        if(value.getString("schema")!="nexus.creator-downstream-methodology-section/1"||value.getString("knowledgeSha256")!=pin.sha||
            value.getString("knowledgeRevision")!=pin.revision||value.getString("outputSha256")!=output||
            value.getString("receiptSha256")!=receiptSha||value.getInt("ordinal")!=ordinal||
            value.getJSONObject("proof").getString("literalSha256")!=literalSha)return null
        return value.getJSONObject("proof")
    }
    private fun reviewHead(c:Context,scope:String)=AtomicFile(File(root(c),"$scope.recognition-head.signed").also{
        require(p.sha.matches(scope)&&it.canonicalFile==it)
    })
    @Synchronized fun markRecognitionReview(c:Context,scope:String,event:String,row:Long){
        require(p.uuid.matches(event)&&row>0)
        val file=reviewHead(c,scope)
        val prior=NexusPhoneReview.load(file)
        if(prior!=null&&prior.getLong("eventRow")>row)return
        if(prior!=null&&prior.getLong("eventRow")==row){require(prior.getString("event")==event);return}
        NexusPhoneReview.save(file,JSONObject().put("schema","nexus.creator-recognition-review-head/1")
            .put("scope",scope).put("event",event).put("eventRow",row))
    }
    fun currentRecognitionReview(c:Context,scope:String,event:String,row:Long):Boolean{
        val value=NexusPhoneReview.load(reviewHead(c,scope))?:return false
        return value.getString("schema")=="nexus.creator-recognition-review-head/1"&&value.getString("scope")==scope&&
            value.getString("event")==event&&value.getLong("eventRow")==row
    }
    private fun checked(c:Context,pin:NexusPrivateReviewSource.Binding,output:String):JSONObject?{
        val value=NexusPhoneReview.load(proof(c,pin.sha,output))?:return null
        val admitted=when(pin.profile){
            "K02"->value.getString("schema")==NexusCreatorDownstreamCore.SCHEMA&&value.getString("consumerProfile")=="E07"
            "K03"->value.getString("schema")==NexusCreatorArtworkUseCore.SCHEMA&&value.getString("consumerProfile") in setOf("E01","E02")
            "K04"->value.getString("schema")==NexusCreatorStyleUseCore.SCHEMA&&value.getString("consumerProfile") in setOf("E01","E02")
            "K05"->(value.getString("schema")==NexusCreatorArtistUseCore.SCHEMA&&value.getString("consumerProfile")=="E05")||
                (value.getString("schema")==NexusCreatorArtistVoiceUseCore.SCHEMA&&value.getString("consumerProfile")=="E06")
            "K06"->value.getString("schema")==NexusCreatorMotionUseCore.SCHEMA&&value.getString("consumerProfile")=="E04"
            "K01"->value.getString("schema")=="nexus.creator-downstream-recognition-use/1"&&value.getString("consumerProfile")=="E08"
            else->false
        }
        require(admitted&&value.getString("knowledgeSha256")==pin.sha&&
            value.getString("knowledgeNamespace")==pin.namespace&&value.getString("knowledgeRevision")==pin.revision&&
            value.getString("outputSha256")==output&&
            !value.getBoolean("productionQualityAccepted")&&!value.getBoolean("causalUtilityEstablished"))
        if(pin.profile=="K01"&&!currentRecognitionReview(c,value.getString("reviewScope"),value.getString("event"),value.getLong("eventRow")))return null
        if(pin.profile=="K05"&&value.getString("consumerProfile")=="E06"){
            val row=NexusKnowledgeFiles.metadata(c,pin)
            val authored=row.optJSONObject("originalArtistIdentity")
            if(authored!=null){
                // Old envelope-only observations remain in storage but are
                // not successful paired downstream evidence for this authored
                // voice. Only the exact final held-out comparison qualifies.
                val pair=value.optJSONObject("pairedOriginalVoice")?:return null
                require(pair.getString("schema")==NexusCreatorPairedVoiceUseCore.SCHEMA&&
                    pair.getString("sourceCohortSha256")==p.digest(authored)&&pair.getString("candidateSha256")==output&&
                    pair.getString("candidateReceiptSha256")==value.getString("receiptSha256")&&
                    pair.getBoolean("selected")==value.getBoolean("verifiedPositiveUse")&&
                    pair.getBoolean("diagnosticFailure")==value.getBoolean("diagnosticFailure")&&
                    !pair.getBoolean("independentQualityAccepted"))
            }
        }
        return value
    }
    private class Index(c:Context):SQLiteOpenHelper(c,"nexus-creator-downstream-evidence.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE uses(knowledge TEXT NOT NULL,output TEXT NOT NULL,positive INTEGER NOT NULL,failure INTEGER NOT NULL,PRIMARY KEY(knowledge,output))")
            db.execSQL("CREATE INDEX uses_positive ON uses(knowledge,positive,output)")
            db.execSQL("CREATE INDEX uses_failure ON uses(knowledge,failure,output)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("No downstream evidence migration")
        override fun onOpen(db:SQLiteDatabase){
            super.onOpen(db)
            db.execSQL("CREATE TABLE IF NOT EXISTS regional_uses(knowledge TEXT NOT NULL,output TEXT NOT NULL,positive INTEGER NOT NULL,failure INTEGER NOT NULL,PRIMARY KEY(knowledge,output))")
            db.execSQL("CREATE INDEX IF NOT EXISTS regional_uses_positive ON regional_uses(knowledge,positive,output)")
            db.execSQL("CREATE INDEX IF NOT EXISTS regional_uses_failure ON regional_uses(knowledge,failure,output)")
        }
        fun remember(pin:NexusPrivateReviewSource.Binding,value:JSONObject){
            val regional=value.optString("schema")==NexusCreatorRegionalStyleUseCore.SCHEMA
            val table=if(regional)"regional_uses" else "uses"
            writableDatabase.insertWithOnConflict(table,null,ContentValues().apply{
                put("knowledge",pin.sha);put("output",value.getString("outputSha256"))
                put("positive",if(value.optBoolean("verifiedPositiveUse"))1 else 0)
                put("failure",if(value.optBoolean("diagnosticFailure"))1 else 0)
            },SQLiteDatabase.CONFLICT_REPLACE)
        }
        fun paired(c:Context,pin:NexusPrivateReviewSource.Binding,visit:(JSONObject)->Unit){
            readableDatabase.rawQuery("SELECT output FROM uses WHERE knowledge=? ORDER BY output",arrayOf(pin.sha)).use{r->
                while(r.moveToNext()){
                    val actual=runCatching{checked(c,pin,r.getString(0))}.getOrNull()
                    if(actual?.has("pairedOriginalVoice")==true)visit(actual)
                }
            }
        }
        fun example(c:Context,pin:NexusPrivateReviewSource.Binding,positive:Boolean,pairedVoiceOnly:Boolean=false):JSONObject?{
            val field=if(positive)"positive"else "failure";val flag=if(positive)"verifiedPositiveUse"else "diagnosticFailure"
            for(table in if(pin.profile=="K04")listOf("uses","regional_uses") else listOf("uses"))
            readableDatabase.rawQuery("SELECT output FROM $table WHERE knowledge=? AND $field=1 ORDER BY output",arrayOf(pin.sha)).use{rows->
                while(rows.moveToNext()){
                    val actual=runCatching{if(table=="regional_uses")checkedRegional(c,pin,rows.getString(0)) else checked(c,pin,rows.getString(0))}.getOrNull()
                    if(actual?.optBoolean(flag)==true&&(!pairedVoiceOnly||actual.has("pairedOriginalVoice")))return actual
                }
            };return null
        }
    }
    /** Exact positive and negative consumer observations are independent and
     * never converted into a synthetic score. Only a source-qualified
     * positive example can increase the priority of an already tested pair. */
    fun summary(c:Context,pin:NexusPrivateReviewSource.Binding,pairedVoiceOnly:Boolean=false):JSONObject{
        if(pin.profile !in setOf("K01","K02","K03","K04","K05","K06"))return JSONObject()
        return Index(c).use{index->
            val positive=index.example(c,pin,true,pairedVoiceOnly);val failure=index.example(c,pin,false,pairedVoiceOnly)
            JSONObject().put("verifiedPositiveUse",positive!=null).put("diagnosticFailure",failure!=null)
                .apply{
                    if(positive!=null)put("positiveEvidenceSha256",p.digest(positive)).put("positiveOutputSha256",positive.getString("outputSha256"))
                    if(failure!=null)put("diagnosticEvidenceSha256",p.digest(failure)).put("diagnosticOutputSha256",failure.getString("outputSha256"))
                }.put("productionQualityAccepted",false).put("causalUtilityEstablished",false)
        }
    }
    data class VoiceRepairEvidence(val trigger:JSONObject,val excludedLiterals:Set<String>,val excludedAudio:Set<String>)
    private fun actualVoiceRepairTrigger(value:JSONObject):Boolean{
        val pair=value.optJSONObject("pairedOriginalVoice")?:return false
        return !pair.getBoolean("selected")&&(pair.getBoolean("diagnosticFailure")||
            pair.optBoolean("sameOutputBytes")&&pair.optBoolean("baselinePcmMeasured"))
    }
    fun voiceRepairEvidence(c:Context,pin:NexusPrivateReviewSource.Binding):VoiceRepairEvidence?{
        require(pin.profile=="K05")
        var trigger:JSONObject?=null
        val literals=hashSetOf<String>();val audio=hashSetOf<String>()
        Index(c).use{index->index.paired(c,pin){value->
            val pair=value.getJSONObject("pairedOriginalVoice")
            literals.add(pair.getString("literalSha256"));audio.add(pair.getString("baselineSha256"));audio.add(pair.getString("candidateSha256"))
            if(actualVoiceRepairTrigger(value)&&(trigger==null||
                value.getBoolean("diagnosticFailure")&&!checkNotNull(trigger).getBoolean("diagnosticFailure")))trigger=value
        }}
        return trigger?.let{VoiceRepairEvidence(it,literals,audio)}
    }
    fun exactVoiceRepairTrigger(c:Context,pin:NexusPrivateReviewSource.Binding,lineage:JSONObject):Boolean{
        if(!NexusOriginalVoiceRepairComparison.validLineage(lineage)||lineage.getString("sha256")!=pin.sha||
            lineage.getString("revision")!=pin.revision||lineage.getString("namespace")!=pin.namespace)return false
        val value=checked(c,pin,lineage.getString("triggerOutput"))?:return false
        return actualVoiceRepairTrigger(value)&&p.digest(value)==lineage.getString("triggerEvidence")&&
            value.getJSONObject("pairedOriginalVoice").getString("literalSha256")==lineage.getString("triggerLiteral")
    }
    fun priority(summary:JSONObject?):Int=when{
        summary?.optBoolean("verifiedPositiveUse")!=true->0
        summary.optBoolean("diagnosticFailure")->1
        else->2
    }
    private fun retain(c:Context,pin:NexusPrivateReviewSource.Binding,output:String,value:JSONObject,s:CancellationSignal){
        value.put("knowledgeNamespace",pin.namespace).put("knowledgeRevision",pin.revision).put("knowledgeSha256",pin.sha)
            .put("outputSha256",output)
        s.throwIfCanceled()
        NexusPhoneReview.save(proof(c,pin.sha,output),value)
        Index(c).use{it.remember(pin,value)}
    }
    /** The ordinary K04 worker has already obtained independently surveyed
     * output and held-control originals. Only retain the compact comparison;
     * do not launch another raster survey for Creator curriculum ranking. */
    fun retainStyle(c:Context,pin:NexusPrivateReviewSource.Binding,descriptor:JSONObject,receipt:JSONObject,
                    receiptSha:String,witnesses:org.json.JSONArray,s:CancellationSignal){
        require(pin.profile=="K04"&&descriptor.getString("namespace")==pin.namespace&&descriptor.getString("revision")==pin.revision)
        for(value in NexusCreatorStyleUseCore.compare(descriptor,receipt,receiptSha,witnesses)){
            val output=value.getString("outputSha256")
            val admitted=checked(c,pin,output)
            if(admitted!=null){Index(c).use{it.remember(pin,admitted)};continue}
            value.put("consumerProfile",receipt.getString("profile")).put("consumerNamespace",receipt.getString("namespace"))
                .put("consumerRevision",receipt.getString("revision")).put("consumerSha256",receipt.getString("executableSha256"))
                .put("receiptSha256",receiptSha)
            retain(c,pin,output,value,s)
        }
    }
    fun retainRecognition(c:Context,pin:NexusPrivateReviewSource.Binding,originalSha:String,value:JSONObject,s:CancellationSignal){
        require(pin.profile=="K01"&&value.getString("schema")=="nexus.creator-downstream-recognition-use/1"&&value.getString("consumerProfile")=="E08")
        if(!currentRecognitionReview(c,value.getString("reviewScope"),value.getString("event"),value.getLong("eventRow")))return
        retain(c,pin,originalSha,value,s)
    }
    fun hasRegionalStyleUse(receipt:JSONObject)=receipt.optString("profile") in setOf("E01","E02")&&
        receipt.optJSONObject("nativeResult")?.has("artworkFinalRegionalStyle")==true
    private fun collectRegionalStyle(c:Context,ref:NexusKnowledgeObservationQueue.Ref,receipt:JSONObject,receiptSha:String,s:CancellationSignal){
        val row=NexusKnowledgeFiles.resolve(c,ref.namespace,ref.sha);val pin=NexusKnowledgeFiles.binding(row)
        require(pin.profile=="K04"&&pin.namespace==ref.namespace&&pin.revision==ref.revision&&pin.sha==ref.sha)
        val native=receipt.getJSONObject("nativeResult")
        val evidence=native.getJSONObject("artworkFinalRegionalStyle")
        val style=evidence.getJSONObject("source");val theme=evidence.getJSONObject("themeSource")
        val keys=listOf("profile","namespace","revision","sha256","manifestChunk")
        if(keys.any{style.opt(it)!=row.opt(it)})return
        if(theme.optString("profile")!="K03")return
        val themeRow=NexusKnowledgeFiles.resolve(c,theme.getString("namespace"),theme.getString("sha256"))
        if(keys.any{theme.opt(it)!=themeRow.opt(it)})return
        val files=receipt.getJSONArray("files");if(files.length()!=1)return
        val file=files.getJSONObject(0);if(file.optString("mime")!="image/png")return
        val output=file.getString("sha256")
        checkedRegional(c,pin,output)?.let{Index(c).use{index->index.remember(pin,it)};return}
        val work=native.getString("canvasWork");require(p.sha.matches(work))
        val journal=File(c.noBackupFilesDir.canonicalFile,"nexus-canvas/$work/canvas-publication.signed")
        require(journal.canonicalFile==journal)
        val publication=NexusPhoneReview.load(AtomicFile(journal),checkCapacity=true)?:return
        if(!NexusCreatorArtworkUseCore.publication(native,publication,output,file.getLong("bytes")))return
        val measured=NexusPhoneBudget.exclusive(c,s){
            NexusVisualKnowledge.read(c,NexusKnowledgeFiles.binding(themeRow),s){Unit}
            val source=NexusArtworkKnowledge.regionalStyleSource(c,row,s)?:return@exclusive null
            NexusCreatorRegionalStyleUseCore.measure(native,source,output)
        }?:return
        measured.put("knowledgeNamespace",pin.namespace).put("knowledgeRevision",pin.revision).put("knowledgeSha256",pin.sha)
            .put("consumerProfile",receipt.getString("profile")).put("consumerNamespace",receipt.getString("namespace"))
            .put("consumerRevision",receipt.getString("revision")).put("consumerSha256",receipt.getString("executableSha256"))
            .put("receiptSha256",receiptSha).put("publicationProofSha256",p.digest(publication))
        s.throwIfCanceled()
        NexusPhoneReview.save(regionalProof(c,pin.sha,output),measured)
        Index(c).use{it.remember(pin,measured)}
    }
    /** Reopen both actual retained performances and the exact Knowledge pin
     * only after the actual paired selection. Generic receipt collection
     * cannot promote a private rejected conditioned candidate. */
    fun retainPairedOriginalVoice(c:Context,row:JSONObject,baseline:NexusIntegratedResults.Saved,
                                  candidate:NexusIntegratedResults.Saved,decision:JSONObject,s:CancellationSignal){
        val pin=NexusKnowledgeFiles.binding(row);require(pin.profile=="K05")
        val exact=NexusKnowledgeFiles.metadata(c,pin)
        require(exact.getString("manifestChunk")==row.getString("manifestChunk")&&
            p.same(exact.getJSONObject("originalArtistIdentity"),row.getJSONObject("originalArtistIdentity")))
        NexusOriginalArtistVoice.validateProof(exact.getJSONObject("originalArtistIdentity"))
        fun read(saved:NexusIntegratedResults.Saved):Pair<JSONObject,String>{
            s.throwIfCanceled()
            val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,saved.id))
            val sha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
            val receipt=NexusIntegratedResults.evolutionReceipt(c,saved.id,sha,s)
            require(receipt.getString("executableSha256")==saved.producer&&receipt.getString("revision")==saved.revision&&
                receipt.getString("namespace")==saved.namespace)
            return receipt to sha
        }
        val (old,oldSha)=read(baseline);val (next,nextSha)=read(candidate)
        val native=NexusCreatorArtistVoiceUseCore.measure(pin,exact.getString("manifestChunk"),next,nextSha)?:return
        val paired=NexusCreatorPairedVoiceUseCore.measure(exact,old,oldSha,next,nextSha,native,decision)?:return
        require(paired.getString("outputSha256")==candidate.sha)
        paired.put("consumerProfile","E06").put("consumerNamespace",candidate.namespace)
            .put("consumerRevision",candidate.revision).put("consumerSha256",candidate.producer)
        retain(c,pin,candidate.sha,paired,s)
        // The raw receipt might already have arrived before its paired
        // decision. Allow exactly that deferred observation to be revisited.
        NexusKnowledgeObservationQueue.pairedVoiceAvailable(c,candidate.id,nextSha)
    }
    enum class OriginalVoicePairState{PENDING,SELECTED,UNSELECTED}
    fun originalVoicePairState(c:Context,ref:NexusKnowledgeObservationQueue.Ref,receipt:JSONObject):OriginalVoicePairState?{
        if(ref.profile!="K05"||receipt.optString("profile")!="E06")return null
        val row=NexusKnowledgeFiles.resolve(c,ref.namespace,ref.sha)
        val pin=NexusKnowledgeFiles.binding(row)
        require(pin.revision==ref.revision&&pin.sha==ref.sha&&pin.profile==ref.profile)
        if(!row.has("originalArtistIdentity"))return null
        val output=receipt.optJSONObject("nativeResult")?.optString("waveSha256").orEmpty()
        if(!p.sha.matches(output))return OriginalVoicePairState.PENDING
        val evidence=checked(c,pin,output)?:return OriginalVoicePairState.PENDING
        return if(evidence.getBoolean("verifiedPositiveUse"))OriginalVoicePairState.SELECTED else OriginalVoicePairState.UNSELECTED
    }
    fun hasArtistVoiceUse(receipt:JSONObject)=receipt.optString("profile")=="E06"&&
        receipt.optJSONObject("nativeResult")?.has("artistVoiceEnvelopeSummary")==true
    fun hasArtworkUse(receipt:JSONObject)=receipt.optString("profile") in setOf("E01","E02")&&
        receipt.optJSONObject("nativeResult")?.has("artworkFinalPhysicalObservedAppearance")==true
    private fun collectArtwork(c:Context,ref:NexusKnowledgeObservationQueue.Ref,receipt:JSONObject,receiptSha:String,s:CancellationSignal){
        if(!hasArtworkUse(receipt)||ref.profile!="K03")return
        val used=NexusKnowledgeFiles.resolve(c,ref.namespace,ref.sha);val pin=NexusKnowledgeFiles.binding(used)
        require(pin.profile==ref.profile&&pin.namespace==ref.namespace&&pin.revision==ref.revision&&pin.sha==ref.sha)
        val native=receipt.getJSONObject("nativeResult")
        val authority=native.optJSONObject("artworkPhysicalAuthority")?:return
        if(listOf("profile","namespace","revision","sha256","manifestChunk").any{authority.opt(it)!=used.opt(it)})return
        val files=receipt.getJSONArray("files");if(files.length()!=1)return
        val meta=files.getJSONObject(0);if(meta.optString("mime")!="image/png")return
        val output=meta.getString("sha256");checked(c,pin,output)?.let{Index(c).use{index->index.remember(pin,it)};return}
        val work=native.getString("canvasWork");require(p.sha.matches(work))
        val journal=File(c.noBackupFilesDir.canonicalFile,"nexus-canvas/$work/canvas-publication.signed")
        require(journal.canonicalFile==journal)
        // The signed publication already confirmed the full decoded raster
        // hash against this PNG's exact retained encoded hash. Do not decode,
        // render or evaluate the same source again merely to rank feedback.
        val publication=NexusPhoneReview.load(AtomicFile(journal),checkCapacity=true)?:return
        if(!NexusCreatorArtworkUseCore.publication(native,publication,output,meta.getLong("bytes")))return
        val measured=NexusPhoneBudget.exclusive(c,s){
            NexusVisualKnowledge.read(c,pin,s){reader->
                fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
                    .put("namespace",pin.namespace).put("revision",pin.revision)
                val manifest=JSONObject(reader.request(query("manifestMetadata").put("manifestChunk",used.getString("manifestChunk")).toString()))
                require(manifest.getBoolean("complete")&&manifest.getString("namespace")==pin.namespace&&manifest.getString("revision")==pin.revision&&manifest.getString("profile")=="K03")
                val id=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                val version=authority.getString("version").replace("~","~0").replace("/","~1")
                val path="/payload/data/theme/versions/$version/physicalScene"
                val records=JSONObject(reader.request(query("get").put("kind","objects").put("id",id)
                    .put("pointer",path).put("limit",1).toString())).getJSONArray("records")
                require(records.length()==1&&records.getJSONObject(0).getString("id")==id)
                val scene=records.getJSONObject(0).optJSONObject("value")?:return@read null
                NexusCreatorArtworkUseCore.physical(native,authority,scene)
            }
        }?:return
        measured.put("consumerProfile",receipt.getString("profile")).put("consumerNamespace",receipt.getString("namespace"))
            .put("consumerRevision",receipt.getString("revision")).put("consumerSha256",receipt.getString("executableSha256"))
            .put("receiptSha256",receiptSha).put("publicationProofSha256",p.digest(publication))
        retain(c,pin,output,measured,s)
    }
    /** Worker supplies an already completely verified producer receipt.
     * Each final effective section is independently re-read by exact byte
     * offset and digest, not by opening the producer or replaying generation. */
    fun collect(c:Context,ref:NexusKnowledgeObservationQueue.Ref,receipt:JSONObject,receiptSha:String,s:CancellationSignal){
        if(ref.profile=="K04"&&receipt.optJSONObject("nativeResult")?.has("artworkSubordinateStyleApplied")==true)
            NexusProjectStyleDetail.measureUse(c,ref,receipt,receiptSha,s)
        if(ref.profile=="K04"&&hasRegionalStyleUse(receipt)){collectRegionalStyle(c,ref,receipt,receiptSha,s);return}
        if(ref.profile=="K05"&&hasArtistVoiceUse(receipt)){
            val row=NexusKnowledgeFiles.resolve(c,ref.namespace,ref.sha)
            val pin=NexusKnowledgeFiles.binding(row)
            require(pin.profile==ref.profile&&pin.namespace==ref.namespace&&pin.revision==ref.revision&&pin.sha==ref.sha)
            if(row.has("originalArtistIdentity"))return // the actual held-out pair records this project voice
            val value=NexusCreatorArtistVoiceUseCore.measure(pin,row.getString("manifestChunk"),receipt,receiptSha)?:return
            val output=value.getString("outputSha256")
            checked(c,pin,output)?.let{Index(c).use{index->index.remember(pin,it)};return}
            val result=receipt.getJSONObject("nativeResult")
            val work=result.getString("audioWork");require(p.sha.matches(work))
            val path=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/$work/audio-publication.signed")
            require(path.canonicalFile==path)
            val publication=NexusPhoneReview.load(AtomicFile(path),Int.MAX_VALUE.toLong(),true)?:return
            val files=receipt.getJSONArray("files")
            val waveform=(0 until files.length()).map{files.getJSONObject(it)}.single{it.getString("sha256")==output}
            if(publication.getString("schema")!="nexus.audio-publication/1"||publication.getString("work")!=work||
                publication.getLong("bytes")!=waveform.getLong("bytes")||!p.same(publication.getJSONObject("result"),result))return
            value.put("publicationProofSha256",p.digest(publication))
            value.put("consumerProfile","E06").put("consumerNamespace",receipt.getString("namespace"))
                .put("consumerRevision",receipt.getString("revision")).put("consumerSha256",receipt.getString("executableSha256"))
            retain(c,pin,output,value,s);return
        }
        if(ref.profile=="K05"&&receipt.optString("profile")=="E05"){
            val row=NexusKnowledgeFiles.resolve(c,ref.namespace,ref.sha)
            val pin=NexusKnowledgeFiles.binding(row)
            require(pin.profile==ref.profile&&pin.namespace==ref.namespace&&pin.revision==ref.revision&&pin.sha==ref.sha)
            val value=NexusCreatorArtistUseCore.measure(pin,row.getString("manifestChunk"),receipt,receiptSha)?:return
            val output=value.getString("outputSha256")
            checked(c,pin,output)?.let{Index(c).use{index->index.remember(pin,it)};return}
            value.put("consumerProfile","E05").put("consumerNamespace",receipt.getString("namespace"))
                .put("consumerRevision",receipt.getString("revision")).put("consumerSha256",receipt.getString("executableSha256"))
            retain(c,pin,output,value,s);return
        }
        if(ref.profile=="K06"&&receipt.optString("profile")=="E04"){
            val row=NexusKnowledgeFiles.resolve(c,ref.namespace,ref.sha)
            val pin=NexusKnowledgeFiles.binding(row)
            require(pin.profile==ref.profile&&pin.namespace==ref.namespace&&pin.revision==ref.revision&&pin.sha==ref.sha)
            val value=NexusCreatorMotionUseCore.measure(pin,row.getString("manifestChunk"),receipt,receiptSha)?:return
            val output=value.getString("outputSha256")
            checked(c,pin,output)?.let{Index(c).use{index->index.remember(pin,it)};return}
            value.put("consumerProfile","E04").put("consumerNamespace",receipt.getString("namespace"))
                .put("consumerRevision",receipt.getString("revision")).put("consumerSha256",receipt.getString("executableSha256"))
            retain(c,pin,output,value,s);return
        }
        if(ref.profile=="K03"){collectArtwork(c,ref,receipt,receiptSha,s);return}
        if(ref.profile!="K02"||receipt.optString("profile")!="E07")return
        val used=NexusKnowledgeFiles.resolve(c,ref.namespace,ref.sha)
        val pin=NexusKnowledgeFiles.binding(used)
        require(pin.profile==ref.profile&&pin.namespace==ref.namespace&&pin.revision==ref.revision&&pin.sha==ref.sha)
        val result=receipt.optJSONObject("nativeResult")?:return
        if(result.optString("schema")!=NexusWritingSequence.SCHEMA)return
        val files=receipt.getJSONArray("files")
        if(files.length()!=1)return
        val meta=files.getJSONObject(0)
        if(meta.getString("mime")!="text/plain"||meta.getString("file")!="output-0.txt")return
        val output=meta.getString("sha256")
        val verified=checked(c,pin,output)
        if(verified!=null){
            Index(c).use{it.remember(pin,verified)}
            return
        }
        val sections=NexusWritingSequence.effectiveSections(result)
        if(sections.none{section->section.optJSONObject("writtenMethodologyEvidence")?.optJSONArray("policies")?.let{rows->
            (0 until rows.length()).any{i->rows.getJSONObject(i).let{it.optString("namespace")==pin.namespace&&it.optString("revision")==pin.revision&&it.optString("sha256")==pin.sha}}
        }==true})return
        val id=receipt.getString("id")
        val stub=NexusIntegratedResults.Saved(id,"E07","","text/plain","output-0.txt",meta.getLong("bytes"),output,0L)
        val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,stub))
        require(saved.sha==output&&saved.bytes==meta.getLong("bytes")&&saved.namespace==receipt.getString("namespace")&&
            saved.revision==receipt.getString("revision")&&saved.producer==receipt.getString("executableSha256"))
        val index=NexusAnimationWriting.index(result,saved).getJSONArray("sections")
        val originalStamp=file.lastModified()
        val measured=NexusPhoneBudget.exclusive(c,s){
            NexusVisualKnowledge.read(c,pin,s){native->
                fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
                    .put("namespace",pin.namespace).put("revision",pin.revision)
                val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",used.getString("manifestChunk")).toString()))
                require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K02")
                val exports=manifest.getJSONObject("exports")
                if(!exports.has("methodology.evaluate-written"))return@read null
                val profileObject=exports.getJSONObject("asterion.profile").getString("object")
                val records=JSONObject(native.request(query("get").put("kind","objects").put("id",profileObject)
                    .put("pointer","/payload/data/methodology/writtenPolicy").put("limit",1).toString())).getJSONArray("records")
                require(records.length()==1&&records.getJSONObject(0).getString("id")==profileObject&&records.getJSONObject(0).getBoolean("present"))
                val policy=records.getJSONObject(0).getJSONObject("value")
                val proofs=mutableListOf<JSONObject>();var unresolved=0;var eligible=0
                RandomAccessFile(file,"r").use{reader->
                    for((i,section) in sections.withIndex()){
                        s.throwIfCanceled()
                        val producer=section.optJSONObject("writtenMethodologyEvidence")?:continue
                        val policies=producer.optJSONArray("policies")?:continue
                        if((0 until policies.length()).none{j->policies.getJSONObject(j).let{
                            it.optString("namespace")==pin.namespace&&it.optString("revision")==pin.revision&&it.optString("sha256")==pin.sha
                        }})continue
                        eligible++
                        // The whole retained original was rehashed by the
                        // existing evolution receipt, so an exact signed
                        // section observation can resume without another
                        // evaluator invocation or re-reading its text.
                        val prior=reopenSection(c,pin,output,i+1,receiptSha,section.getString("literalSha256"))
                        if(prior!=null){proofs+=prior;continue}
                        val phase=NexusCreatorDownstreamCore.context(result,section,i+1,sections.size)
                        if(phase==null){unresolved++;continue}
                        val span=index.getJSONObject(i)
                        val extent=span.getLong("bytes")
                        if(extent>Int.MAX_VALUE||!NexusJournalWire.admitLocal(extent,12))throw NexusResidentBudget.MemoryPressure()
                        require(span.getString("sha256")==section.getString("literalSha256")&&span.getLong("offset")>=0&&span.getLong("offset")<=reader.length()-extent)
                        val bytes=ByteArray(extent.toInt());reader.seek(span.getLong("offset"))
                        var at=0
                        while(at<bytes.size){s.throwIfCanceled();val n=minOf(65536,bytes.size-at);reader.readFully(bytes,at,n);at+=n}
                        val text=String(bytes,Charsets.UTF_8)
                        require(text.toByteArray(Charsets.UTF_8).contentEquals(bytes)&&p.digest(text)==span.getString("sha256"))
                        val request=JSONObject().put("method","nativeWrittenMethodologyLiteral").put("expected",pin.revision)
                            .put("literal",text).put("literalSha256",span.getString("sha256"))
                            .put("mode",phase.first).put("writingContext",phase.second)
                        producer.optJSONObject("actualAcquiredSemanticOperands")?.let{semantic->
                            val graph=semantic.getJSONObject("eventOrder")
                            val observation=section.optJSONObject("narrativeObservation")
                            if(observation==null&&graph.length()>0){unresolved++;return@let}
                            if(observation!=null){
                                request.put("semanticObservationPolicy","exact-retained-parser-claims/1")
                                    .put("narrativeObservation",observation)
                                    .put("semanticScopes",org.json.JSONArray(graph.keys().asSequence().toList().sorted()))
                            }
                        }
                        if(producer.optJSONObject("actualAcquiredSemanticOperands")?.optJSONObject("eventOrder")?.length()?.let{it>0}==true&&
                            !request.has("narrativeObservation"))continue
                        val wire=request.toString()
                        NexusJournalWire.admit(wire.toByteArray(Charsets.UTF_8).size,NexusJournalWire.request,8)
                        val independent=JSONObject(native.request(wire))
                        val matched=NexusCreatorDownstreamCore.compare(section,producer,independent,policy,pin.namespace,pin.revision,pin.sha)
                        if(matched==null)unresolved++else{
                            s.throwIfCanceled()
                            NexusPhoneReview.save(sectionProof(c,pin,output,i+1),JSONObject().put("schema","nexus.creator-downstream-methodology-section/1")
                                .put("knowledgeSha256",pin.sha).put("knowledgeRevision",pin.revision).put("outputSha256",output)
                                .put("receiptSha256",receiptSha).put("ordinal",i+1).put("proof",matched))
                            proofs+=matched
                        }
                    }
                }
                require(file.isFile&&file.length()==saved.bytes&&file.lastModified()==originalStamp)
                val summary=NexusCreatorDownstreamCore.summarize(proofs)
                summary.put("verifiedPositiveUse",summary.getBoolean("verifiedPositiveUse")&&unresolved==0&&eligible==proofs.size)
                    .put("eligibleSections",eligible).put("unresolvedSections",unresolved)
                    .put("sectionEvidenceDigest",p.digest(JSONObject().put("verified",org.json.JSONArray(proofs))))
            }
        }?:return
        if(measured.getInt("eligibleSections")==0)return
        val value=measured.put("schema",NexusCreatorDownstreamCore.SCHEMA)
            .put("knowledgeNamespace",pin.namespace).put("knowledgeRevision",pin.revision).put("knowledgeSha256",pin.sha)
            .put("consumerProfile","E07").put("consumerNamespace",saved.namespace).put("consumerRevision",saved.revision)
            .put("consumerSha256",saved.producer).put("outputSha256",output).put("receiptSha256",receiptSha)
        s.throwIfCanceled()
        NexusPhoneReview.save(proof(c,pin.sha,output),value)
        Index(c).use{it.remember(pin,value)}
    }
}
