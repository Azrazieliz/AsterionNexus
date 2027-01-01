package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import kotlinx.serialization.json.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.sqrt

/** Direct source-to-file authoring. Originals are selected or verified by the
 * host, measured using actual decoders, and retained byte-for-byte in the
 * independent file. The native learned constructor must return the full
 * operative derivative; a reference study is never relabelled as creation. */
internal object NexusDirectReferenceCreator {
    private val p=NexusCorpusProtocol
    private const val PAGE=1 shl 20
    data class Source(val file:File,val name:String,val sha:String,val mime:String,val bytes:Long,
                      val observation:JSONObject,val pages:List<JSONObject>,val provenance:String="owner-selected-original",val publicProof:JSONObject?=null,val decodedAudio:File?=null,val localSha1:ByteArray?=null)
    class Sources internal constructor(val title:String,val profile:String,val series:String?,val identity:String?,
                                      val evidence:List<Source>,val written:List<JSONObject>,val observedLibrary:Boolean=false,val originalDesign:JSONObject?=null,val recheck:()->Unit={},val publicRosterProof:JSONObject?=null,val originalArtist:JSONObject?=null,val unknownObservation:JSONObject?=null,val derivedDesign:JSONObject?=null){
        val roots get()=evidence.flatMap{source->source.pages.map{it.getString("expectedDigest")}}
        private fun descriptor(source:Source)=JSONArray(source.pages.map{page->JSONObject()
            .put("chunk",page.getString("expectedDigest")).put("kind",6).put("bytes",page.getLong("length"))})
        fun resourceIds(candidate:JSONObject):Map<String,String>{
            val records=candidate.getJSONObject("records").getJSONObject("objects")
            val profileId=candidate.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            val roster=records.getJSONObject(profileId).getJSONObject("payload").getJSONObject("data").optJSONArray("referenceCustody")
                ?:error("This signed Creator edition does not retain references for the requested Knowledge profile. Select a current acquired Creator edition; originals were not changed.")
            require(roster.length()==evidence.size)
            val actual=linkedMapOf<String,String>()
            for(i in 0 until roster.length()){
                val row=roster.getJSONObject(i);val sha=row.getString("source")
                val source=evidence.single{it.sha==sha};require(!row.getBoolean("independentlyAccepted"))
                val id=row.getString("resource")
                val resource=records.getJSONObject(id);require(resource.getString("type")=="native:resource")
                val payload=resource.getJSONObject("payload")
                require(payload.getString("sha256")==source.sha&&payload.getLong("size")==source.bytes&&payload.getString("mime")==source.mime&&
                    p.canonical(payload.getJSONArray("chunks"))==p.canonical(descriptor(source)))
                val reference=records.getJSONObject(row.getString("reference"))
                require(reference.getString("type")=="knowledge:representation"&&reference.getJSONObject("payload").getString("resource")==id)
                require(actual.put(sha,id)==null)
            }
            return actual
        }
        fun verifyReopened(reader:org.asterion.runtime.NativePackage,candidate:JSONObject,signal:CancellationSignal){
            for((sha,id) in resourceIds(candidate)){
                signal.throwIfCanceled()
                val original=evidence.single{it.sha==sha}
                val response=JSONObject(reader.request(JSONObject().put("method","nativeQuery").put("operation","resourceInfo").put("id",id).toString()))
                val info=response.getJSONObject("info")
                require(info.getString("sha256")==sha&&info.getLong("size")==original.bytes&&
                    p.canonical(info.getJSONArray("chunks"))==p.canonical(descriptor(original)))
            }
        }
        /** Only private host-created pages can gain paths. Native output may
         * contain inline bytes, never host paths. Every original is completely
         * rehashed when the signed writer materializes its pages. */
        fun bind(candidate:JSONObject,maximum:Long,signal:CancellationSignal):JSONArray{
            resourceIds(candidate)
            val declared=candidate.getJSONArray("ownedRoots").let{a->(0 until a.length()).map(a::getString).toSet()}
            val evidenceRoots=candidate.getJSONArray("evidenceRoots").let{a->(0 until a.length()).map(a::getString).toSet()}
            require(evidenceRoots.containsAll(roots)&&declared.containsAll(roots))
            val chunks=candidate.getJSONArray("chunks")
            val result=JSONArray();val seen=HashSet<String>();var total=0L
            for(i in 0 until chunks.length()){
                val row=chunks.getJSONObject(i);require(row.keys().asSequence().toSet()==setOf("kind","bytes","expectedSha256","expectedDigest"))
                val length=row.getJSONArray("bytes").length().toLong()
                val digest=row.getString("expectedDigest")
                require(digest in declared&&p.sha.matches(row.getString("expectedSha256"))&&row.getInt("kind")==6)
                if(seen.add(digest)){total=Math.addExact(total,length);result.put(row)}
            }
            for(source in evidence){
                signal.throwIfCanceled()
                require(source.file.canonicalFile==source.file&&source.file.isFile&&source.file.length()==source.bytes)
                val full=MessageDigest.getInstance("SHA-256")
                RandomAccessFile(source.file,"r").use{input->
                    var offset=0L
                    for(page in source.pages){
                        signal.throwIfCanceled()
                        val size=page.getInt("length");require(size in 1..PAGE&&page.getLong("offset")==offset)
                        val bytes=ByteArray(size);input.readFully(bytes);full.update(bytes)
                        val digest=NexusDirectWrittenCreator.chunkHash(bytes)
                        require(digest==page.getString("expectedDigest")&&NexusCreatorIntake.hash(bytes)==page.getString("expectedSha256"))
                        if(seen.add(digest)){
                            total=Math.addExact(total,size.toLong());result.put(JSONObject(page.toString()).put("path",source.file.path))
                        }
                        offset+=size
                    }
                    require(offset==source.bytes&&input.read()==-1&&p.hex(full.digest())==source.sha)
                }
            }
            require(seen==declared&&total<=maximum){"The complete original set exceeds the current signed output allowance"}
            return result
        }
    }

