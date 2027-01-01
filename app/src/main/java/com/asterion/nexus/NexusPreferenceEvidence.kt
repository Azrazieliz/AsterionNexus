package com.asterion.nexus

import android.content.Context
import com.ailm.android.runtime.CorePreferenceEvidence
import com.ailm.android.runtime.StandaloneRuntime
import java.security.MessageDigest
import android.os.CancellationSignal
import android.os.PowerManager
import android.util.Log
import org.json.JSONObject
import com.azrael.pixivdumpsync.AsterionContentSuggestions

/** Durable owner-event ingress. The outbox records the act of rating, not
 * ownership, external favourites, technical analysis, or previous predictions. */
internal object NexusPreferenceEvidence {
    private val digest=Regex("[0-9a-f]{64}")
    private val gate=Any()
    private fun hash(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun facet(role:String,key:String,value:String)=NexusPersonalUnderstanding.Facet(role,key,value)
    internal fun mimeDomain(mime:String?):String?=when{
        mime==null->null
        mime=="application/vnd.asterion"||mime.contains("asterion")->null
        mime.startsWith("image/")->"Artworks"
        mime.startsWith("audio/")->"Audio"
        mime=="application/epub+zip"||mime.startsWith("application/vnd.comicbook")->"Books"
        mime.startsWith("model/")->"3D Assets"
        // These are factual format families, not guessed acquisition
        // modules, genres or content classifications. A verified actual
        // destination/publication (including book ZIP and game assets) wins.
        mime.startsWith("video/")->"Video"
        NexusFileOpen.gamePackage(mime,null)->"Games"
        mime=="application/pdf"||mime=="text/plain"||NexusOfficeDocuments.readable(mime,null)||NexusOfficeDocuments.editable(mime,null)||NexusSpreadsheet.supported(mime,null)->"Documents"
        NexusFileOpen.zipReader(mime)||NexusArchiveOperation.supported(mime,null)->"Archives"
        else->null
    }
    private data class DescriptorObservation(val work:NexusPersonalUnderstanding.Work,val authorityWork:NexusPersonalUnderstanding.Work,
        val fields:Set<Pair<String,String>>,val authority:String?,val verifiedPublication:Boolean,
        val publisherMetadata:List<String>)
    private fun descriptorObservation(c:Context,sha:String,source:CorePreferenceEvidence.Work?=null):DescriptorObservation{
        // For exact retained originals use the intersection of live Core
        // aliases, not whichever individual image supplied this callback.
        val retained=StandaloneRuntime.retainedPreferenceWork(c,sha)
        val core=retained?:source
        val identity="sha:$sha"
        val contexts=NexusDownloadV11Store(c).use{it.workContextsForDigest(sha)}
        val selected=contexts.groupBy{it.module}.entries.singleOrNull()
        val facts=selected?.value.orEmpty().flatMap{context->
            // Use the exact same scoped, sanitized publisher parser as
            // discovery. A provider title can contain a signed request/URL;
            // it is not an independently trustworthy preference feature.
            val metadata=runCatching{JSONObject(context.metadata)}.getOrDefault(JSONObject())
            if(!metadata.has("title")&&context.title.isNotBlank())metadata.put("title",context.title)
            NexusDownloadV11Preference.facets(metadata.toString())
        }
        val folderDomains=if(selected==null)NexusRegistry(c).retainedResultIndex().use{h->
            val places=h.readableDatabase.rawQuery("SELECT account,path FROM remote_locations WHERE sha256=? AND verified_at>0",arrayOf(sha)).use{r->
                buildList{while(r.moveToNext())add(r.getString(0) to r.getString(1))}
            }
            NexusDownloadV11Store(c).use{store->
                places.flatMap{(account,path)->store.destinationDomains(account,path)}.distinct()
            }
        } else emptyList()
        fun category(value:String?)=when(value){"artwork"->"Artworks";"cosplay"->"Cosplays";else->null}
        val domain=category(retained?.category) ?: selected?.key ?: folderDomains.singleOrNull() ?: if(contexts.map{it.module}.distinct().size>1||folderDomains.size>1)"Library" else if(core!=null)category(core.category)?:"Artworks" else NexusRegistry(c).retainedResultIndex().use{h->
            h.readableDatabase.rawQuery("SELECT mime FROM originals WHERE sha256=? UNION SELECT mime FROM device_content_proofs WHERE sha256=? UNION SELECT mime FROM preference_rating_source_mime WHERE sha=?",
                arrayOf(sha,sha,sha)).use{r->buildSet{while(r.moveToNext())mimeDomain(r.getString(0))?.let(::add)}.singleOrNull()}
        } ?: "Library"
        val cohort=selected?.value.orEmpty().mapNotNull{it.cohort}.distinct().singleOrNull()?:identity
        // Canonical Core observations take priority over an obsolete publisher
        // identity, but source-provided creator/genre facts remain separate.
        val inherited=if(core?.identitiesReviewed==true)
            facts.filterNot{it.key=="character"||it.key=="series"} else facts
        val currentCore=core?.facets.orEmpty().map{facet(it.role,it.key,it.value)}
        val occupied=(inherited+currentCore).map{it.role to it.key}.toSet()
        val equivalent=NexusGalleryEditionFacts.retained(c,sha)?.facets.orEmpty().filter{
            (it.role to it.key) !in occupied && !(core?.identitiesReviewed==true&&it.role=="subject")
        }
        val work=NexusPersonalUnderstanding.Work(domain,identity,cohort,
            (inherited+currentCore+equivalent).distinct())
        val fields=buildSet {
            if(selected!=null)addAll(NexusDownloadV11Preference.descriptorFacetKeys())
            // Provider attribution is not current canonical review for an
            // illustration. Do not remove a prior established identity on
            // the basis of an unreviewed publisher alias alone.
            if(domain in setOf("Artworks","Cosplays")&&retained?.identitiesReviewed!=true){
                remove("subject" to "character");remove("subject" to "series")
            }
            addAll(equivalent.map{it.role to it.key})
            if(retained!=null){
                add("observed" to "attribute");add("observed" to "tag")
                if(retained.identitiesReviewed){add("subject" to "character");add("subject" to "series")}
            }
        }
        // Scope of current factual authority. Missing/ambiguous observation
        // is not proof of a correction. For a registered original MIME or
        // unique verified folder supplies domain only, not subject fields.
        val authority=when{
            retained!=null&&selected!=null->"core-consensus+verified-publication"
            retained!=null->"core-consensus"
            selected!=null->"verified-publication"
            source==null&&folderDomains.size==1->"verified-destination"
            source==null&&domain!="Library"&&registeredLibraryOriginal(c,sha)->"registered-original-mime"
            else->null
        }
        // A per-image fallback can still describe a current screen but is
        // not an independently agreed authority for a shared exact work.
        val provedPublisher=if(retained?.identitiesReviewed==true)facts.filterNot{it.key=="character"||it.key=="series"}else facts
        val proved=work.copy(facets=(provedPublisher+retained?.facets.orEmpty().map{facet(it.role,it.key,it.value)}+equivalent).distinct())
        val receipt=authority?.let{sourceName->
            // Exact source shape and scope at observation time; no external
            // URLs, credentials or raw metadata are retained as a preference.
            val facts=contexts.map{it.toString()}.sorted().joinToString("\u001f")
            "$sourceName:"+hash(listOf(identity,proved.domain,proved.cohort,proved.facets.sortedBy{it.toString()}.toString(),
                fields.sortedBy{it.toString()}.toString(),folderDomains.sorted().toString(),facts).joinToString("\u001e"))
        }
        return DescriptorObservation(work,proved,fields,receipt,contexts.isNotEmpty(),selected?.value.orEmpty().map{it.metadata})
    }
    private fun descriptor(c:Context,sha:String,source:CorePreferenceEvidence.Work?=null)=descriptorObservation(c,sha,source).work
    private fun registeredLibraryOriginal(c:Context,sha:String)=NexusRegistry(c).retainedResultIndex().use{h->
        h.readableDatabase.rawQuery("""SELECT 1 FROM originals WHERE sha256=?
            UNION SELECT 1 FROM device_content_proofs WHERE sha256=? LIMIT 1""",arrayOf(sha,sha)).use{it.moveToFirst()}
    }
    private fun reconcile(c:Context,observation:DescriptorObservation):NexusPersonalUnderstanding.Work{
        // Use the actually reconciled base for this projection as well;
        // otherwise its raw per-image alias could re-introduce the same
        // unsupported identity through currentWork's union.
        val current=observation.authority
        if(current!=null){
            if(current.startsWith("registered-original-mime:")){
                // A departed/missing source can still have an immutable
                // Registry original record. Its generic MIME cannot replace
                // previously established domain, source cohort or identity.
                val previous=NexusPersonalUnderstanding.retainedDescriptorView(c,observation.work,emptySet(),false).work
                if(!previous.domain.equals("Library",true))return previous
            }
            val actual=NexusPersonalUnderstanding.reconcileRetainedDescriptor(c,observation.authorityWork,observation.fields,current)
                ?:observation.authorityWork
            NexusPersonalUnderstanding.reconcileReviewedSubject(c,observation.authorityWork,observation.fields,current)
            // Source-specific tier metadata is a projection of this exact
            // authority work, not an additional model feature or score.
            if(NexusPreferenceTiers.eligible(c,actual.identity.removePrefix("sha:")))
                updateTierSource(c,actual.identity.removePrefix("sha:"),actual.domain,observation.publisherMetadata)
            return actual
        }
        return NexusPersonalUnderstanding.retainedDescriptorView(c,observation.work,emptySet(),false).work
    }
    /** Exact canonical K07 labels and verified catalogue metadata, with
     * embedded media attribution kept descriptive. The existing learning
     * descriptor remains unchanged; only the Tier presentation consumes
     * these precise identities and classifications. */
    private fun updateTierSource(c:Context,sha:String,domain:String,publisher:List<String>){
        val core=StandaloneRuntime.retainedPreferenceWork(c,sha,includeTierFacts=true)
        val rows=publisher.mapNotNull{runCatching{JSONObject(it)}.getOrNull()}
        val identities=core?.tierIdentities.orEmpty().toMutableList()
        val fields=linkedSetOf<String>()
        if(core?.identitiesReviewed==true)fields.addAll(listOf("characters","series","tags","classification"))
        // A missing unreviewed alias is not authority to erase an earlier
        // accepted fact. An actual manual tag may still be admitted later.
        if(core?.tierIdentities.orEmpty().any{it.category=="tags"})fields+="tags"
        if(core?.tierClassifications.orEmpty().isNotEmpty())fields+="classification"
        fun names(m:JSONObject,vararg keys:String):List<String> = keys.flatMap{key->when(val value=m.opt(key)){
            is String->listOf(value)
            is org.json.JSONArray->List(value.length()){value.optString(it)}
            else->emptyList()
        }}.map(String::trim).filter{it.isNotBlank()&&!it.contains("://")&&it.none(Char::isISOControl)}.distinct()
        val d=domain.lowercase(java.util.Locale.ROOT)
        fun fallback(category:String,label:String){
            identities+=CorePreferenceEvidence.TierIdentity(category,"",label)
        }
        // Direct publisher identifiers are scoped; only independently verified
        // reciprocal Pixiv/X links merge same-person accounts cross-site.
        if(d=="artworks"&&rows.isNotEmpty()){
            fields+="illustration-artists"
            NexusDownloadV11ArtCatalogue(c).use{catalog->for(m in rows.sortedBy{if(it.optString("site").equals("Pixiv",true))0 else 1}){
                val site=m.optString("site").lowercase(java.util.Locale.ROOT)
                val id=m.optString("artistId").takeIf{it.matches(Regex("[1-9][0-9]*"))}
                val names=names(m,"artistName","creator","artist","artists")
                val label=names.firstOrNull{!it.all(Char::isDigit)}?:names.firstOrNull()?:continue
                if(site !in setOf("pixiv","x")||id==null){fallback("illustration-artists",label);continue}
                val canonical=if(site=="pixiv")"pixiv:$id"else{
                    val peers=catalog.reciprocalLinks(false,id).map{it.optString("artistId")}.distinct()
                    val peer=peers.singleOrNull()
                    if(peer!=null&&catalog.reciprocalLinks(true,peer).map{it.optString("artistId")}.distinct()==listOf(id))"pixiv:$peer"else "x:$id"
                }
                identities+=CorePreferenceEvidence.TierIdentity("illustration-artists",canonical,label,names)
            }}
        }
        if(d=="cosplays"&&rows.isNotEmpty()){
            fields+="cosplayers"
            rows.flatMap{names(it,"cosplayer","artist","creator","performer")}.distinct().forEach{fallback("cosplayers",it)}
        }
        if(d in setOf("porn","photographs","photography","models")&&rows.isNotEmpty()){
            fields+="models"
            rows.flatMap{names(it,"model","actress","actor","performer","creditedNames")}.distinct().forEach{fallback("models",it)}
        }
        val embedded=if(d=="audio"||d=="music")NexusNonvisualMediaObservation.tierEmbedded(c,sha)else null
        val music=if(d=="audio"||d=="music"){
            rows.mapNotNull{m->when(m.optString("audioFormat").ifBlank{m.optString("audioKind")}.lowercase(java.util.Locale.ROOT)){
                "music","song","soundtrack","recording"->true
                "sound","voice","asmr","audio-drama","speech","sound-effect"->false
                else->null
            }}.distinct().singleOrNull()?:embedded?.music?:if(d=="music")true else null
        }else null
        val artists=rows.flatMap{names(it,"artist","artists")}.distinct()
        if(music!=false&&(d=="audio"||d=="music")&&(artists.isNotEmpty()||music==true&&embedded?.artist!=null)){
            fields+="music-artists"
            // Prefer exact per-recording publisher artist attribution. A
            // scoped explicit artist ID is not a composer, producer or
            // unrelated release credit. Embedded-only Artist is included
            // only in genuinely established Music, not unknown spoken audio.
            fun canonicalCredit(m:JSONObject,id:String):String?{
                if(id.isBlank()||id.any(Char::isISOControl))return null
                val explicit=runCatching{java.net.URI(id)}.getOrNull()
                if(explicit?.scheme in setOf("https","http")&&explicit?.host!=null&&explicit.rawUserInfo==null){
                    // Ignore request/query tokens; the declared public
                    // entity's host/path identifies that provider's artist.
                    val host=explicit.host.lowercase(java.util.Locale.ROOT)
                    val path=explicit.path?.trimEnd('/')?.takeIf{it.isNotBlank()}?:return null
                    return "audio-credit:"+hash(host+":"+path)
                }
                val source=runCatching{java.net.URI(m.optString("workUrl").ifBlank{m.optString("url")}).host}.getOrNull()?.lowercase(java.util.Locale.ROOT)
                    ?:return null
                return "audio-credit:"+hash(source+":"+id)
            }
            for(label in artists.ifEmpty{listOfNotNull(embedded?.artist)}){
                val ids=rows.filter{it.optString("audioCreditScope")=="recording"}.flatMap{m->
                    val credits=m.optJSONArray("credits")?:return@flatMap emptyList<String>()
                    List(credits.length()){credits.optJSONObject(it)}.filterNotNull().mapNotNull{credit->
                        if(!credit.optString("name").equals(label,true))null
                        else canonicalCredit(m,credit.optString("artistId"))
                    }
                }.distinct()
                val id=ids.singleOrNull()
                if(id==null)fallback("music-artists",label)
                else identities+=CorePreferenceEvidence.TierIdentity("music-artists",id,label)
            }
        }
        if(rows.isNotEmpty()||embedded?.genre!=null){
            fields+="genres"
            rows.flatMap{names(it,"genre","genres")}.ifEmpty{listOfNotNull(embedded?.genre)}.distinct().forEach{fallback("genres",it)}
        }
        NexusPreferenceTiers.sourceFacts(c,sha,identities,core?.tierClassifications.orEmpty(),fields,music)
    }

    /** Existing owner-event worker uses this exact local metadata route for
     * preexisting evaluated originals and later observed embedded metadata. */
    internal fun refreshTierSource(c:Context,sha:String){
        if(!NexusPreferenceTiers.eligible(c,sha))return
        val observation=descriptorObservation(c,sha)
        val resolved=reconcile(c,observation)
        // When prior retained authority survives an unavailable publisher,
        // the embedded/Core source may still have newly measured facts.
        updateTierSource(c,sha,resolved.domain,observation.publisherMetadata)
    }
    /** The ordinary dirty-index projection uses a fresh source observation.
     * Never import a stale candidate's retained metadata as a new authority. */
    private fun verifiedDescriptorObservation(c:Context,sha:String):DescriptorObservation? {
        if(!digest.matches(sha))return null
        val observation=descriptorObservation(c,sha)
        return observation.takeIf{it.verifiedPublication||registeredLibraryOriginal(c,sha)}
    }
    internal fun reconcileProjectedDescriptor(c:Context,sha:String):NexusPersonalUnderstanding.Work? =
        verifiedDescriptorObservation(c,sha)?.let{reconcile(c,it)}
    /** Do not reintroduce a stale raw alias into a corrected descriptor
     * through read-only currentWork union or an owner comparison payload.
     * Signed authority-fenced callers must wait for an outstanding current
     * factual correction; background study can use its observed domain. */
    fun verifiedLibraryDescriptor(c:Context,sha:String,requireCurrent:Boolean=false):NexusPersonalUnderstanding.Work? {
        val observation=verifiedDescriptorObservation(c,sha)?:return null
        val current=observation.authority!=null
        if(requireCurrent&&!current&&observation.work.domain=="Library")return null
        if(observation.authority?.startsWith("registered-original-mime:")==true){
            val previous=NexusPersonalUnderstanding.retainedDescriptorView(c,observation.work,emptySet(),false).work
            if(!previous.domain.equals("Library",true))return previous
        }
        val view=NexusPersonalUnderstanding.retainedDescriptorView(c,
            if(current)observation.authorityWork else observation.work,observation.fields,current)
        if(requireCurrent)check(!view.correctionPending){"PREFERENCE_REVISION_CONFLICT"}
        return view.work
    }
    @JvmStatic fun markLibraryChanged(c:Context,sha:String){
        runCatching{NexusUsageEvidence.changed(c,sha)}
        runCatching{NexusLibraryPreferenceProjection.mark(c,sha);nudge(c)}
    }
    private fun authorityWork(sha:String)=NexusPersonalUnderstanding.Work("Library","sha:$sha")
    private fun record(c:Context,sha:String,score:Int?,time:Long,dimension:String?=null,actual:NexusPersonalUnderstanding.Work?=null){
        require(digest.matches(sha)&&time>=0)
        // The immutable owner event must replay identically even if a newer
        // recognition correction changed its descriptors while the process
        // was offline. Facts are revised separately.
        val work=authorityWork(sha)
        val id="${if(time==0L)"legacy-owner-rating" else "owner-rating"}:$sha:$time:${dimension.orEmpty()}:${score?:-101}"
        if(dimension==null){
            NexusPreferencePredictionJournal.feedback(c,actual?:descriptor(c,sha),score,id,time)
            NexusPersonalUnderstanding.recordRating(c,work,score,id,time)
            NexusUsageEvidence.changed(c,sha)
            // This is a subsequent genuine explicit whole-work judgement,
            // never the old predicted rating or the fact of deletion.
            if(time>0){
                val current=NexusPersonalUnderstanding.activeRatingEvent(c,work)
                if(current!=null&&current.score==score&&current.observedAt==time){
                    val released=NexusDownloadV11Store(c).use{
                        val restoreReleased=it.releaseRatingRestorationForOriginal(sha,time)
                        if(score!=null&&score>=com.ailm.android.runtime.PersonalRating.AUTOMATIC_DELETE_BELOW)
                            it.releaseRatingPolicyForOriginal(sha,time)
                        restoreReleased
                    }
                    if(released){
                        NexusAutomaticRatingDeletion.enqueue(c,sha)
                        StandaloneRuntime.enqueueCoreRatingPolicyOriginal(c,sha)
                    }
                }
            }
        }else NexusPersonalUnderstanding.recordFeatureRating(c,work,facet("owner-quality-dimension",dimension,dimension),score,id,time)
    }
    fun suggestion(c:Context,sha:String,stillCurrent:()->Boolean={true}):String =
        galleryAssessment(c,sha,stillCurrent)?.label ?: "Assessment pending"
    /** One operational suggestion criterion used by the Gallery control,
     * exact sequence sort and low-rating policy. Provisional fits remain
     * learning diagnostics, not a second owner-visible numerical rating. */
    internal data class Qualified(val estimate:NexusPersonalUnderstanding.Estimate,val confidence:Double,val calibrationCohorts:Int?)
    internal fun qualified(c:Context,work:NexusPersonalUnderstanding.Work,estimate:NexusPersonalUnderstanding.Estimate):Qualified?{
        if(estimate.family.isNullOrBlank()||estimate.family==NexusPersonalUnderstanding.PROVISIONAL_FAMILY||
            !com.ailm.android.runtime.PersonalRating.isScore(estimate.rating)||estimate.support<=0||
            !estimate.confidence.isFinite()||estimate.confidence !in 0.5..1.0)return null
        val revision=NexusPreferencePredictionJournal.revision(c,work.domain)
        val adjustment=NexusPreferencePredictionJournal.attenuation(c,work.domain,estimate,revision,work)
        val confidence=estimate.confidence*(adjustment?.factor?:1.0)
        if(!confidence.isFinite()||confidence !in 0.5..1.0||NexusPreferencePredictionJournal.revision(c,work.domain)!=revision)return null
        return Qualified(estimate,confidence,adjustment?.cohorts)
    }
    fun galleryAssessment(c:Context,sha:String,stillCurrent:()->Boolean={true}):com.ailm.android.runtime.StandaloneRuntime.GalleryRatingSuggestion?{
        if(!digest.matches(sha))return null
        val work=reconcile(c,descriptorObservation(c,sha))
        val dependency=NexusPersonalUnderstanding.dependencyRevision(c,work)
        val estimate=NexusLibraryPreferenceProjection.estimate(c,work)?:return null
        val accepted=qualified(c,work,estimate)?:return null
        check(stillCurrent()&&NexusPersonalUnderstanding.dependencyRevision(c,work)==dependency){"Selected original or preference evidence changed"}
        NexusPreferencePredictionJournal.remember(c,work,estimate)
        val label=accepted.calibrationCohorts?.let{"calibrated confidence · $it independent prior outcomes"}?:"model confidence"
        return com.ailm.android.runtime.StandaloneRuntime.GalleryRatingSuggestion(estimate.rating,"Suggested personal rating: ${estimate.rating}/100 · ${estimate.support} independent examples · ${(accepted.confidence*100).toInt()}% $label")
    }
    @JvmStatic fun nudge(c:Context){if(c.applicationContext is android.app.Application){
        runCatching{NexusInitiativeWorker.nudge(c,"evidence")}
        runCatching{NexusInitiativeWorker.nudge(c,"gallery-assessment")}
    }}
    fun install(context:Context){
        val c=context.applicationContext
        CorePreferenceEvidence.port=object:CorePreferenceEvidence.Port{
            override fun prediction(work:CorePreferenceEvidence.Work):CorePreferenceEvidence.Prediction?=prediction(work,false)
            override fun predictionDisplay(work:CorePreferenceEvidence.Work):CorePreferenceEvidence.Prediction?=prediction(work,true)
            private fun prediction(work:CorePreferenceEvidence.Work,display:Boolean):CorePreferenceEvidence.Prediction?{
                val actual=reconcile(c,descriptorObservation(c,work.sha,work))
                val estimate=NexusPersonalUnderstanding.predict(c,actual)?:return null
                val accepted=qualified(c,actual,estimate)?:return null
                // Only an actual presented qualified forecast enters the
                // pre-feedback journal; a sort is a read, not presentation.
                if(display)NexusPreferencePredictionJournal.remember(c,actual,estimate)
                return CorePreferenceEvidence.Prediction(estimate.rating,estimate.confidence,estimate.support,
                    estimate.revision,accepted.confidence,accepted.calibrationCohorts,false)
            }
            override fun projection(work:CorePreferenceEvidence.Work):CorePreferenceEvidence.Projection{
                val actual=reconcile(c,descriptorObservation(c,work.sha,work));val domain=actual.domain.lowercase(java.util.Locale.ROOT)
                val terms=NexusPersonalUnderstanding.dependencyTerms(c,actual)
                val before=NexusPersonalUnderstanding.dependencyRevisionForTerms(c,domain,terms)
                val prediction=NexusPersonalUnderstanding.predict(c,actual)?.let{estimate->
                    qualified(c,actual,estimate)?.let{CorePreferenceEvidence.Prediction(estimate.rating,estimate.confidence,
                        estimate.support,estimate.revision,it.confidence,it.calibrationCohorts,false)}
                }
                check(NexusPersonalUnderstanding.dependencyTerms(c,actual)==terms&&
                    NexusPersonalUnderstanding.dependencyRevisionForTerms(c,domain,terms)==before){"Personal projection changed during prediction"}
                return CorePreferenceEvidence.Projection(domain,terms,prediction,before)
            }
            override fun projectionCurrent(projection:CorePreferenceEvidence.Projection):Boolean=
                projection.dependencyRevision>=0&&NexusPersonalUnderstanding.dependencyRevisionForTerms(c,projection.domain,projection.terms)==projection.dependencyRevision
            override fun changed(domain:String,since:Long,after:String,limit:Int)=
                NexusPersonalUnderstanding.changedDependencies(c,domain,since,after,limit)
            override fun changedThrough(domain:String,since:Long,through:Long,after:String,limit:Int)=
                NexusPersonalUnderstanding.changedDependencies(c,domain,since,after,limit,through)
            override fun revision()=NexusPersonalUnderstanding.revision(c)
            override fun predictionGeneration()=NexusPersonalUnderstanding.PREDICTION_GENERATION
            override fun calibrationRevision(domain:String)=NexusPreferencePredictionJournal.revision(c,domain)
            override fun ownerJudgement(sha:String):CorePreferenceEvidence.OwnerJudgement?{
                if(!digest.matches(sha))return null
                val authority=NexusPersonalUnderstanding.activeRatingEvent(c,authorityWork(sha))?.let{
                    CorePreferenceEvidence.OwnerJudgement(it.score,it.observedAt)
                }
                // The exact explicit registry write (including a clear) is
                // authoritative immediately, while its outbox is recovering.
                // Legacy edition-inherited/Knowledge labels are not votes.
                val local=NexusRegistry(c).retainedResultIndex().use{h->
                    h.readableDatabase.rawQuery("""SELECT score,observed_at FROM preference_rating_clock WHERE sha256=?
                        UNION ALL SELECT r.score,r.updated_at FROM file_ratings r WHERE r.sha256=?
                        AND NOT EXISTS(SELECT 1 FROM content_relations x WHERE x.output_sha=r.sha256 AND x.kind IN ('book_append_supersedes','media_edition_supersedes'))
                        AND NOT EXISTS(SELECT 1 FROM preference_nonmedia_ratings n WHERE n.sha256=r.sha256)
                        ORDER BY 2 DESC LIMIT 1""",arrayOf(sha,sha)).use{r->
                        if(r.moveToFirst())CorePreferenceEvidence.OwnerJudgement(r.getInt(0).takeIf{it in -100..100},r.getLong(1)) else null
                    }
                }
                return if(local!=null&&(authority==null||local.observedAt>authority.observedAt))local else authority
            }
            override fun nudge()=NexusPreferenceEvidence.nudge(c)
            override fun record(event:CorePreferenceEvidence.OwnerEvent)=NexusPreferenceEvidence.record(c,event.work.sha,event.score,event.time,event.dimension,descriptor(c,event.work.sha))
            override fun correct(work:CorePreferenceEvidence.Work,revision:Long,observedAt:Long){
                // Re-read the current exact consensus, including all
                // source-current aliases, rather than replaying an obsolete
                // image's tags over a corrected shared identity.
                reconcile(c,descriptorObservation(c,work.sha,work))
            }
        }
    }
    private fun bindRatedDescriptor(c:Context,db:android.database.sqlite.SQLiteDatabase,sha:String,score:Int,time:Long,work:NexusPersonalUnderstanding.Work){
        if(work.domain!="Library")reconcile(c,descriptorObservation(c,sha))
        if(work.domain=="Books"&&score in -100..100)NexusLiteraryStudy.request(c,sha)
        if(score in -100..100)NexusLocalMediaPreference.queue(c,sha,work.domain)
        if(work.domain=="Audio"){
            if(score in -100..100)queueAcoustic(db,sha,time)
            else db.delete("preference_acoustic_pending","sha=? AND observed_at<=?",arrayOf(sha,time.toString()))
        }
        if(work.domain=="Library"&&score in -100..100){
            db.execSQL("INSERT OR IGNORE INTO preference_unresolved_ratings(sha256,score,observed_at,retry_after) VALUES(?,?,?,?)",
                arrayOf(sha,score,time,System.currentTimeMillis()+3600000))
            db.execSQL("UPDATE preference_unresolved_ratings SET score=?,observed_at=? WHERE sha256=? AND observed_at<=?",
                arrayOf(score,time,sha,time))
        }else db.delete("preference_unresolved_ratings","sha256=? AND observed_at<=?",arrayOf(sha,time.toString()))
    }

    private fun cloudSlice(c:Context,db:android.database.sqlite.SQLiteDatabase,stop:()->Boolean):Boolean {
        var progress=false
        // A provider-selected revision is valid explicit feedback even when
        // original bytes have not been opened. Until exact proof it appears
        // under one opaque scope, never as a made-up SHA or generalized taste.
        data class CloudEvent(val id:Long,val key:String,val score:Int,val time:Long)
        val pending=db.rawQuery("""SELECT e.id,e.source_key,e.score,e.observed_at FROM preference_cloud_owner_events e
            LEFT JOIN preference_cloud_resolutions b ON b.source_key=e.source_key WHERE e.retry_after<=?
            ORDER BY CASE WHEN b.source_key IS NULL THEN 1 ELSE 0 END,CASE WHEN b.source_key IS NULL THEN e.id ELSE -e.observed_at END LIMIT 32""",
            arrayOf(System.currentTimeMillis().toString())).use{r->buildList{while(r.moveToNext())add(CloudEvent(r.getLong(0),r.getString(1),r.getInt(2),r.getLong(3)))}}
        for(e in pending){
            if(stop())return progress
            try {
                val sha=db.rawQuery("SELECT sha FROM preference_cloud_resolutions WHERE source_key=?",arrayOf(e.key)).use{r->if(r.moveToFirst())r.getString(0) else null}
                if(sha!=null){
                    // Once the same exact provider revision has a digest,
                    // all queued historical choices migrate to that exact
                    // identity with their original actual timestamps.
                    val alias=NexusPersonalUnderstanding.Work("Library","cloud:${e.key}","unresolved:cloud-revision")
                    val exact=authorityWork(sha)
                    val exactEvent="cloud-alias-migration:${e.key}:$sha:${e.time}:${e.score}"
                    val value=e.score.takeIf{it in -100..100}
                    val bound=NexusPersonalUnderstanding.boundCloudAlias(c,alias)
                    if(bound==null){
                        val active=NexusPersonalUnderstanding.activeRatingEvent(c,alias)
                        if(active!=null&&(active.observedAt<e.time||(active.observedAt==e.time&&active.score!=value))){
                            // The verified latest owner event may have arrived
                            // before this outbox projected the prior alias.
                            NexusPersonalUnderstanding.recordRating(c,alias,value,"cloud-owner-rating:${e.key}:${e.time}:${e.score}",e.time)
                        }
                        if(active!=null&&active.observedAt>e.time)throw IllegalStateException("Newer selected cloud opinion awaits migration")
                    }else require(bound=="sha:$sha"){"Conflicting bound preference revision"}
                    NexusPersonalUnderstanding.migrateCloudRating(c,alias,exact,value,exactEvent,e.time)
                    NexusUsageEvidence.changed(c,sha)
                    val work=descriptor(c,sha)
                    NexusPreferencePredictionJournal.feedback(c,work,e.score.takeIf{it in -100..100},exactEvent,e.time)
                    bindRatedDescriptor(c,db,sha,e.score,e.time,work)
                    db.execSQL("INSERT OR IGNORE INTO preference_migrated_exact_events(sha,score,observed_at) VALUES(?,?,?)",
                        arrayOf(sha,e.score,e.time))
                    db.delete("preference_cloud_aliases","source_key=?",arrayOf(e.key))
                }else {
                    val id="cloud-owner-rating:${e.key}:${e.time}:${e.score}"
                    val work=NexusPersonalUnderstanding.Work("Library","cloud:${e.key}","unresolved:cloud-revision")
                    NexusPersonalUnderstanding.recordRating(c,work,e.score.takeIf{it in -100..100},id,e.time)
                    db.execSQL("INSERT OR IGNORE INTO preference_cloud_aliases(source_key,event_id,observed_at) VALUES(?,?,?)",arrayOf(e.key,id,e.time))
                    db.execSQL("UPDATE preference_cloud_aliases SET event_id=?,observed_at=? WHERE source_key=? AND observed_at<=?",
                        arrayOf(id,e.time,e.key,e.time))
                }
                db.delete("preference_cloud_owner_events","id=?",arrayOf(e.id.toString()))
                progress=true
            }catch(error:Exception){
                Log.w("NexusPreferenceEvidence","Selected cloud owner feedback retained for retry",error)
                db.execSQL("UPDATE preference_cloud_owner_events SET retry_after=? WHERE id=?",arrayOf(System.currentTimeMillis()+60000,e.id))
            }
        }
        if(stop())return progress
        // Recover existing retained provider-scoped user feedback once.
        data class Key(val account:String,val fs:Long,val bytes:Long,val modified:Long,val md5:String,val done:Boolean=false)
        val cursor=db.rawQuery("SELECT account,fs_id,bytes,modified,md5,done FROM preference_cloud_history_cursor WHERE singleton=1",null).use{r->
            if(r.moveToFirst())Key(r.getString(0),r.getLong(1),r.getLong(2),r.getLong(3),r.getString(4),r.getInt(5)==1)
            else Key("",0,0,0,"")}
        if(cursor.done)return progress
        val rows=db.rawQuery("""SELECT account,fs_id,bytes,modified,md5,score,updated_at FROM cloud_object_ratings
            WHERE (account,fs_id,bytes,modified,md5)>(?,?,?,?,?) ORDER BY account,fs_id,bytes,modified,md5 LIMIT 64""",
            arrayOf(cursor.account,cursor.fs.toString(),cursor.bytes.toString(),cursor.modified.toString(),cursor.md5)).use{r->
            buildList{while(r.moveToNext())add(Triple(Key(r.getString(0),r.getLong(1),r.getLong(2),r.getLong(3),r.getString(4)),r.getInt(5),r.getLong(6)))}
        }
        db.beginTransactionNonExclusive()
        try {
            for((key,score,time) in rows)if(time>0)db.execSQL("INSERT OR IGNORE INTO preference_cloud_owner_events(source_key,score,observed_at) VALUES(?,?,?)",
                arrayOf(NexusRegistry.cloudPreferenceKey(key.account,key.fs,key.bytes,key.modified,key.md5),score,time))
            val last=rows.lastOrNull()?.first?:cursor
            db.execSQL("INSERT OR REPLACE INTO preference_cloud_history_cursor(singleton,account,fs_id,bytes,modified,md5,done) VALUES(1,?,?,?,?,?,?)",
                arrayOf(last.account,last.fs,last.bytes,last.modified,last.md5,if(rows.isEmpty())1 else 0))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }

    /** One bounded transaction-backed Library batch. No originals are opened. */
    private fun registrySlice(c:Context,stop:()->Boolean):Boolean {
        var progress=false
        NexusRegistry(c).retainedResultIndex().use{helper->
            val db=helper.writableDatabase
            if(!stop())progress=cloudSlice(c,db,stop)||progress
            data class Event(val id:Long,val sha:String,val score:Int,val time:Long)
            val events=db.rawQuery("SELECT id,sha256,score,observed_at FROM preference_owner_events WHERE retry_after<=? ORDER BY id LIMIT 48",arrayOf(System.currentTimeMillis().toString())).use{r->
                buildList{while(r.moveToNext())add(Event(r.getLong(0),r.getString(1),r.getInt(2),r.getLong(3)))}
            }
            for(e in events){
                if(stop())return progress
                try {
                val work=descriptor(c,e.sha)
                record(c,e.sha,e.score.takeIf{it in -100..100},e.time,actual=work)
                bindRatedDescriptor(c,db,e.sha,e.score,e.time,work)
                db.delete("preference_owner_events","id=?",arrayOf(e.id.toString()))
                progress=true
                }catch(error:Exception){
                    Log.w("NexusPreferenceEvidence","Owner event retained for retry",error)
                    db.execSQL("UPDATE preference_owner_events SET retry_after=? WHERE id=?",arrayOf(System.currentTimeMillis()+60000,e.id))
                }
            }
            if(stop())return progress
            data class Deferred(val sha:String,val time:Long,val retry:Long)
            val now=System.currentTimeMillis()
            val delayed=db.rawQuery("SELECT sha256,observed_at,retry_after FROM preference_unresolved_ratings WHERE retry_after<=? ORDER BY retry_after LIMIT 24",
                arrayOf(now.toString())).use{r->buildList{while(r.moveToNext())add(Deferred(r.getString(0),r.getLong(1),r.getLong(2)))}}
            for(e in delayed){
                if(stop())return progress
                val work=descriptor(c,e.sha)
                if(work.domain!="Library"){
                    reconcile(c,descriptorObservation(c,e.sha))
                    if(work.domain=="Books")NexusLiteraryStudy.request(c,e.sha)
                    if(work.domain=="Audio")queueAcoustic(db,e.sha,e.time)
                    NexusLocalMediaPreference.queue(c,e.sha,work.domain)
                    db.delete("preference_unresolved_ratings","sha256=? AND observed_at=?",arrayOf(e.sha,e.time.toString()))
                    progress=true
                }else db.execSQL("UPDATE preference_unresolved_ratings SET retry_after=? WHERE sha256=? AND observed_at=?",
                    arrayOf(now+3600000,e.sha,e.time))
            }
            if(stop())return progress
            data class Historical(val sha:String,val score:Int,val time:Long,val inherited:Boolean)
            val cursor=db.rawQuery("SELECT cursor FROM preference_rating_ingress_state WHERE name='history'",null).use{r->if(r.moveToFirst())r.getString(0) else ""}
            if(cursor=="DONE")return progress
            val rows=db.rawQuery("""SELECT r.sha256,r.score,r.updated_at,
                (EXISTS(SELECT 1 FROM content_relations x WHERE x.output_sha=r.sha256 AND x.kind IN ('book_append_supersedes','media_edition_supersedes')) OR EXISTS(SELECT 1 FROM preference_nonmedia_ratings n WHERE n.sha256=r.sha256))
                FROM file_ratings r WHERE r.sha256>? AND NOT EXISTS(SELECT 1 FROM preference_cloud_resolutions b
                    JOIN preference_cloud_owner_events e ON e.source_key=b.source_key WHERE b.sha=r.sha256 AND e.observed_at=r.updated_at)
                AND NOT EXISTS(SELECT 1 FROM preference_migrated_exact_events m WHERE m.sha=r.sha256 AND m.score=r.score AND m.observed_at=r.updated_at)
                ORDER BY r.sha256 LIMIT 128""",arrayOf(cursor)).use{r->
                buildList{while(r.moveToNext())add(Historical(r.getString(0),r.getInt(1),r.getLong(2),r.getInt(3)==1))}
            }
            db.beginTransactionNonExclusive()
            try {
                for(e in rows)if(!e.inherited&&e.time>0)
                    db.execSQL("INSERT OR IGNORE INTO preference_owner_events(sha256,score,observed_at) VALUES(?,?,?)",
                        arrayOf(e.sha,e.score,e.time))
                db.execSQL("INSERT OR REPLACE INTO preference_rating_ingress_state(name,cursor) VALUES('history',?)",
                    arrayOf(rows.lastOrNull()?.sha?:"DONE"))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        return true
    }
    /** An ordinal comparison can justify factual study without becoming a
     * rating or enlarging the independent numerical calibration population. */
    fun studyAllowed(c:Context,work:NexusPersonalUnderstanding.Work,space:String?=null,revision:String?=null):Boolean =
        NexusPersonalUnderstanding.ownerRating(c,work)!=null||NexusPersonalUnderstanding.hasActiveExactComparison(c,work)||
            NexusPersonalUnderstanding.hasActiveExactFeature(c,work)||NexusPersonalUnderstanding.studyPopulationReady(c,work.domain,space,revision)

    fun literaryStudyAllowed(c:Context,sha:String):Boolean{
        val current=verifiedLibraryDescriptor(c,sha)?:return false
        return current.domain.equals("Books",true)&&studyAllowed(c,current)
    }
    fun queueUnratedAcoustic(c:Context,sha:String){
        val registry=NexusRegistry(c);val item=registry.find(sha)?:return
        if(!item.mime.startsWith("audio/"))return
        val work=NexusPersonalUnderstanding.Work("Audio","sha:$sha")
        if(NexusPersonalUnderstanding.ownerRating(c,work)!=null||!NexusPersonalAcousticPreference.needsStudy(c,sha))return
        if(!registry.localPresent(item)&&NexusOrdinaryAcousticObservation.retained(c,sha,item.length)==null)return
        registry.retainedResultIndex().use{h->
            h.writableDatabase.execSQL("INSERT OR IGNORE INTO preference_acoustic_pending(sha,observed_at) VALUES(?,0)",arrayOf(sha))
        }
    }
    /** A normal authorized audio observation now has an exact retained
     * descriptor. Wake only an eligible factual study, not the rating
     * model's training labels or a new vote. */
    internal fun noticeOrdinaryAcoustic(c:Context,sha:String){
        if(!NexusPersonalAcousticPreference.needsStudy(c,sha))return
        val work=NexusPersonalUnderstanding.Work("Audio","sha:$sha")
        val rating=NexusPersonalUnderstanding.activeRatingEvent(c,work)?.takeIf{it.score!=null}
        NexusRegistry(c).retainedResultIndex().use{h->
            val db=h.writableDatabase
            if(rating!=null)queueAcoustic(db,sha,rating.observedAt)
            else{
                db.execSQL("INSERT OR IGNORE INTO preference_acoustic_pending(sha,observed_at) VALUES(?,0)",arrayOf(sha))
                db.execSQL("UPDATE preference_acoustic_pending SET retry_after=0 WHERE sha=? AND observed_at=0",arrayOf(sha))
            }
        }
        nudge(c)
    }
    private fun queueAcoustic(db:android.database.sqlite.SQLiteDatabase,sha:String,observedAt:Long){
        db.execSQL("INSERT OR IGNORE INTO preference_acoustic_pending(sha,observed_at) VALUES(?,?)",arrayOf(sha,observedAt))
        db.execSQL("UPDATE preference_acoustic_pending SET observed_at=?,retry_after=0 WHERE sha=? AND observed_at<=?",
            arrayOf(observedAt,sha,observedAt))
    }
    private fun idle(c:Context)=((c.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive==false)
    /** Audio decode is not an interactive evidence task. One existing local
     * source at a time, never fetch a missing original, and cancel immediately
     * when foreground use resumes or the autonomous worker is stopped. */
    private fun idleWork(c:Context,stop:()->Boolean,run:(CancellationSignal)->Boolean):Boolean {
        if(stop()||!idle(c))return false
        val signal=CancellationSignal()
        val watch=Thread({
            try{while(!Thread.currentThread().isInterrupted&&!signal.isCanceled){
                if(stop()||!idle(c)){signal.cancel();break}
                Thread.sleep(250)
            }}catch(_:InterruptedException){}
        },"nexus-preference-idle-read").apply{isDaemon=true;start()}
        return try{run(signal)}finally{watch.interrupt()}
    }
    /** New compatible representation bank: one bounded migration over
     * known rated Registry audio, without fetching or rescanning media.
     * Only current genuine ratings and already-local exact originals enter. */
    private fun seedAcousticRevision(c:Context,stop:()->Boolean):Boolean {
        if(stop())return false
        val registry=NexusRegistry(c)
        registry.retainedResultIndex().use{h->
            val db=h.writableDatabase
            val key="acoustic-representation:"+NexusPersonalAcousticPreference.TEXTURE_REVISION
            val cursor=db.rawQuery("SELECT cursor FROM preference_rating_ingress_state WHERE name=?",arrayOf(key)).use{r->if(r.moveToFirst())r.getString(0) else ""}
            if(cursor=="DONE")return false
            val rows=db.rawQuery("""SELECT r.sha256,r.updated_at FROM file_ratings r JOIN originals o ON o.sha256=r.sha256
                WHERE r.sha256>? AND o.mime LIKE 'audio/%' ORDER BY r.sha256 LIMIT 32""",arrayOf(cursor)).use{r->
                buildList{while(r.moveToNext())add(r.getString(0) to r.getLong(1))}}
            var last=cursor
            for((sha,time) in rows){
                if(stop())break
                val work=NexusPersonalUnderstanding.Work("Audio","sha:$sha")
                val item=registry.find(sha)
                if(item!=null&&NexusPersonalUnderstanding.ownerRating(c,work)!=null&&NexusPersonalAcousticPreference.needsStudy(c,sha)&&
                    (registry.localPresent(item)||NexusOrdinaryAcousticObservation.retained(c,sha,item.length)!=null))
                    queueAcoustic(db,sha,time.coerceAtLeast(1))
                last=sha
            }
            db.execSQL("INSERT OR REPLACE INTO preference_rating_ingress_state(name,cursor) VALUES(?,?)",
                arrayOf(key,if(rows.isEmpty())"DONE" else last))
            return rows.isEmpty()||last!=cursor
        }
    }

    private fun advanceAcoustic(c:Context,stop:()->Boolean):Boolean=idleWork(c,stop){signal->
        NexusRegistry(c).retainedResultIndex().use{h->
            val db=h.writableDatabase
            val row=db.rawQuery("SELECT sha,observed_at FROM preference_acoustic_pending WHERE retry_after<=? ORDER BY CASE WHEN observed_at>0 THEN 0 ELSE 1 END,observed_at LIMIT 1",
                arrayOf(System.currentTimeMillis().toString())).use{r->if(r.moveToFirst())r.getString(0) to r.getLong(1) else null}
                ?:return@idleWork false
            val (sha,time)=row
            val rating=NexusPersonalUnderstanding.ownerRating(c,NexusPersonalUnderstanding.Work("Audio","sha:$sha"))
            val done=when {
                rating!=null->NexusPersonalAcousticPreference.observeLocal(c,sha,signal)
                time==0L&&NexusPersonalAcousticPreference.needsStudy(c,sha)->NexusPersonalAcousticPreference.observeUnratedLocal(c,sha,signal)
                else->true // The rated task was withdrawn; not a new inference.
            }
            if(done){
                db.delete("preference_acoustic_pending","sha=? AND observed_at=?",arrayOf(sha,time.toString()))
                true
            }else{
                db.execSQL("UPDATE preference_acoustic_pending SET retry_after=? WHERE sha=? AND observed_at=?",
                    arrayOf(System.currentTimeMillis()+86400000,sha,time))
                false
            }
        }
    }

    /** Registry commits this exact availability token alongside an already
     * verified original. A previous projection may have legitimately found
     * no local bytes. Reconsider only this source, with today's evidence
     * and custody, never the owner's whole Library or a new download.
     * The two queues are idempotent; a process death between enqueuing and
     * acknowledging replays the same factual study, not a second vote. */
    internal fun advanceOriginalAvailability(c:Context,stop:()->Boolean):Boolean {
        if(stop())return false
        val registry=NexusRegistry(c)
        registry.retainedResultIndex().use{h->
            val db=h.writableDatabase
            val rows=db.rawQuery("SELECT sha,revision FROM preference_original_available WHERE retry_after<=? ORDER BY revision LIMIT 24",
                arrayOf(System.currentTimeMillis().toString())).use{r->buildList{while(r.moveToNext())add(r.getString(0) to r.getLong(1))}}
            var progress=false
            for((sha,token) in rows){
                if(stop())return progress
                try{
                    val item=registry.find(sha)
                    if(item!=null&&registry.preferenceLocalOriginalAvailable(item)){
                        NexusUsageEvidence.changed(c,sha)
                        val work=verifiedLibraryDescriptor(c,sha)
                        if(work!=null&&work.domain.equals("Audio",true)&&item.mime.startsWith("audio/")){
                            NexusOrdinaryAcousticObservation.noticeLocal(c,item)
                            if(NexusPersonalAcousticPreference.needsStudy(c,sha)){
                                val rating=NexusPersonalUnderstanding.activeRatingEvent(c,work)?.takeIf{it.score!=null}
                                if(rating!=null)queueAcoustic(db,sha,rating.observedAt)
                                // A withdrawn rating may leave a formerly
                                // rated pending row. This new study is
                                // independently admitted by comparison or
                                // support, not by that old judgement.
                                else db.execSQL("INSERT OR REPLACE INTO preference_acoustic_pending(sha,observed_at) VALUES(?,0)",arrayOf(sha))
                            }
                        }else if(work!=null)NexusLocalMediaPreference.queue(c,sha,work.domain,restored=true)
                        // Independently refresh the everyday suggestion; this
                        // is not a new owner event or a prediction label.
                        db.beginTransactionNonExclusive()
                        try{
                            db.execSQL("INSERT OR REPLACE INTO preference_library_dirty(sha) SELECT sha FROM preference_original_available WHERE sha=? AND revision=?",arrayOf(sha,token))
                            db.delete("preference_original_available","sha=? AND revision=?",arrayOf(sha,token.toString()))
                            db.setTransactionSuccessful()
                        }finally{db.endTransaction()}
                    }else db.delete("preference_original_available","sha=? AND revision=?",arrayOf(sha,token.toString()))
                    progress=true
                }catch(error:Exception){
                    Log.w("NexusPreferenceEvidence","Exact availability observation deferred",error)
                    db.execSQL("UPDATE preference_original_available SET retry_after=? WHERE sha=? AND revision=?",
                        arrayOf(System.currentTimeMillis()+60000,sha,token))
                }
            }
            return progress
        }
    }

    /** Used by ordinary autonomous evidence recovery. Independent sources
     * make progress even if one database or native representation is unavailable. */
    fun runSlice(c:Context,stop:()->Boolean):Boolean=synchronized(gate){
        if(stop())return@synchronized false
        var progressed=false
        if(CorePreferenceEvidence.port==null)install(c)
        progressed=runCatching{NexusPreferencePredictionJournal.recoverWithdrawals(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Calibration withdrawal recovery deferred",it)}.getOrDefault(false)||progressed
        progressed=runCatching{registrySlice(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Library evidence recovery deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{advanceOriginalAvailability(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Exact availability recovery deferred",it)}.getOrDefault(false)||progressed
        if(!stop()){
            val captured=runCatching{NexusUniversalGalleryAssessment.capture(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Gallery assessment intake deferred",it)}.getOrDefault(false)
            if(captured)runCatching{NexusInitiativeWorker.nudge(c,"gallery-assessment")}
            progressed=captured||progressed
        }
        // Full exact-byte verification has its own persistent, network-aware
        // idle lane. A large original can never block owner-event ingress,
        // ordinary suggestion refresh, or unrelated evidence studies.
        if(!stop())progressed=runCatching{NexusLibraryPreferenceProjection.advance(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Library suggestion projection deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{AsterionContentSuggestions.advancePreferenceEvidence(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Explicit suggestion feedback deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{StandaloneRuntime.runCorePreferenceEvidence(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Core evidence recovery deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{NexusE08PersonalBridge.advance(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","E08 representation recovery deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{NexusArtworkPreference.syncPersonal(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Artwork representation recovery deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{seedAcousticRevision(c,stop)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{advanceAcoustic(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Acoustic observation deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{idleWork(c,stop){NexusLocalMediaPreference.advance(c,it)}}.onFailure{Log.w("NexusPreferenceEvidence","Local media observation deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{idleWork(c,stop){NexusLiteraryStudy.advance(c,it)}}.onFailure{Log.w("NexusPreferenceEvidence","Literary study deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{NexusPreferenceCalibrationAgenda.advance(c,stop)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{NexusUsageEvidence.advance(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Local engagement preparation deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{NexusPreferenceTiers.advance(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Tier presentation projection deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{NexusPersonalUnderstanding.materializePending(c,8)}.onFailure{Log.w("NexusPreferenceEvidence","Preference Knowledge projection deferred",it)}.getOrDefault(false)||progressed
        progressed
    }
}
