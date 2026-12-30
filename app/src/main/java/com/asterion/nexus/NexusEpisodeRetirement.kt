package com.asterion.nexus

import android.content.Context
import android.media.MediaExtractor
import android.util.AtomicFile
import com.openlocal.office.core.FgPermanentStorage
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import com.asterion.nexus.NexusDownloadV11Contract.Receipt

/** Retirement is an independent, durable consequence of a certified
 * assembly, never a renderer cleanup or an instruction derived from names. */
internal object NexusEpisodeRetirement {
    private val recovery=NexusDownloadV11RetirementRecovery
    private const val ENCODED_RETIREMENT_HELD="Re-encoded source retained: full audio/video content continuity has not been certified"
    private const val REORDERED_RETIREMENT_HELD="Reordered video source retained: raw decode clock or complete audiovisual content has not been certified"
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Episode retirement paused")}
    private fun root(c:Context)=File(c.noBackupFilesDir,"episode-source-retirement").canonicalFile.also{require(it.isDirectory||it.mkdirs()||it.isDirectory)}
    private fun file(c:Context,sha:String,location:Long)=AtomicFile(File(root(c),"$sha-$location.json")).also{require(NexusAssemblyRequest.HEX.matches(sha)&&location>0)}
    private fun read(c:Context,sha:String,location:Long):JSONObject?{val f=file(c,sha,location);if(!f.baseFile.isFile&&!File(f.baseFile.path+".bak").isFile)return null
        return JSONObject(f.readFully().toString(Charsets.UTF_8)).also{require(it.getString("outputSha")==sha&&it.getLong("outputLocation")==location)}}
    private fun save(c:Context,row:JSONObject){val a=file(c,row.getString("outputSha"),row.getLong("outputLocation"));val out=a.startWrite();try{out.write(row.toString().toByteArray(Charsets.UTF_8));a.finishWrite(out)}catch(t:Throwable){a.failWrite(out);throw t}}
    private fun receipt(r:NexusRegistry.RemoteLocation)=Receipt(r.account,r.path,r.fsId,r.length,r.sha256,r.md5)
    private fun json(r:Receipt)=JSONObject().put("account",r.account).put("path",r.path).put("id",r.remoteId).put("bytes",r.bytes).put("sha256",r.sha256).put("md5",r.checksum)
    private fun receipt(r:JSONObject)=Receipt(r.getString("account"),r.getString("path"),r.getLong("id"),r.getLong("bytes"),r.getString("sha256"),r.getString("md5"))
    private fun same(r:Receipt,actual:NexusRegistry.RemoteLocation)=r.account==actual.account&&r.remoteId==actual.fsId&&r.sha256==actual.sha256&&r.bytes==actual.length&&r.checksum.equals(actual.md5,true)
    private fun rows(j:JSONObject)=j.getJSONArray("sources").let{a->(0 until a.length()).map(a::getJSONObject)}
    private fun allTerminal(j:JSONObject)=rows(j).all{recovery.terminal(it.getString("state"))}
    private fun journal(c:Context,id:String,encoded:Boolean):ByteArray{
        require(NexusAssemblyRequest.HEX.matches(id));val f=File(File(c.filesDir,if(encoded)"nexus-video-projects" else "nexus-assemblies"),"$id.json")
        return AtomicFile(f).openRead().use{NexusEpisodeResources.readReceipt(it,"Episode retirement journal")}
    }
    private fun fullTrackSource(source:NexusVideoExport.Source,encoded:Boolean):Boolean{
        if(source.otherTracks!=0||source.audioTracks.size>1)return false
        if(!encoded)return true // exact remux already verifies every admitted packet
        // The editing clock is whole milliseconds. Reject a unique extra
        // audio tail, an unknown duration or a packet outside that clock.
        val end=Math.multiplyExact(source.duration,1000L);val r=MediaExtractor()
        try{r.setDataSource(source.file.absolutePath)
            if(r.trackCount!=1+source.audioTracks.size)return false
            for(i in 0 until r.trackCount){val f=r.getTrackFormat(i);if(!f.containsKey("durationUs")||f.getLong("durationUs")>end+999L)return false;r.selectTrack(i)}
            while(r.sampleTrackIndex>=0){active{false};if(r.sampleTime>=end)return false;if(!r.advance())break}
            return true
        }finally{r.release()}
    }
    /** New compatible alternate audio route requires an independent complete
     * per-track byte/PTS readback and exact per-source mapping. A legacy
     * sole-main-track receipt can never be promoted to this authority. */
    private fun allAudioPreserved(source:NexusVideoExport.Source,proof:JSONObject,row:JSONObject,main:Int,
                                  spans:List<NexusEpisodeRetirementProof.Span>,textCertified:Boolean):Boolean=runCatching{
        check((source.otherTracks==0||textCertified)&&source.audioTracks.size>1&&spans.isNotEmpty())
        val output=proof.getJSONObject("additional_audio_validation")
        check(output.getString("method")=="all-extra-audio-payload-pts/1")
        val verified=output.getJSONArray("tracks")
        val declared=row.getJSONArray("additional_audio")
        check(verified.length()==source.audioTracks.size-1&&declared.length()==verified.length()&&
            source.audioTracks.any{it.index==main&&NexusEpisodeLanguage.declared(it.language)==row.getString("audio_language")})
        val actualTracks=source.audioTracks.filter{it.index!=main}.associateBy{it.index}
        val used=hashSetOf<Int>();val languages=hashSetOf<String>()
        val sourceRows=proof.getJSONArray("sources")
        for(i in 0 until verified.length()){
            val extra=declared.getJSONObject(i);val completed=verified.getJSONObject(i)
            val index=extra.getInt("track");val language=extra.getString("language")
            check(used.add(index)&&languages.add(language)&&NexusEpisodeLanguage.declared(actualTracks.getValue(index).language)==language&&
                completed.getString("language")==language&&extra.getLong("packets")>0&&completed.getLong("max_pts_delta_us") in 0L..1000L&&
                NexusAssemblyRequest.HEX.matches(completed.getString("packet_sha256")))
            var count=0L
            for(j in 0 until sourceRows.length()){
                val tracks=sourceRows.getJSONObject(j).getJSONArray("additional_audio")
                val match=(0 until tracks.length()).map(tracks::getJSONObject).single{it.getString("language")==language}
                count=Math.addExact(count,match.getLong("packets"))
            }
            check(count==completed.getLong("packets")&&count>0L)
        }
        check(used==actualTracks.keys)
        // The global exact A/V complement is independently checked below.
        // Every removed interval involving this source must additionally
        // prove each actual language-specific packet and relative clock.
        val repeats=proof.getJSONArray("exact_repeat_proofs")
        val mapped=(0 until sourceRows.length()).map(sourceRows::getJSONObject).associateBy{it.getString("sha256")}
        for(j in 0 until repeats.length()){
            val repeat=repeats.getJSONObject(j)
            val removed=repeat.getString("source_sha");val retained=repeat.getString("retained_source_sha")
            if(source.item.sha256!=removed&&source.item.sha256!=retained)continue
            val extraWitness=repeat.getJSONArray("additional_audio_witness")
            val removedTracks=mapped.getValue(removed).getJSONArray("additional_audio")
            val retainedTracks=mapped.getValue(retained).getJSONArray("additional_audio")
            check(extraWitness.length()==languages.size&&removedTracks.length()==languages.size&&retainedTracks.length()==languages.size)
            val witnessed=hashSetOf<String>()
            for(k in 0 until extraWitness.length()){
                val w=extraWitness.getJSONObject(k);val language=w.getString("language")
                check(language in languages&&witnessed.add(language)&&w.getLong("packets")>0L&&
                    NexusAssemblyRequest.HEX.matches(w.getString("packet_clock_sha256")))
                val actualRemoved=(0 until removedTracks.length()).map(removedTracks::getJSONObject).single{it.getString("language")==language}
                val actualRetained=(0 until retainedTracks.length()).map(retainedTracks::getJSONObject).single{it.getString("language")==language}
                check(w.getInt("source_track")==actualRemoved.getInt("track")&&w.getInt("retained_track")==actualRetained.getInt("track"))
            }
            check(witnessed==languages)
        }
        true
    }.getOrDefault(false)
    private data class MemberKey(val season:Int?,val number:Int,val sha:String,val location:Long,val name:String)
    private fun key(m:NexusEpisodeMembership.Member)=MemberKey(m.season,m.number,m.sha,m.location,m.name)
    /** Must be called while the exact automatic/reviewed-automatic sources
     * remain admitted in the existing staging lease. Never enroll generic
     * timeline exports. Admission does not perform any remote mutation. */
    fun admit(c:Context,item:NexusRegistry.Item,ids:List<String>,locations:List<Long>,journal:String,encoded:Boolean):Boolean{
        if(ids.size<2||ids.size!=locations.size||ids.distinct().size!=ids.size||locations.distinct().size!=locations.size)return false
        val reg=NexusRegistry(c);require(NexusEpisodeOutput.journal(reg,item,journal.takeIf{encoded})==journal)
        val raw=journal(c,journal,encoded);val digest=NexusAssemblyRequest.digest(raw);val proof=JSONObject(raw.toString(Charsets.UTF_8))
        require(proof.getString("state")=="INDEXED"&&NexusMediaOutputProof.read(proof).let{it.sha256()==item.sha256&&it.bytes()==item.length})
        require(if(encoded)proof.getString("validation")=="track, duration and representative decode" else proof.getString("validation")=="exact-packet-equality/1")
        NexusEpisodeJoinReview.requireLocations(proof,ids,locations,encoded)
        val intervals=NexusEpisodeJoinReview.intervals(proof,encoded).map{NexusEpisodeRetirementProof.Span(it.sha,it.from,it.until,it.start,it.end,it.track)}
        require(intervals.map{it.sha}.distinct()==ids)
        val existing=read(c,item.sha256,item.locationId)
        if(existing!=null){require(existing.getString("journal")==journal&&existing.getString("journalDigest")==digest);return true}
        val membership=NexusEpisodeMembership.read(c,item)
        val pins=proof.getJSONArray("source_locations");val pinBy=(0 until pins.length()).associate{pins.getJSONObject(it).getString("sha256") to pins.getJSONObject(it)}
        val sources=ids.zip(locations).map{(sha,location)->
            active{false};val source=NexusVideoExport.sourceAt(c,sha,location);val remote=reg.exactVerifiedCloudLocation(source.item)
            require(NexusCorpusProtocol.canonical(NexusVideoExport.locationPin(source.item,remote))==NexusCorpusProtocol.canonical(pinBy.getValue(sha)))
            source to remote
        }
        val sourceMembership=sources.map{(s,_)->NexusEpisodeMembership.forSource(c,s.item)}
        val expected=sources.mapIndexed{i,(s,_)->sourceMembership[i]?.members?.map(::key)?:listOfNotNull(NexusEpisodeOrder.episode(s.item.displayName)?.let{
            MemberKey(it.season,it.number,s.item.sha256,s.item.locationId,s.item.displayName)})}.flatten()
        // Numbered membership is optional for an explicitly selected
        // sequence. Do not invent labels for unnumbered originals; exact
        // ordered renderer pins and receipt still prove their membership.
        if(membership!=null&&expected!=membership.members.map(::key))return false
        if(membership==null&&sourceMembership.any{it!=null})return false
        val exactRows=if(encoded)null else proof.getJSONArray("sources")
        val facts=sources.mapIndexed{i,(s,_)->
            val spans=intervals.filter{it.sha==s.item.sha256};val track=spans.map{it.audioTrack}.distinct().single()
            val rawDuration=exactRows?.getJSONObject(i)?.optLong("source_duration_us",0L)?:0L
            if(!encoded&&spans.any{it.from!=0L||it.until!=null}&&rawDuration<=1L)return false
            val duration=if(!encoded&&rawDuration>1L)rawDuration else Math.multiplyExact(s.duration,1000L)
            val textCertified=!encoded&&exactRows!=null&&s.otherTracks>0&&
                NexusEpisodeSubtitleAssembly.coversEmbedded(c,item,s,exactRows.getJSONObject(i))
            val multi=!encoded&&exactRows!=null&&allAudioPreserved(s,proof,exactRows.getJSONObject(i),track,spans,textCertified)
            val all=multi||(fullTrackSource(s,encoded)||textCertified&&s.audioTracks.size<=1)&&track==(s.audioTracks.singleOrNull()?.index?:-1)
            NexusEpisodeRetirementProof.Source(s.item.sha256,duration,track,all)
        }
        val covered=if(encoded)NexusEpisodeRetirementProof.encodedComplete(facts,intervals,proof.optJSONArray("review_evidence")?:JSONArray(),proof.getBoolean("mute"))
            else NexusEpisodeRetirementProof.exactComplete(facts,intervals,NexusEpisodeRetirementProof.repeats(proof.optJSONArray("exact_repeat_proofs")?:JSONArray()))
        if(!covered)return false
        // Reordered MP4 packet readback establishes exact extractor-visible
        // payloads and presentation clocks but not hidden decode timing.
        // For this newly admitted route require both the independent raw
        // unedited BMFF clock and complete decoded A/V proof. Old monotonic
        // exact remux and encoded policies retain their established meaning.
        val reordered=!encoded&&proof.optLong("reordered_video_packets",0L)>0
        val requiresFidelity=encoded||reordered
        val rawClock=!reordered||NexusEpisodeBmffClock.certified(proof)
        val fidelitySpans=if(reordered)intervals.map{span->
            if(span.until==null)span.copy(until=facts.single{it.sha==span.sha}.durationUs)else span
        }else intervals
        val encodedFidelity=if(requiresFidelity&&rawClock&&facts.all{it.allTracks})try{
            NexusEpisodeEncodedContent.certify(sources.map{it.first},fidelitySpans,NexusVideoInputs.file(c,item),item,digest){Thread.currentThread().isInterrupted}
        }catch(e:InterruptedIOException){throw e}catch(e:Exception){null}else null
        val certificate=if(encodedFidelity!=null)encodedCertificate(item.sha256,item.locationId,digest,encodedFidelity)
            else NexusAssemblyRequest.digest(("episode-retirement/1:"+item.sha256+":"+item.locationId+":"+digest).toByteArray())
        val entries=JSONArray()
        for(i in sources.indices){
            val (source,remote)=sources[i];val fact=facts[i];val spans=intervals.filter{it.sha==source.item.sha256}
            val durableSpans=if(reordered)fidelitySpans.filter{it.sha==fact.sha}else spans
            val entry=JSONObject().put("sha",source.item.sha256).put("location",source.item.locationId).put("name",source.item.displayName)
                .put("durationUs",fact.durationUs).put("spans",JSONArray(durableSpans.map(NexusEpisodeRetirementProof::json))).put("state","held")
            if(encodedFidelity!=null)entry.put("encodedContent",encodedFidelity.getJSONArray("sources").getJSONObject(i))
                .put("encodedContentMethod",NexusEpisodeEncodedContent.METHOD)
            // Exact packet-repeat witnesses may translate a playback
            // position inside a removed duplicate to the surviving scene.
            // Perceptually decoded repeats do not establish an exact clock.
            val rawRepeats=if(encoded)proof.optJSONArray("review_evidence")?:JSONArray()else proof.optJSONArray("exact_repeat_proofs")?:JSONArray()
            val resume=JSONArray()
            for(k in 0 until rawRepeats.length()){
                val r=rawRepeats.getJSONObject(k);if(r.optString("method") !in setOf(NexusEpisodeProofReceipt.METHOD,"editor-retained-exact-av/1")||r.optString("source_sha")!=fact.sha)continue
                val from=r.getLong("source_start_us");val until=r.getLong("source_end_us");val witness=r.getString("retained_source_sha");val wFrom=r.getLong("retained_start_us");val wUntil=r.getLong("retained_end_us")
                val duration=facts.single{it.sha==witness}.durationUs
                val survivor=intervals.singleOrNull{it.sha==witness&&it.from<=wFrom&&(it.until?:duration)>=wUntil&&(it.until?:duration)-it.from==it.outputUntil-it.outputFrom}?:continue
                if(until-from==wUntil-wFrom)resume.put(JSONObject().put("fromUs",from).put("untilUs",until).put("outputFromUs",survivor.outputFrom+wFrom-survivor.from))
            };entry.put("exactWitnessResume",resume)
            val prior=sourceMembership[i];val span=spans.singleOrNull()
            // A recovered prior assembly is only disposable when its entire
            // exact timeline survives and its full ordered member map shifts
            // deterministically into the new member roster.
            val priorEnd=prior?.members?.flatMap{it.outputRangesUs}?.maxOfOrNull{it.second}
            val priorFull=prior==null||span!=null&&span.from==0L&&(span.until==null||span.until==fact.durationUs)&&priorEnd!=null&&
                span.outputUntil-span.outputFrom==priorEnd&&prior.members.all{m->m.outputRangesUs.isNotEmpty()&&membership?.members?.singleOrNull{key(it)==key(m)}?.outputRangesUs==
                    m.outputRangesUs.map{(a,b)->(a+span.outputFrom) to (b+span.outputFrom)}}
            when{
                !fact.allTracks->entry.put("reason","Original has unique or unresolved tracks/ranges")
                // Timeline coverage and representative decoding establish export
                // usability, not preservation of every interior A/V interval.
                // An encoded original cannot be retired on that evidence alone.
                requiresFidelity&&encodedFidelity==null->entry.put("reason",if(reordered)REORDERED_RETIREMENT_HELD else ENCODED_RETIREMENT_HELD)
                remote==null->entry.put("reason","Not an exact selected TeraBox original")
                remote.pinned->entry.put("reason","Original has an independent offline pin")
                !runCatching{NexusEpisodeSubtitleAssembly.covers(c,item,remote.account,remote.path)}.getOrDefault(false)->
                    entry.put("reason","External subtitle companions or their inventory are not certified in the assembled timeline")
                !priorFull->entry.put("reason","Previous assembly's full membership mapping is not certified")
                else->{
                    val cloud=FgTeraboxClient.forScope(c,remote.account);val pin=NexusViewerOriginalPin().bind(remote.account,remote.path,remote.length,null,cloud.selectedFileMetadata(remote.path))
                    pin.requireRetained(remote.account,remote.path,remote.fsId,remote.length,remote.md5)
                    entry.put("state","published").put("old",json(receipt(remote))).put("admittedModified",pin.revision.modified)
                        .put("outputDurationUs",intervals.last().outputUntil)
                        .put("priorAssembly",prior!=null)
                }
            };entries.put(entry)
        }
        val row=JSONObject().put("schema","nexus-episode-retirement/1").put("certificate",certificate).put("journal",journal).put("journalDigest",digest)
            .put("encoded",encoded).put("reordered",reordered).put("outputSha",item.sha256).put("outputLocation",item.locationId).put("outputBytes",item.length).put("outputDurationUs",intervals.last().outputUntil).put("sources",entries)
        if(encodedFidelity!=null)row.put("encodedFidelity",encodedFidelity)
        save(c,row);return true
    }
    private fun encodedCertificate(sha:String,location:Long,journalDigest:String,proof:JSONObject):String{
        val fidelity=NexusAssemblyRequest.digest(NexusCorpusProtocol.canonical(proof).toByteArray(Charsets.UTF_8))
        return NexusAssemblyRequest.digest(("episode-retirement/2:$sha:$location:$journalDigest:$fidelity").toByteArray(Charsets.UTF_8))
    }
    private fun encodedCertified(j:JSONObject,item:NexusRegistry.Item):Boolean=runCatching{
        val proof=j.getJSONObject("encodedFidelity");val journalDigest=j.getString("journalDigest")
        require(proof.getString("method")==NexusEpisodeEncodedContent.METHOD&&proof.getString("outputSha")==item.sha256&&
            proof.getLong("outputLocation")==item.locationId&&proof.getLong("outputBytes")==item.length&&
            proof.getString("journalDigest")==journalDigest&&proof.getLong("durationUs")==j.getLong("outputDurationUs")&&
            encodedCertificate(item.sha256,item.locationId,journalDigest,proof)==j.getString("certificate"))
        val sources=rows(j);val actual=proof.getJSONArray("sources");require(actual.length()==sources.size&&sources.size>=2)
        var clock=0L
        for(i in sources.indices){val source=sources[i];val observed=actual.getJSONObject(i);val span=source.getJSONArray("spans").also{require(it.length()==1)}.getJSONObject(0)
            require(source.getString("encodedContentMethod")==NexusEpisodeEncodedContent.METHOD&&
                NexusCorpusProtocol.canonical(source.getJSONObject("encodedContent"))==NexusCorpusProtocol.canonical(observed))
            if(source.has("old"))require(observed.getLong("bytes")==source.getJSONObject("old").getLong("bytes"))
            require(observed.getString("sha")==source.getString("sha")&&observed.getLong("location")==source.getLong("location")&&observed.getLong("bytes")>0&&observed.getLong("frames")>0&&
                observed.getLong("fromUs")==clock&&clock==span.getLong("outputFromUs")&&observed.getLong("untilUs")==span.getLong("outputUntilUs")&&
                span.getLong("fromUs")==0L&&span.getLong("untilUs")==source.getLong("durationUs")&&observed.getLong("untilUs")-clock==source.getLong("durationUs"))
            for(key in listOf("frameDigest","videoClock","videoSide"))require(NexusAssemblyRequest.HEX.matches(observed.getString(key)))
            val audio=observed.getLong("audioCount");require(audio>=0)
            if(audio>0){for(key in listOf("audioClock","audioPayload"))require(NexusAssemblyRequest.HEX.matches(observed.getString(key)))}else require(observed.isNull("audioClock")&&observed.isNull("audioPayload"))
            clock=observed.getLong("untilUs")
        };require(clock==proof.getLong("durationUs"));true
    }.getOrDefault(false)
    fun pendingOutputs(c:Context):List<Pair<String,Long>> = root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")}.mapNotNull{f->runCatching{
        val j=JSONObject(AtomicFile(f).readFully().toString(Charsets.UTF_8));val sha=j.getString("outputSha");val loc=j.getLong("outputLocation")
        require(f==file(c,sha,loc).baseFile&&j.getString("schema")=="nexus-episode-retirement/1");if(allTerminal(j))null else sha to loc
    }.getOrNull()}
    fun hasPending(c:Context,item:NexusRegistry.Item):Boolean=read(c,item.sha256,item.locationId)?.let{!allTerminal(it)}?:false
    fun status(c:Context,item:NexusRegistry.Item):String?=read(c,item.sha256,item.locationId)?.let{j->
        val r=rows(j);val done=r.count{it.getString("state")=="retired"};val held=r.count{it.getString("state")=="held"};val uncertain=r.count{it.getString("state")=="unavailable-unacknowledged"}
        val pending=r.size-done-held-uncertain
        val encodedHeld=r.any{it.getString("state")=="held"&&it.optString("reason")==ENCODED_RETIREMENT_HELD}
        val reorderedHeld=r.any{it.getString("state")=="held"&&it.optString("reason")==REORDERED_RETIREMENT_HELD}
        "Sources retired: $done · retained: $held"+(if(encodedHeld)" · encoded content continuity not certified" else "")+
            (if(reorderedHeld)" · reordered decode clock/content continuity not certified" else "")+(if(uncertain>0)" · previous location unavailable, deletion unconfirmed: $uncertain" else "")+(if(pending>0)" · awaiting verification: $pending" else "")
    }
    private fun outputReceipt(c:Context,item:NexusRegistry.Item,reg:NexusRegistry,owner:com.openlocal.office.core.FgPermanentStorage.Owner):Receipt?{
        val selected=NexusEpisodePublication.read(c,item)
        val remote=if(selected!=null){
            if(!NexusEpisodePublication.verified(c,item))return null
            val row=NexusEpisodePublication.row(c,item)?:return null;val id=row.fsId?:return null
            reg.remote(owner.browser,id)?.takeIf{it.path==row.path&&it.md5.equals(row.md5,true)&&it.length==row.size}
        }else{
            // Generic publication has no episode-specific destination. The
            // exact registered full-byte original is sufficient only when
            // unambiguous in the permanent account; reopen it before delete.
            reg.verifiedCloudLocations(item.sha256).filter{it.account==owner.browser&&it.length==item.length}.singleOrNull()
        }?:return null
        return receipt(remote).takeIf{it.sha256==item.sha256&&it.bytes==item.length&&reg.hasVerifiedCloudLocation(remote.account,remote.fsId,remote.path,remote.length,remote.md5,remote.sha256)}
    }
    fun process(c:Context,item:NexusRegistry.Item,stop:()->Boolean):Boolean{
        val j=read(c,item.sha256,item.locationId)?:return true
        if(allTerminal(j))return true
        val encoded=j.getBoolean("encoded")
        val journalBytes=journal(c,j.getString("journal"),encoded)
        require(NexusAssemblyRequest.digest(journalBytes)==j.getString("journalDigest"))
        val exactProject=JSONObject(journalBytes.toString(Charsets.UTF_8))
        // Infer this requirement from the hash-bound renderer receipt,
        // never from a missing optional field on a retirement queue row.
        val reordered=!encoded&&exactProject.optLong("reordered_video_packets",0L)>0
        require(!j.has("reordered")||j.getBoolean("reordered")==reordered)
        val requiresFidelity=encoded||reordered
        val fullCertified=requiresFidelity&&encodedCertified(j,item)&&
            (!reordered||NexusEpisodeBmffClock.certified(exactProject))
        // Also fence previously queued encoded exports. They were admitted
        // on the older structural proof; they must never start deletion.
        if(requiresFidelity&&!fullCertified){
            val unstarted=rows(j).filter{it.getString("state")=="published"}
            if(unstarted.isNotEmpty()){
                unstarted.forEach{it.put("state","held").put("reason",if(reordered)REORDERED_RETIREMENT_HELD else ENCODED_RETIREMENT_HELD)}
                save(c,j)
            }
            if(allTerminal(j))return true
        }
        val certificate=j.getString("certificate")
        val owner=FgPermanentStorage.current(c)?.takeUnless{it.paused||it.expired}?:return false
        val reg=NexusRegistry(c);val cloud=FgTeraboxClient.forScope(c,owner.browser)
        val output=if(j.has("outputReceipt"))receipt(j.getJSONObject("outputReceipt"))else outputReceipt(c,item,reg,owner)?:return false
        require(output.account==owner.browser&&output.sha256==item.sha256&&output.bytes==item.length)
        // Recover already committed local cleanup even if a subsequent
        // extension changed the live output, before requiring fresh output.
        NexusDownloadV11Store(c).use{store->
            fun local(entry:JSONObject,old:Receipt,result:NexusDownloadV11RetirementRecovery.Resolution){
                if(!store.finishEpisodeRetirement(old,output,certificate,result))return
                if(reg.retireEpisodeSourceLocation(old.account,old.remoteId,old.sha256,old.bytes,old.checksum,output.sha256,certificate,result.path,result.observedAt))
                    FgTeraboxSearchIndex(c,cloud,old.account,null).use{it.noteFileDeparture(old.account,result.path,old.remoteId,old.bytes,old.checksum)}
                else entry.put("registryLocationRetained",true)
                entry.put("state",result.cause.terminal);save(c,j)
            }
            for(entry in rows(j).filter{!recovery.terminal(it.getString("state"))}){
                val old=receipt(entry.getJSONObject("old"));val done=store.episodeRetirement(old,output,certificate)?.resolution?:continue
                recovery.recoverCommitted(entry,old,reg.remote(old.account,old.remoteId)?.path,done,System.currentTimeMillis());save(c,j)
                NexusPublicationLock.withFolderLock(c.filesDir,old.account,done.path.substringBeforeLast('/').ifEmpty{"/"},stop){local(entry,old,done)}
            }
            if(allTerminal(j))return true
            // One complete verified readback per pass (the publication
            // helper reuses its exact revision proof on subsequent passes).
            if(!NexusDownloadV11Publication.verify(c,output,stop)||!NexusEpisodeSubtitleAssembly.verifyRemote(c,item,stop))return false
            val currentOutput=reg.remote(output.account,output.remoteId)?:return false
            require(same(output,currentOutput));val outPin=NexusViewerOriginalPin().bind(output.account,currentOutput.path,output.bytes,null,cloud.selectedFileMetadata(currentOutput.path));outPin.requireRetained(output.account,currentOutput.path,output.remoteId,output.bytes,output.checksum)
            if(!j.has("outputReceipt")){j.put("outputReceipt",json(output));save(c,j)}
            for(entry in rows(j).filter{!recovery.terminal(it.getString("state"))}){
                active(stop);if(NexusRounderPlaybackActivity.editionPlayerActive())return false
                val old=receipt(entry.getJSONObject("old"));if(old.account!=owner.browser||old.remoteId==output.remoteId){entry.put("state","held").put("reason","Source is not an independent selected object of the current permanent account");save(c,j);continue}
                val phase=recovery.step(entry.getString("state"));val recorded=recovery.resolution(entry)
                val current=reg.remote(old.account,old.remoteId)
                val replacement=NexusEpisodeReplacement.load(c,item)
                val isPrior=replacement?.prior?.let{it.browser==old.account&&it.id==old.remoteId&&it.sha==old.sha256&&it.bytes==old.bytes&&it.md5.equals(old.checksum,true)}==true
                val backup=if(isPrior&&replacement?.completed==true&&entry.optBoolean("priorAssembly"))NexusCloudOperations.target(replacement.prior.path.substringBeforeLast('/').ifEmpty{"/"},replacement.backupName)else null
                val allowedPath=backup?:old.path
                val path=recorded?.path?:if(phase==NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE)recovery.requestPath(entry,old,current?.path)else allowedPath
                if(path.isNullOrEmpty())continue
                NexusPublicationLock.withFolderLocks(c.filesDir,old.account,listOf(path.substringBeforeLast('/').ifEmpty{"/"},currentOutput.path.substringBeforeLast('/').ifEmpty{"/"}),stop){
                    active(stop);if(NexusRounderPlaybackActivity.editionPlayerActive())return@withFolderLocks
                    outPin.qualifiedRevision().requireDetails(cloud.selectedFileMetadata(currentOutput.path))
                    if(!store.reserveEpisodeRetirement(old,output,certificate,entry.getLong("location"),item.locationId,entry.toString())){
                        if(phase==NexusDownloadV11RetirementRecovery.Step.INSPECT_EXACT_OLD){entry.put("state","held").put("reason","Independent source membership or custody must be retained");save(c,j)}
                        return@withFolderLocks
                    }
                    try{
                        if(recorded!=null){local(entry,old,recorded);return@withFolderLocks}
                        if(phase==NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE){
                            if(cloud.confirmedPathAbsent(old.account,path)){
                                val result=recovery.observeAbsence(entry,path,System.currentTimeMillis());save(c,j);local(entry,old,result);return@withFolderLocks
                            }
                            if(entry.getString("state")=="delete-accepted")return@withFolderLocks
                        }
                        if(phase==NexusDownloadV11RetirementRecovery.Step.INSPECT_EXACT_OLD&&cloud.confirmedPathAbsent(old.account,path)){
                            entry.put("state","held").put("reason","Previous selected location unavailable before retirement request; no deletion attribution").put("priorLocationUnavailable",true);save(c,j);return@withFolderLocks
                        }
                        val source=reg.findLocation(entry.getLong("location"),old.sha256)?:return@withFolderLocks
                        val actual=reg.exactVerifiedCloudLocation(source)
                        if(actual==null||!same(old,actual)||actual.path!=allowedPath||actual.path!=path||actual.pinned||isPrior&&backup==null){
                            if(phase==NexusDownloadV11RetirementRecovery.Step.INSPECT_EXACT_OLD){entry.put("state","held").put("reason","Exact selected source moved, changed or remains independently retained");save(c,j)}
                            return@withFolderLocks
                        }
                        val pin=NexusViewerOriginalPin().bind(old.account,path,old.bytes,null,cloud.selectedFileMetadata(path));pin.requireRetained(old.account,path,old.remoteId,old.bytes,old.checksum)
                        val revision=pin.qualifiedRevision()
                        if(phase==NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE&&!recovery.mayRetryPresent(entry,revision))return@withFolderLocks
                        if(phase==NexusDownloadV11RetirementRecovery.Step.INSPECT_EXACT_OLD&&backup==null&&revision.modified!=entry.getLong("admittedModified")){
                            entry.put("state","held").put("reason","Source revision changed since certified assembly");save(c,j);return@withFolderLocks
                        }
                        // A previously requested encoded deletion may be reconciled
                        // if absence was proved above, but must not be reissued.
                        if(requiresFidelity&&!fullCertified){entry.put("state","held").put("reason",if(reordered)REORDERED_RETIREMENT_HELD else ENCODED_RETIREMENT_HELD);save(c,j);return@withFolderLocks}
                        // Older admitted receipts did not include sidecar
                        // custody. Recheck under the actual folder lock before
                        // requesting a new deletion or retrying one still present.
                        val companions=runCatching{
                            !NexusEpisodeSubtitleAssembly.covers(c,item,old.account,old.path)
                        }.getOrNull()
                        if(companions==null)return@withFolderLocks
                        if(companions){
                            entry.put("state","held").put("reason","External subtitle timeline not certified");save(c,j);return@withFolderLocks
                        }
                        if(!reg.preserveEpisodeRetirement(source,item,actual,currentOutput,revision,outPin.qualifiedRevision(),certificate,entry.toString())){
                            if(phase==NexusDownloadV11RetirementRecovery.Step.INSPECT_EXACT_OLD){entry.put("state","held").put("reason","Independent source history or derivative must remain available");save(c,j)}
                            return@withFolderLocks
                        }
                        active(stop);if(NexusRounderPlaybackActivity.editionPlayerActive())return@withFolderLocks
                        outPin.qualifiedRevision().requireDetails(cloud.selectedFileMetadata(currentOutput.path))
                        recovery.request(entry,old,revision);save(c,j)
                        if(!store.markEpisodeRetirementStarted(old,output,certificate))return@withFolderLocks
                        cloud.deleteSelectedCloud(old.account,revision,old.checksum)
                        entry.put("state","delete-accepted");save(c,j)
                        if(!cloud.confirmedPathAbsent(old.account,path))return@withFolderLocks
                        val result=recovery.observeAbsence(entry,path,System.currentTimeMillis());save(c,j);local(entry,old,result)
                    }finally{store.releaseEpisodeRetirement(old,output,certificate)}
                }
            }
        }
        return allTerminal(j)
    }
}