    /** The decoded audio observation spans the complete recording, not its
     * first seconds. The source stays separate from waveform summaries. */
    internal fun acoustic(file:File,signal:CancellationSignal,retainOpeningSamples:Boolean=true,personalTexture:((List<Double>)->Unit)?=null):JSONObject=RandomAccessFile(file,"r").use{f->
        val fmt=NexusPcmEdit.inspect(f)
        val windows=minOf(24L,fmt.frames).toInt()
        val pulse=NexusCreatorPulseObservation(fmt.rate,fmt.frames)
        val texture=personalTexture?.let{NexusAcousticTexture(fmt.rate)}
        val counts=LongArray(windows);val powers=DoubleArray(windows);val peaks=DoubleArray(windows)
        val diffs=DoubleArray(windows);val crossings=LongArray(windows)
        val samples=Array(windows){JSONArray()}
        var prior=0.0
        val buffer=ByteArray(65536);var position=0;var available=0
        fun nextByte():Int{
            if(position==available){available=f.read(buffer);position=0;require(available>0)}
            return buffer[position++].toInt() and 255
        }
        fun next():Double{
            var raw=0L
            for(i in 0 until fmt.bits/8)raw=raw or (nextByte().toLong() shl (i*8))
            val sign=1L shl (fmt.bits-1);if(raw>=sign)raw-=sign*2
            return raw.toDouble()/sign
        }
        f.seek(fmt.offset)
        for(frame in 0 until fmt.frames){
            if(frame%8192L==0L)signal.throwIfCanceled()
            var mean=0.0;var energy=0.0;var first=0.0
            repeat(fmt.channels){channel->val v=next();if(channel==0)first=v;mean+=v;energy+=v*v}
            mean/=fmt.channels
            texture?.frame(first,mean,energy/fmt.channels)
            pulse.frameEnergy((energy/fmt.channels).coerceIn(0.0,1.0))
            val index=(frame.toDouble()*windows/fmt.frames).toInt().coerceAtMost(windows-1)
            counts[index]++;powers[index]+=energy/fmt.channels
            peaks[index]=maxOf(peaks[index],abs(mean))
            if(frame>0){diffs[index]+=abs(mean-prior);if((mean>=0)!=(prior>=0))crossings[index]++}
            prior=mean
            // Preserve a small real contiguous sample per interval; this is
            // measured context, not a resynthesized or claimed vocal identity.
            if(retainOpeningSamples&&samples[index].length()<32)samples[index].put(mean)
        }
        texture?.let{personalTexture?.invoke(it.finish())}
        JSONObject().put("schema","asterion.creator-acoustic-observation/1")
            .put("sampleRate",fmt.rate).put("channels",fmt.channels).put("frames",fmt.frames)
            .put("temporalRecurrence",pulse.finish())
            .put("intervals",JSONArray((0 until windows).map{i->JSONObject().put("frames",counts[i])
                .put("rms",sqrt(powers[i]/counts[i])).put("peak",peaks[i])
                .put("meanAbsoluteDifference",diffs[i]/counts[i]).put("zeroCrossings",crossings[i])
                .put("observedOpeningSamples",samples[i])}))
    }

    private fun acquire(c:Context,uri:Uri,dir:File,ordinal:Int,profile:String,maximum:Long,signal:CancellationSignal,verifiedLibrary:Boolean=false,verifiedGenerated:Boolean=false,checksumPublicMatch:Boolean=false):Source{
        require(uri.scheme=="content"&&(!uri.authority.isNullOrBlank()))
        val library=uri.authority==c.packageName+".library"
        val known=if(library)NexusLibraryProvider.selectedOriginal(c,uri).also{
            require(NexusLibraryProvider.uriForItem(c,it)==uri)
        }else null
        require(library||(verifiedGenerated&&uri.authority==c.packageName+".generated-content")||(verifiedLibrary&&uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY)||NexusRetainedRead.has(c,uri)||c.checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)==android.content.pm.PackageManager.PERMISSION_GRANTED)
        val name=known?.displayName?:runCatching{c.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{r->if(r.moveToFirst())r.getString(0)else null}}.getOrNull()?:"Original "+(ordinal+1)
        val mime=known?.mime?:c.contentResolver.getType(uri).orEmpty()
        require(mime.startsWith(if(profile=="K05")"audio/" else "image/")){"Select a compatible original"}
        val stage=File(dir,"source-"+ordinal).canonicalFile;require(stage.parentFile==dir)
        val pages=ArrayList<JSONObject>()
        val full=MessageDigest.getInstance("SHA-256")
        val providerMatch=if(checksumPublicMatch)MessageDigest.getInstance("SHA-1")else null
        var count=0L
        NexusVisualKnowledge.studyOriginal(c,uri,signal,true){original,expected->
            require(original.length() in 1..maximum&&original.length()<=NexusPhoneBudget.spendable(dir))
            original.inputStream().buffered().use{input->stage.outputStream().use{out->
                val block=ByteArray(PAGE)
                while(true){
                    signal.throwIfCanceled()
                    var n=0
                    while(n<block.size){val got=input.read(block,n,block.size-n);if(got<0)break;require(got>0);n+=got}
                    if(n==0)break
                    require(n.toLong()<=maximum-count)
                    val exact=if(n==block.size)block else block.copyOf(n)
                    out.write(exact);full.update(exact);providerMatch?.update(exact)
                    pages.add(JSONObject().put("kind",6).put("offset",count).put("length",n)
                        .put("expectedDigest",NexusDirectWrittenCreator.chunkHash(exact)).put("expectedSha256",NexusCreatorIntake.hash(exact)))
                    count+=n
                }
                out.fd.sync()
            }}
            require(count==original.length()&&p.hex(full.digest())==expected)
            if(known!=null){
                val now=NexusLibraryProvider.selectedOriginal(c,uri)
                require(known.registeredSelectionKey()==now.registeredSelectionKey()&&known.sha256==expected&&known.length==count)
            }
            val decoded=if(profile=="K05")File(dir,"decoded-"+ordinal+".wav")else null
            var acousticTexture:List<Double>?=null
            val observation=if(decoded!=null){
                try{NexusAnimationOriginalAudio.convertExistingToWav(stage,decoded,signal,true);acoustic(decoded,signal,personalTexture=if(known!=null)({ acousticTexture=it })else null)}
                catch(e:Exception){decoded.delete();throw e}
            }else NexusVisualKnowledge.sample(stage,expected,signal,true,false,null,null,c,fullResolution=true,directionalStyle=profile=="K04")
            if(decoded!=null&&known!=null){
                // Reuse already measured exact owner-selected Library audio.
                // This does not initiate a second acquisition or influence
                // Creator acceptance, and the personal projection discards
                // ordered samples/no source audio is stored by this route.
                try{
                    val receipt=p.digest(JSONObject().put("source","verified-existing-library-reference")
                        .put("sha256",expected).put("bytes",count))
                    NexusPersonalAcousticPreference.retain(c,expected,count,observation,receipt,allowUnrated=true,texture=acousticTexture)
                }catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
            }
            return@studyOriginal Source(stage,name,expected,mime,count,observation,pages,decodedAudio=decoded,localSha1=providerMatch?.digest())
        }.let{return it}
    }

    /** Capture one exact owner-selected reference before any Theme
     * interpretation. The persisted plan keeps the original digest and
     * actual decoded/learned observations, not the URI or a remote thumbnail.
     * The owner original is never changed. */
    fun captureThemeReference(c:Context,uri:Uri,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject=
        NexusIntegratedExecutables.learningLease(c,"E09"){
        NexusPhoneBudget.exclusive(c,signal){
            require(pin.profile=="E09"&&pin.kind=="integrated")
            val admitted=NexusIntegratedExecutables.retained(c,pin).admission
            val maximum=minOf(admitted.maximumScratchStorageBytes,NexusPhoneBudget.spendable(c.cacheDir),
                admitted.resources.getLong("read_bytes"))
            require(maximum>0)
            NexusPortableStage.open(c.cacheDir.canonicalFile,signal::throwIfCanceled).use{lease->
                val source=acquire(c,uri,lease.directory,0,"K03",maximum,signal)
                val learned=NexusVisualKnowledge.read(c,pin,signal){reader->
                    val model=NexusDirectCreatorPerception.open(c,pin,signal,reader)
                        ?:error("The exact Creator cannot yet interpret a reference image.")
                    require(model.supportsThemeEvidence()){ "The selected Creator has no usable image interpretation route." }
                    model.image(source)
                }
                // Refuse to call a blank or unexecuted observation a combined
                // reference. Keep uncertainty in the actual learned receipt.
                val windows=learned.getJSONArray("windows")
                require((0 until windows.length()).any{i->val row=windows.getJSONObject(i)
                    row.optBoolean("complete")&&p.sha.matches(row.optString("outputSha256"))&&(row.optJSONArray("alternatives")?.length()?:0)>0}) {
                    "The reference could not be interpreted by the selected Creator."
                }
                JSONObject().put("schema","nexus.theme-reference-evidence/1").put("sourceSha256",source.sha)
                    .put("sourceBytes",source.bytes).put("mime",source.mime)
                    .put("creatorRevision",pin.revision).put("creatorSha256",pin.sha)
                    .put("observation",source.observation).put("learnedInterpretation",learned)
                    .put("scope","reference-visual-relationships").put("independentlyAccepted",false)
            }
        }
        }

    /** Exact project-owned private raster already captured under ordinary
     * source custody; no externally supplied filesystem path. */
    private fun acquireComposition(c:Context,source:E04Original,dir:File,ordinal:Int,maximum:Long,signal:CancellationSignal):Source{
        val actual=E04Original.reopenExact(c,source.sha,source.bytes,signal);require(actual==source)
        val file=NexusRasterSurvey.original(c,source.sha,signal)
        require(source.bytes<=maximum&&source.bytes<=NexusPhoneBudget.spendable(dir))
        val stage=File(dir,"source-"+ordinal).canonicalFile;require(stage.parentFile==dir)
        val pages=ArrayList<JSONObject>();val hash=MessageDigest.getInstance("SHA-256");var count=0L
        file.inputStream().buffered().use{input->stage.outputStream().use{out->
            val block=ByteArray(PAGE)
            while(true){
                signal.throwIfCanceled()
                var n=0
                while(n<block.size){val got=input.read(block,n,block.size-n);if(got<0)break;require(got>0);n+=got}
                if(n==0)break
                require(n.toLong()<=source.bytes-count)
                val exact=if(n==block.size)block else block.copyOf(n)
                out.write(exact);hash.update(exact)
                pages.add(JSONObject().put("kind",6).put("offset",count).put("length",n)
                    .put("expectedDigest",NexusDirectWrittenCreator.chunkHash(exact)).put("expectedSha256",NexusCreatorIntake.hash(exact)))
                count+=n
            };out.fd.sync()
        }}
        require(count==source.bytes&&p.hex(hash.digest())==source.sha)
        val observed=NexusVisualKnowledge.sample(stage,source.sha,signal,true,false,null,null,c,fullResolution=true)
        return Source(stage,"Exact project composition original "+(ordinal+1),source.sha,source.mime,count,observed,pages,"verified-project-composition-original")
    }

    private fun acquirePublic(c:Context,picture:NexusK07Wikidata.ImageSource,dir:File,ordinal:Int,maximum:Long,signal:CancellationSignal):Source{
        require(picture.size in 1..maximum&&picture.size<=NexusPhoneBudget.spendable(dir))
        val stage=File(dir,"public-"+ordinal+"-"+p.digest(picture.url).take(16)).canonicalFile;require(stage.parentFile==dir)
        val url=java.net.URL(picture.url)
        require(url.protocol=="https"&&url.host=="upload.wikimedia.org"&&url.path.startsWith("/wikipedia/commons/")&&url.userInfo==null)
        val connection=url.openConnection() as java.net.HttpURLConnection
        connection.instanceFollowRedirects=false;connection.connectTimeout=20000;connection.readTimeout=25000
        connection.setRequestProperty("User-Agent","AsterionNexus/1.0 (owner-selected Character evidence)")
        val full=MessageDigest.getInstance("SHA-256");val provider=MessageDigest.getInstance("SHA-1")
        val pages=ArrayList<JSONObject>();var count=0L
        signal.setOnCancelListener{connection.disconnect()}
        try{
            require(connection.responseCode==200&&connection.contentType?.substringBefore(';')==picture.mime)
            require(connection.contentLengthLong<0||connection.contentLengthLong==picture.size)
            connection.inputStream.use{input->stage.outputStream().use{out->
                val block=ByteArray(PAGE)
                while(count<picture.size){
                    signal.throwIfCanceled()
                    val limit=minOf(PAGE.toLong(),picture.size-count).toInt()
                    var n=0
                    while(n<limit){val got=input.read(block,n,limit-n);require(got>0);n+=got}
                    val exact=if(n==block.size)block else block.copyOf(n)
                    out.write(exact);full.update(exact);provider.update(exact)
                    pages.add(JSONObject().put("kind",6).put("offset",count).put("length",n)
                        .put("expectedDigest",NexusDirectWrittenCreator.chunkHash(exact)).put("expectedSha256",NexusCreatorIntake.hash(exact)))
                    count+=n
                }
                require(input.read()==-1);out.fd.sync()
            }}
        }finally{signal.setOnCancelListener(null);connection.disconnect()}
        require(NexusPublicCharacterEvidence.sameSha1(picture.sha1,provider.digest())){"Attributed Commons original checksum changed"}
        val sha=p.hex(full.digest())
        return Source(stage,picture.title,sha,picture.mime,count,
            NexusVisualKnowledge.sample(stage,sha,signal,true,false,null,null,c,fullResolution=true),pages,"wikimedia-commons-attributed-original",
            JSONObject().put("url",picture.url).put("title",picture.title).put("metadataSha256",picture.metadata.sha).put("publicSha1",picture.sha1)
                .also{proof->picture.depiction?.let{proof.put("depictsStatementSha256",it.sha).put("mediaEntity",picture.depictionEntity)}})
    }

    class InsufficientPublicCharacterEvidence(val sourceSet:String?=null):Exception("No two distinct current attributed Character originals were available")
    data class PublicRosterPlan(val binding:NexusPublicCharacterEvidence.Binding,val watch:String,val writer:String,val locale:String){
        fun proof()=JSONObject().put("schema","nexus.autonomous-public-roster-character/1")
            .put("series",binding.series).put("character",binding.character).put("work",binding.work)
            .put("providerCharacter",binding.external).put("sourceRecordDigest",binding.sourceRecordDigest)
            .put("taxonomyNamespace",binding.taxonomyNamespace).put("watch",watch).put("writer",writer)
            .put("independentlyAccepted",false).put("personalApproval",false)
    }
    fun run(c:Context,profile:String,title:String,brief:String,series:String?,identity:String?,
            originals:List<Uri>,character:NexusDirectCharacterLookup.Member?,selected:NexusPrivateReviewSource.Binding?,
            project:String,signal:CancellationSignal,libraryRoots:Map<Uri,String>?=null,originalDesign:JSONObject?=null,projectComposition:List<Pair<E04Original,String>>?=null,publicRoster:PublicRosterPlan?=null,publicRosterLocalProof:JSONObject?=null,previousPublicSourceSet:String?=null,originalArtist:JSONObject?=null,autonomousComposition:JSONObject?=null,attributedLibraryRoster:JSONObject?=null,pinnedRosterEvidence:NexusK07Wikidata.PinnedCharacter?=null,unknownObservation:JSONObject?=null,artistRecordingEvidence:JSONObject?=null,autonomousCharacterRoster:Boolean=false,derivedDesign:JSONObject?=null,recheck:()->Unit={}):JSONObject=NexusIntegratedExecutables.learningLease(c,"E09"){
        NexusPhoneBudget.exclusive(c,signal){
            require(profile in setOf("K01","K03","K04","K05")&&title.isNotBlank()&&(profile=="K01"||originals.isNotEmpty()||projectComposition!=null))
            // Automatic Gallery media must never issue a Knowledge file.
            // Independent project-authored identity/voice and exact public
            // roster construction have separate non-Gallery authority.
            require(unknownObservation==null&&!autonomousCharacterRoster&&attributedLibraryRoster==null&&
                publicRosterLocalProof==null&&artistRecordingEvidence==null&&
                (libraryRoots==null||originalDesign!=null||originalArtist!=null||derivedDesign!=null)){
                "Gallery observations may teach recognition and existing Knowledge, not create Knowledge"
            }
            if(autonomousCharacterRoster)require(profile=="K01"&&libraryRoots!=null&&character!=null&&selected!=null&&
                publicRoster==null&&unknownObservation==null&&originalDesign==null)
            publicRoster?.let{plan->
                require(profile=="K01"&&originalDesign==null&&projectComposition==null&&
                    title==plan.binding.name&&series==plan.binding.seriesName&&identity==plan.binding.character&&
                    character?.indexed?.let{NexusPublicCharacterEvidence.binding(it)}==plan.binding)
                // Canonical public roster construction obtains its own
                // independently attributed originals. Gallery evidence
                // cannot become an autonomous Character construction input.
                require(originals.isEmpty()&&libraryRoots==null&&publicRosterLocalProof==null&&
                    attributedLibraryRoster==null&&pinnedRosterEvidence==null)
            }
            require(attributedLibraryRoster==null&&pinnedRosterEvidence==null||publicRoster!=null&&attributedLibraryRoster!=null&&pinnedRosterEvidence!=null)
            projectComposition?.let{refs->require(profile=="K03"&&selected!=null&&originals.isEmpty()&&libraryRoots==null&&originalDesign==null&&
                refs.size==2&&refs.map{it.first.sha}.distinct().size==2&&refs.map{it.second}.distinct().size==2&&refs.all{p.sha.matches(it.second)})}
            autonomousComposition?.let{proof->
                NexusProjectCompositionReference.validate(proof)
                require(proof.getString("project")==project&&checkNotNull(projectComposition).associate{it.first.sha to it.second}==NexusProjectCompositionReference.roots(proof))
            }
            require(profile!="K01"||!series.isNullOrBlank()&&!identity.isNullOrBlank())
            if(libraryRoots!=null)require(profile in setOf("K01","K05")&&libraryRoots.keys==originals.toSet()&&libraryRoots.values.all(p.sha::matches))
            artistRecordingEvidence?.let{proof->
                require(profile=="K05"&&originalArtist==null&&libraryRoots!=null&&identity!=null&&p.sha.matches(identity)&&
                    proof.getString("schema")=="nexus.attributed-recording-fit-roster/1"&&proof.getString("artistIdentity")==identity&&
                    !proof.getBoolean("independentlyAccepted"))
                val rows=proof.getJSONArray("recordings").let{a->(0 until a.length()).map(a::getJSONObject)}
                require(rows.size>=3&&rows.size==libraryRoots.size&&rows.map{it.getString("sourceSha256")}.toSet()==libraryRoots.values.toSet()&&
                    rows.map{it.getString("recording")}.distinct().size==rows.size&&rows.map{it.getString("work")}.distinct().size==rows.size&&
                    rows.all{row->row.getString("identity")==identity&&row.getString("recording").isNotBlank()&&
                        row.getString("publisherScope").isNotBlank()&&p.sha.matches(row.getString("attributionProof"))&&
                        row.getString("work")==p.digest(JSONObject().put("identity",identity).put("recording",row.getString("recording")))})
            }
            originalArtist?.let{proof->
                NexusOriginalArtistVoice.validateProof(proof)
                val definition=proof.getJSONObject("definition")
                require(profile=="K05"&&series==null&&character==null&&originalDesign==null&&
                    projectComposition==null&&publicRoster==null&&originals.size==3&&libraryRoots?.size==3&&
                    definition.getString("project")==project&&definition.getString("name")==title&&
                    definition.getString("identity")==identity)
                val expected=proof.getJSONArray("sources").let{a->(0 until a.length()).map{a.getJSONObject(it).getJSONObject("source").getString("sha")}.toSet()}
                require(libraryRoots?.values?.toSet()==expected)
            }
            unknownObservation?.let{proof->
                require(profile=="K01"&&character==null&&selected==null&&originalDesign==null&&
                    publicRoster==null&&originalArtist==null&&projectComposition==null&&
                    title==NexusUnknownCharacterKnowledge.title(proof)&&series==NexusUnknownCharacterKnowledge.series()&&
                    identity==NexusUnknownCharacterKnowledge.identity(proof)&&libraryRoots?.values?.toSet()==NexusUnknownCharacterKnowledge.roots(proof)&&
                    originals.size==libraryRoots?.size&&originals.size>=3)
            }
            originalDesign?.let{proof->
                require(profile=="K01"&&character==null&&selected==null&&originals.size==1&&libraryRoots?.size==1)
                require(proof.getString("schema")=="nexus.original-character-design/1"&&proof.getString("project")==project&&
                    proof.getString("identity")==title&&identity==NexusOriginalCharacterDesign.localIdentity(proof)&&
                    series==NexusOriginalCharacterDesign.localSeries(project)&&libraryRoots?.get(originals.single())==proof.getString("outputSha")&&
                    !proof.getBoolean("ownerAccepted")&&!proof.getBoolean("independentIdentityAccepted"))
            }
            derivedDesign?.let{proof->
                require(profile=="K01"&&character==null&&selected==null&&originalDesign==null&&originalArtist==null&&
                    publicRoster==null&&projectComposition==null&&originals.size==1&&libraryRoots?.size==1)
                require(proof.getString("schema")==NexusMethodologyDerivative.SCHEMA&&proof.getString("project")==project&&
                    proof.getString("identity")==title&&identity==NexusMethodologyDerivative.localIdentity(proof)&&
                    series==proof.getString("series")&&libraryRoots?.get(originals.single())==proof.getString("outputSha"))
                NexusMethodologyDerivative.verifyParent(c,proof,signal)
            }
            recheck()
            val pin=NexusApprovedCreateEdition.open(c,"E09",selected,signal)
            val admission=NexusIntegratedExecutables.retained(c,pin).admission
            // Original resource pages are durable file bytes, not a single
            // numerical JSON result. Keep both staging and signed candidate
            // within the existing owner storage/read grants and physical disk.
            val maximum=minOf(admission.resources.getLong("read_bytes"),admission.maximumStoreBytes,
                NexusPhoneBudget.spendable(c.noBackupFilesDir)/2,NexusPhoneBudget.spendable(c.cacheDir))
            NexusPortableStage.open(c.cacheDir.canonicalFile,signal::throwIfCanceled).use{lease->
                var remaining=maximum
                val publicEvidence=ArrayList<NexusK07Wikidata.Source>()
                var rosterProof:JSONObject?=null
                val refs=originals.distinct().mapIndexed{index,uri->
                    acquire(c,uri,lease.directory,index,profile,remaining,signal,libraryRoots!=null,originalDesign!=null||originalArtist!=null||derivedDesign!=null,publicRoster!=null).also{
                        remaining-=it.bytes
                        require(libraryRoots==null||it.sha==libraryRoots[uri]){"Recognized original changed"}
                    }.let{if(originalArtist!=null)it.copy(provenance="verified-authored-original-project-voice") else if(originalDesign!=null)it.copy(provenance="verified-authored-original-project-design") else if(derivedDesign!=null)it.copy(provenance="verified-authored-methodology-derivative-design") else if(libraryRoots==null)it else it.copy(provenance="verified-library-original")}
                }.toMutableList()
                projectComposition?.forEachIndexed{i,pair->
                    recheck();refs.add(acquireComposition(c,pair.first,lease.directory,i,remaining,signal).also{remaining-=it.bytes})
                }
                if(profile=="K01"&&originalDesign==null&&unknownObservation==null&&derivedDesign==null){
                    require(character!=null&&character.name==title&&character.series==series&&character.reference==identity)
                    character.indexed?.let{row->
                        val raw=p.utf8(p.canonical(row))
                        publicEvidence.add(NexusK07Wikidata.Source(row,NexusCreatorIntake.hash(raw),raw))
                    }
                    val locale=publicRoster?.locale?:java.util.Locale.getDefault().language
                    if(publicRoster!=null){
                        recheck()
                        // The current exact roster task identifies the missing
                        // visual evidence. Do not fetch a speculative reference
                        // collection, search by a guessed name or enlarge the
                        // existing source grant.
                        val observed=pinnedRosterEvidence?:NexusK07Wikidata.pinnedCharacter(c,publicRoster.binding.work,publicRoster.binding.external,locale,signal)
                            ?:throw InsufficientPublicCharacterEvidence()
                        require(observed.work.id==publicRoster.binding.work&&observed.member.id==publicRoster.binding.external)
                        publicEvidence.addAll(observed.sources)
                        if(attributedLibraryRoster!=null){
                            require(NexusK07Wikidata.fictionalCharacter(observed)&&refs.size==2&&
                                refs.map{it.sha}.distinct().size==2&&
                                NexusPublicCharacterEvidence.distinct(refs[0].observation.getString("rgba"),refs[1].observation.getString("rgba"))&&
                                NexusPublicCharacterEvidence.attributedLibraryPair(attributedLibraryRoster))
                            val signatures=refs.associate{ref->ref.sha to NexusDepictionIndependence.signature(ref.observation.getString("detailRgba"))}
                            require(NexusDepictionIndependence.separated(signatures.getValue(refs[0].sha),signatures.getValue(refs[1].sha))){
                                "Shared, cropped, mirrored or visually unresolved source depictions cannot establish independent Character references"}
                            rosterProof=p.copy(attributedLibraryRoster).put("membership",p.copy(observed.member.source))
                            val proofs=rosterProof!!.getJSONArray("sources")
                            for(i in 0 until proofs.length()){val q=proofs.getJSONObject(i);q.put("depictionSignature",signatures.getValue(q.getString("sha256")))}
                            recheck()
                        }else{
                        val pictures=NexusK07Wikidata.characterImages(c,observed.member,observed.sources.last(),signal,
                            forceDepictions=previousPublicSourceSet!=null)
                            .distinctBy{it.sha1}.filterNot{picture->refs.any{ref->ref.localSha1?.let{NexusPublicCharacterEvidence.sameSha1(picture.sha1,it)}==true}}
                        val sourceSet=p.digest(JSONObject().put("character",observed.member.id)
                            .put("ownedSources",JSONArray(refs.map{it.sha}))
                            .put("sources",JSONArray(pictures.map{picture->picture.sha1+":"+picture.size}.sorted())))
                        if(pictures.size<2-refs.size||sourceSet==previousPublicSourceSet)throw InsufficientPublicCharacterEvidence(sourceSet)
                        var capacityLimited=false
                        for(picture in pictures){
                            recheck()
                            if(picture.size>remaining){capacityLimited=true;continue}
                            val source=acquirePublic(c,picture,lease.directory,refs.size,remaining,signal)
                            if(refs.any{it.sha==source.sha||!NexusPublicCharacterEvidence.distinct(it.observation.getString("rgba"),source.observation.getString("rgba"))}){
                                source.file.delete();continue
                            }
                            refs.add(source);remaining-=source.bytes;publicEvidence.add(picture.metadata)
                            picture.depiction?.let{publicEvidence.add(it)}
                            if(refs.size==2)break
                        }
                        if(refs.size!=2){
                            if(capacityLimited)error("Current reference source set exceeds acquired storage allowance")
                            throw InsufficientPublicCharacterEvidence(sourceSet)
                        }
                        recheck()
                        rosterProof=publicRoster.proof().put("membership",p.copy(observed.member.source))
                            .put("sources",JSONArray(refs.map{ref->
                                (ref.publicProof?.let{p.copy(it).put("kind","attributed-public-original")}
                                    ?:p.copy(checkNotNull(publicRosterLocalProof)).put("kind","verified-library-original"))
                                    .put("sha256",ref.sha)
                            }))
                        }
                    }
                    val public=if(libraryRoots!=null||publicRoster!=null)null else character.publicMember?:try{
                        val work=NexusK07Wikidata.work(c,setOf(character.series),locale,null,signal)
                        NexusK07Wikidata.findCharacter(c,work,character.name,locale,signal).singleOrNull()
                    }catch(stop:android.os.OperationCanceledException){throw stop}
                    catch(_:Exception){signal.throwIfCanceled();null}
                    if(public!=null)try{
                        val claims=NexusK07Wikidata.characterSources(c,public,locale,signal)
                        publicEvidence.addAll(claims)
                        for(picture in NexusK07Wikidata.characterImages(c,public,claims.last(),signal)){
                            if(originals.isNotEmpty())continue // explicit owner references remain the intended visual set
                            try{
                                refs.add(acquirePublic(c,picture,lease.directory,refs.size,remaining,signal).also{remaining-=it.bytes})
                                publicEvidence.add(picture.metadata)
                                picture.depiction?.let{publicEvidence.add(it)}
                            }catch(stop:android.os.OperationCanceledException){throw stop}
                            catch(_:Exception){signal.throwIfCanceled()}
                        }
                    }catch(stop:android.os.OperationCanceledException){throw stop}
                    catch(failure:Exception){signal.throwIfCanceled();if(refs.isEmpty())throw failure}
                    require(refs.isNotEmpty()){"No attributed public image was found. Add an exact Character reference from the Library or device."}
                }
                val uniqueRefs=refs.distinctBy{it.sha}
                if(libraryRoots!=null){require(uniqueRefs.size>=if(originalDesign!=null||derivedDesign!=null)1 else if(profile=="K05"||unknownObservation!=null)3 else 2);recheck()}
                val sourceText=buildString{append(title);series?.let{append("\nSeries: ").append(it)};if(brief.isNotBlank())append("\n").append(brief)}
                val journal=NexusDirectCreationJournal.open(c,pin,profile,project,JSONObject()
                    .put("title",title).put("briefSha256",p.digest(sourceText)).put("identity",identity?:JSONObject.NULL)
                    .put("references",JSONArray(uniqueRefs.map{it.sha})).put("publicEvidence",JSONArray(publicEvidence.map{it.sha}.distinct())).apply{originalDesign?.let{put("authoredProjectDefinition",p.digest(it))};derivedDesign?.let{put("authoredMethodologyDerivative",p.digest(it))}
                        rosterProof?.let{put("autonomousPublicRoster",p.digest(it))}
                        unknownObservation?.let{put("autonomousUnknownCharacter",p.digest(it))}
                        originalArtist?.let{put("authoredOriginalArtist",p.digest(it))}
                        artistRecordingEvidence?.let{put("attributedRecordingRoster",p.digest(it))}
                        autonomousComposition?.let{put("authoredProjectComposition",p.digest(it))}
                        projectComposition?.let{pairs->put("compositionWorkGroups",JSONArray(pairs.map{pair->JSONObject().put("sha",pair.first.sha).put("work",pair.second)}))}},signal)
                journal.completed(c,pin,profile,project,signal)?.let{return@use it}
                val target=journal.namespace
                val seed=journal.seed
                val written=mutableListOf(NexusDirectWrittenCreator.chunkRow(p.utf8(sourceText)))
                val evidence=JSONArray()
                fun row(sha:String,bytes:Long,mime:String,kind:String,observed:JSONObject):JSONObject{
                    val receipt=JSONObject().put("schema","nexus.local-reference-construction/1").put("sourceSha256",sha)
                        .put("producer",pin.namespace).put("revision",pin.revision).put("target",target).put("purpose",profile)
                    return JSONObject().put("root",sha).put("sha256",sha).put("bytes",bytes).put("mime",mime)
                        .put("rightsReceipt",p.hex(NexusExecutableKeys.sign(p.utf8(p.canonical(receipt)))))
                        .put("groups",JSONArray().put(sha)).put("provenance",JSONObject().put("kind",kind).put("receipt",receipt))
                        .put("native",observed.put("claimsCanonicalTruth",false))
                }
                val author=p.utf8(sourceText)
                evidence.put(row(NexusCreatorIntake.hash(author),author.size.toLong(),"text/plain",if(originalArtist!=null)"authored-original-project-voice-definition" else if(originalDesign!=null)"authored-original-project-definition" else if(derivedDesign!=null)"authored-methodology-derivative-definition" else if(unknownObservation!=null)"unresolved-library-subject-hypothesis" else if(autonomousComposition!=null)"authored-original-project-composition-brief" else if(rosterProof!=null)"autonomous-signed-public-roster-goal" else if(libraryRoots==null)"owner-authored-reference-brief" else if(profile=="K05")"verified-library-performer-attribution" else "library-identity-observation",
                    JSONObject().put("modality","text").put("observations",JSONArray().put(JSONObject().put("selection",JSONObject().put("text",sourceText))))))
                for(ref in uniqueRefs){
                    val original=row(ref.sha,ref.bytes,ref.mime,ref.provenance,
                    JSONObject().put("epistemic","inferred-from-observed-source").put("perception",JSONObject()
                        .put("modality",if(profile=="K05")"audio" else "image").put("mode","verified-original-byte-projection"))
                        .put("referenceCustody",JSONObject().put("schema","asterion.creator-reference-custody/1")
                            .put("title",ref.name).put("sha256",ref.sha).put("mime",ref.mime).put("size",ref.bytes)
                            .put("chunks",JSONArray(ref.pages.map{page->JSONObject().put("chunk",page.getString("expectedDigest"))
                                .put("kind",6).put("bytes",page.getLong("length"))})))
                        .put("observations",JSONArray().put(ref.observation)))
                    ref.publicProof?.let{original.getJSONObject("provenance").put("publicSource",it)}
                    projectComposition?.single{it.first.sha==ref.sha}?.let{pair->
                        original.getJSONArray("groups").put(pair.second)
                        original.getJSONObject("provenance").put("sourceWork",pair.second)
                        autonomousComposition?.let{original.getJSONObject("provenance").put("authoredProjectComposition",p.digest(it))}
                    }
                    artistRecordingEvidence?.let{proof->
                        val recordings=proof.getJSONArray("recordings")
                        val record=(0 until recordings.length()).map(recordings::getJSONObject)
                            .single{it.getString("sourceSha256")==ref.sha}
                        original.getJSONArray("groups").put(record.getString("work"))
                        original.getJSONObject("native").put("attributedRecording",record)
                        original.getJSONObject("provenance").put("attributedRecordingProof",record.getString("attributionProof"))
                    }
                    originalArtist?.let{proof->
                        val sources=proof.getJSONArray("sources")
                        val source=(0 until sources.length()).map(sources::getJSONObject).single{it.getJSONObject("source").getString("sha")==ref.sha}
                        original.getJSONArray("groups").put(source.getString("work"))
                        original.getJSONObject("provenance").put("sourceWork",source.getString("work"))
                            .put("authoredOriginalVoice",p.digest(source))
                    }
                    evidence.put(original)
                }
                for(source in publicEvidence.distinctBy{it.sha}){
                    val raw=checkNotNull(source.raw);require(NexusCreatorIntake.hash(raw)==source.sha)
                    require(raw.size.toLong()<=remaining);remaining-=raw.size
                    written.add(NexusDirectWrittenCreator.chunkRow(raw))
                    evidence.put(row(source.sha,raw.size.toLong(),"application/json",if(source.json.has("taxonomyRevision"))"signed-local-index-observation" else "wikidata-structured-public-evidence",
                        JSONObject().put("epistemic","attributed-public-source").put("observations",JSONArray().put(source.json))))
                }
                rosterProof?.let{proof->
                    val raw=p.utf8(p.canonical(proof));require(raw.size.toLong()<=remaining);remaining-=raw.size
                    written.add(NexusDirectWrittenCreator.chunkRow(raw))
                    evidence.put(row(NexusCreatorIntake.hash(raw),raw.size.toLong(),"application/json","autonomous-public-roster-construction",
                        JSONObject().put("epistemic","externally-attributed-working-reference-not-independent-identity")
                            .put("observations",JSONArray().put(proof))))
                }
                unknownObservation?.let{proof->
                    val raw=p.utf8(p.canonical(proof));require(raw.size.toLong()<=remaining);remaining-=raw.size
                    written.add(NexusDirectWrittenCreator.chunkRow(raw))
                    evidence.put(row(NexusCreatorIntake.hash(raw),raw.size.toLong(),"application/json","unresolved-library-cohort-construction",
                        JSONObject().put("epistemic","conditional-visual-cohort-not-identity")
                            .put("observations",JSONArray().put(proof))))
                }
                originalDesign?.let{proof->
                    val raw=p.utf8(p.canonical(proof));require(raw.size.toLong()<=remaining);remaining-=raw.size
                    written.add(NexusDirectWrittenCreator.chunkRow(raw))
                    evidence.put(row(NexusCreatorIntake.hash(raw),raw.size.toLong(),"application/json","authored-original-project-identity-and-design",
                        JSONObject().put("epistemic","authored-original-definition-not-independent-identity")
                            .put("observations",JSONArray().put(proof))))
                }
                derivedDesign?.let{proof->
                    val raw=p.utf8(p.canonical(proof));require(raw.size.toLong()<=remaining);remaining-=raw.size
                    written.add(NexusDirectWrittenCreator.chunkRow(raw))
                    evidence.put(row(NexusCreatorIntake.hash(raw),raw.size.toLong(),"application/json","authored-methodology-derivative-lineage",
                        JSONObject().put("epistemic","authored-derivative-of-exact-signed-parent-not-independent-identity")
                            .put("observations",JSONArray().put(proof))))
                }
                originalArtist?.let{proof->
                    val raw=p.utf8(p.canonical(proof));require(raw.size.toLong()<=remaining);remaining-=raw.size
                    written.add(NexusDirectWrittenCreator.chunkRow(raw))
                    evidence.put(row(NexusCreatorIntake.hash(raw),raw.size.toLong(),"application/json","authored-original-project-voice-definition",
                        JSONObject().put("epistemic","authored-original-definition-not-independent-performer-identity")
                            .put("observations",JSONArray().put(proof))))
                }
                val goals=JSONObject().put("referenceConstruction",true).put("referenceRoots",JSONArray(uniqueRefs.map{it.sha}))
                    .put("artistVoiceRequired",profile=="K05")
                if(profile=="K05"&&journal.artistOrdinaryExpression)goals.put("artistOrdinaryExpressionPolicy","asterion.k05-ordinary-energy-relation/1")
                if(profile=="K04"&&journal.stylePairwiseRelations)goals.put("stylePairwiseRelationPolicy","asterion.creator-style-paired-role-appearance/1")
                if(profile=="K03"&&journal.themeSpatialIntervals)goals.put("themeSpatialIntervalPolicy","asterion.theme-source-spatial-interval/1")
                if(profile=="K03")goals.put("textualTheme",true).put("authoredConceptSha256",NexusCreatorIntake.hash(author))
                    .put("optionalArtworkObservation",NexusDirectWrittenCreator.themeArtworkObservation())
                else goals.put("selectedIdentity",identity?:title)
                artistRecordingEvidence?.let{goals.put("artistRecordingRoster",it).put("referenceSelectionOrigin","autonomous-verified-recording-attribution")}
                if(series!=null)goals.put("series",series)
                if(profile=="K01"){
                    if(rosterProof!=null)goals.put("referenceSelectionOrigin","autonomous-signed-public-roster")
                    else if(originalDesign!=null)goals.put("referenceSelectionOrigin","autonomous-original-project")
                    else if(derivedDesign!=null)goals.put("referenceSelectionOrigin","authored-methodology-derivative").put("derivedCharacterEvidence",p.copy(derivedDesign))
                    else if(unknownObservation!=null)goals.put("referenceSelectionOrigin","autonomous-unresolved-library-cohort")
                    else if(libraryRoots!=null)goals.put("referenceSelectionOrigin","autonomous-library-observation")
                }
                val objective=JSONObject().put("namespace",target).put("identity",if(profile=="K01")checkNotNull(identity) else title)
                    .put("profile_contract",NexusDirectWrittenCreator.contract(profile)).put("goals",goals)
                    .put("export_policy",JSONObject().put("scope","private").put("publication",false)).put("constraints",JSONObject())
                val inputs=JSONObject().put("evidence",evidence).put("objective",objective).put("seed",seed).put("revision",pin.revision)
                    .put("deterministic",true).put("mediaAssets",JSONObject()).put("acquiredAssets",JSONObject()).put("acquiredGraphs",JSONObject())
                    .put("fittedKnowledge",JSONObject()).put("reconstruction",JSONObject()).put("retainedVocalKnowledge",JSONObject())
                fun validate(raw:String):JsonObject{
                    val output=Json.parseToJsonElement(raw).jsonObject.getValue("result").jsonObject
                    val actual=JSONObject(output.toString())
                    NexusTextSpecialistRouting.creatorReceipt(journal.retainedTextSpecialistRoute(),actual)
                    require(actual.getString("state")=="unaccepted-native-closure"&&actual.getString("derivative")==profile&&
                        actual.getString("sourceRevision")==pin.revision&&!actual.getBoolean("canonicalWrite"))
                    return output.getValue("nativeCandidate").jsonObject.also{
                        require(it.getValue("namespace").jsonPrimitive.content==target)
                    }
                }
                val raw=journal.result(signal,{NexusVisualKnowledge.read(c,pin,signal){reader->
                    val specialistRoute=journal.textSpecialistRoute(pin){NexusTextSpecialistRouting.plan(reader,pin)}
                    specialistRoute?.let{inputs.put("textSpecialistRoute",it)}
                    val acquiredPerception=NexusDirectCreatorPerception.open(c,pin,signal,reader,specialistRoute,trackCharacterWork=autonomousCharacterRoster)
                    require(rosterProof==null&&unknownObservation==null||acquiredPerception!=null){"Current acquired Creator does not interpret Character originals"}
                    acquiredPerception?.let{perception->
                        // Reference observations take priority over the brief in a reference construction.
                        val themeObservations=if(profile=="K03")perception.themeEvidence(NexusCreatorIntake.hash(author),sourceText,uniqueRefs)else null
                        val characterObservations=if(profile=="K01")perception.characterImages(uniqueRefs)else null
                        if(autonomousCharacterRoster&&characterObservations!=null){
                            // Source custody alone is not evidence that every
                            // selected view had an actual acquired observation.
                            // Learn actual per-edition expense for a smaller
                            // real grant on the next durable metadata scan.
                            val actual=characterObservations.count{observed->
                                val windows=observed.getJSONArray("windows")
                                (0 until windows.length()).any{i->val row=windows.getJSONObject(i)
                                    row.getJSONObject("scope").isNull("parentRegionId")&&row.optLong("actualObservationWork")>0}
                            }
                            val work=NexusDirectCreatorPerception.wholeCharacterWork(c,pin)
                            if(work>0&&actual<uniqueRefs.size&&uniqueRefs.size.toLong()>admission.resources.getLong("work")/3/work)
                                error("Actual E09 original whole-view work grant requires a renewed reference selection")
                        }
                        val artistObservations=if(profile=="K05")perception.artistAudio(uniqueRefs)else null
                        for((i,ref) in uniqueRefs.withIndex()){
                            signal.throwIfCanceled()
                            val acquired=themeObservations?.second?.get(i)?:characterObservations?.get(i)?:artistObservations?.get(i)?:perception.image(ref)
                            if(rosterProof!=null||unknownObservation!=null)require(NexusPublicCharacterEvidence.wholeObservation(acquired,ref.sha,pin.revision,
                                ref.observation.getInt("width"),ref.observation.getInt("height"))){"Attributed Character requires actual complete original interpretation"}
                            evidence.getJSONObject(i+1).getJSONObject("native").put("learnedInterpretation",acquired)
                        }
                        evidence.getJSONObject(0).getJSONObject("native").put("learnedInterpretation",
                            themeObservations?.first?:perception.text(NexusCreatorIntake.hash(author),sourceText))
                    }
                    reader.request(JSONObject().put("method","nativeInvoke")
                    .put("operation","construct/file/$profile/main").put("revision",pin.revision).put("seed",seed).put("inputs",inputs).toString())
                }},{validate(it)})
                val native=validate(raw)
                recheck()
                val sources=Sources(title,profile,series,identity,uniqueRefs,written,libraryRoots!=null&&originalDesign==null&&publicRoster==null&&originalArtist==null&&unknownObservation==null&&derivedDesign==null,originalDesign,recheck,rosterProof,originalArtist,unknownObservation,derivedDesign)
                val assembled=NexusDirectWrittenCreator.assembleEvidence(native,profile,written,sources.roots)
                NexusKnowledgeFiles.materialize(c,pin,assembled,raw,signal,
                    delivery=NexusIntegratedResults.Delivery(pin,project),referenceSources=sources).also(journal::finish)
            }
        }
    }
}
