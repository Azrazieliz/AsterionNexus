package com.asterion.nexus

import com.ailm.android.runtime.NexusAutomationPolicy
import com.ailm.android.runtime.NexusAutomationPolicy.Feature

import android.content.Context
import android.util.AtomicFile
import com.openlocal.office.core.FgPermanentStorage
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusDownloadV11Contract.Output
import com.asterion.nexus.NexusDownloadV11Contract.Receipt

/** Same stable source/work edition, exact old verified object, independently
 * read new rendition and genuinely additive playable content. Distinct or
 * uncertain cuts/encodes remain independently owned. */
internal object NexusDownloadV11MediaReplacement {
    private val videoModules=setOf("Artworks","Cosplays","Porn","Hentai")
    private val eligibleModules=videoModules+"Audio"
    private val flacMime=setOf("audio/flac","audio/x-flac")
    private val waveMime=setOf("audio/wav","audio/x-wav","audio/wave","audio/vnd.wave")
    private val m4aMime=setOf("audio/mp4","audio/x-m4a","audio/m4a")
    private val staticRasterMime=setOf("image/jpeg","image/png","image/webp")
    private fun rasterMime(path:String)=when(path.substringAfterLast('.',"").lowercase()){
        "jpg","jpeg"->"image/jpeg";"png"->"image/png";"apng"->"image/apng";"webp"->"image/webp";"gif"->"image/gif";else->""
    }
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Media edition paused")}
    private fun digest(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun root(c:Context,module:String)=File(c.noBackupFilesDir,"nexus-media-edition/"+digest(module)).canonicalFile.also{require(it.isDirectory||it.mkdirs()||it.isDirectory)}
    private fun journal(c:Context,module:String,key:String)=AtomicFile(File(root(c,module),key+".json")).also{require(key.matches(Regex("[0-9a-f]{64}")))}
    private fun read(c:Context,module:String,key:String):JSONObject?{val a=journal(c,module,key);if(a.baseFile.exists()||File(a.baseFile.path+".bak").exists())return JSONObject(a.openRead().bufferedReader().use{it.readText()})
        val done=File(root(c,module),key+".settled");return if(done.isFile)JSONObject(done.readText())else null}
    private fun save(c:Context,module:String,key:String,j:JSONObject){val a=journal(c,module,key);val out=a.startWrite();try{out.write(j.toString().toByteArray());a.finishWrite(out)}catch(t:Throwable){a.failWrite(out);throw t}}
    private fun receipt(r:Receipt)=JSONObject().put("account",r.account).put("path",r.path).put("id",r.remoteId).put("bytes",r.bytes).put("sha256",r.sha256).put("md5",r.checksum)
    private fun receipt(r:JSONObject)=Receipt(r.getString("account"),r.getString("path"),r.getLong("id"),r.getLong("bytes"),r.getString("sha256"),r.getString("md5"))
    private const val CUT_METHOD="independent-publisher-exact-complete-cut-edition-priority/1"
    private const val CUT_PREFERENCE="independent-publisher-complete-decoded-cut-preference/1"
    private data class CutWitness(val key:String,val edition:NexusVideoEditionPolicy.Edition,val mask:List<NexusVideoEditionPolicy.Mask>)
    private fun cutWitness(w:Work):CutWitness? { return runCatching{
        if(!w.completeInventory||w.kind!="original"||w.members.size!=1||!w.members.single().mime.startsWith("video/"))return null
        val data=JSONObject(w.metadata);val selected=data.getJSONObject("publisherVideoCut")
        val media=data.getJSONObject("publisherMediaEdition")
        if(selected.optString("schema")!="nexus.publisher-video-cut/1"||media.optString("schema")!="nexus.publisher-media-edition/1"||
            selected.optString("sourceId")!=w.sourceId||media.optString("sourceId")!=w.sourceId||
            selected.optString("landingUrl")!=media.optString("landingUrl")||w.identity!=w.sourceId+":"+selected.optString("landingUrl")||
            selected.optString("publisherIdentity")!=media.optString("publisherIdentity")||selected.optString("version")!=w.edition||
            media.optString("version")!=w.edition||selected.optString("member")!=w.members.single().id)return null
        val qualifier=selected.optString("cut").takeIf{!selected.isNull("cut")&&it.isNotBlank()}
        val key=NexusVideoEditionPolicy.comparisonIdentity(selected.optString("publisherIdentity"),qualifier)?:return null
        val edition=NexusVideoEditionPolicy.Edition.valueOf(selected.getString("censorship"))
        if(edition==NexusVideoEditionPolicy.Edition.UNKNOWN)return null
        val masks=selected.optJSONArray("mask")?.let{rows->(0 until rows.length()).map{i->
            val row=rows.getJSONArray(i);require(row.length()==4)
            NexusVideoEditionPolicy.Mask(row.getInt(0),row.getInt(1),row.getInt(2),row.getInt(3))
        }}.orEmpty()
        if(masks.isNotEmpty()&&(edition!=NexusVideoEditionPolicy.Edition.CENSORED||qualifier==null))return null
        CutWitness(key,edition,masks)
    }.getOrNull() }
    private fun sameCut(store:NexusDownloadV11Store,prior:Work,next:Work):Pair<CutWitness,CutWitness>?{
        if(!store.comparablePublisherMedia(prior,next))return null
        val a=cutWitness(prior)?:return null;val b=cutWitness(next)?:return null
        return (a to b).takeIf{a.key==b.key}
    }
    private fun maskFor(a:CutWitness,b:CutWitness):List<NexusVideoEditionPolicy.Mask> =
        if(a.edition==b.edition)emptyList()else if(a.edition==NexusVideoEditionPolicy.Edition.CENSORED)a.mask else b.mask
    fun prepare(c:Context,store:NexusDownloadV11Store,w:Work,raw:Output,sha:String,dir:File,stop:()->Boolean):Output{
        // Network/source metadata can describe the release, never assert a
        // private retirement journal or award itself verified ownership.
        val clean=JSONObject(raw.metadata);for(key in listOf("mediaEditionCandidate","mediaSingleWork","mediaSource","mediaWork","mediaIdentity","mediaEdition","mediaEarlierSha","mediaEarlierWork","mediaEarlierMember","mediaReplacementJournal","mediaPredecessorWork","mediaEditionHold","mediaCutPreference"))clean.remove(key)
        val output=raw.copy(metadata=clean.toString())
        // A work can contain many independent illustrations, audio tracks
        // or clips. An independently published output may replace only
        // the exact member it represents, never the whole work or its
        // other parts. Bundled/mixed outputs are not proof of equivalence.
        val member=output.memberIds.singleOrNull()?.let{id->w.members.singleOrNull{it.id==id}}?:return output
        val ugoira=w.module=="Artworks"&&w.kind=="animation"&&w.members.size==1&&member.method=="pixiv-ugoira"&&
            member.mime=="application/zip"&&output.mime=="application/zip"&&member.name.endsWith(".ugoira.zip",true)&&
            output.name.endsWith(".ugoira.zip",true)
        val gif=w.module in videoModules&&member.mime=="image/gif"&&output.mime=="image/gif"
        val apng=w.module in videoModules&&member.mime in setOf("image/png","image/apng")&&output.mime in setOf("image/png","image/apng")
        val raster=ugoira||gif||apng||w.module in setOf("Artworks","Cosplays")&&member.mime in staticRasterMime&&output.mime in staticRasterMime
        val video=w.module in videoModules&&member.mime.startsWith("video/")&&output.mime=="video/mp4"
        val audio=w.module=="Audio"&&member.mime in (flacMime+waveMime)&&output.mime in flacMime
        val packetAudio=w.module=="Audio"&&member.mime in m4aMime&&output.mime in m4aMime
        if(w.module !in eligibleModules||w.module!=output.module||!w.completeInventory||
            (!video&&!raster&&!audio&&!packetAudio)||w.kind.lowercase() in setOf("preview","trailer","sample","thumbnail","excerpt","clip","unknown","descriptor-pending"))return output
        require(sha.matches(Regex("[0-9a-f]{64}"))&&output.file.length()>0)
        val meta=JSONObject(output.metadata).put("mediaEditionCandidate",true).put("mediaSingleWork",w.members.size==1)
            .put("mediaSource",w.sourceId).put("mediaWork",w.id).put("mediaIdentity",w.identity).put("mediaEdition",w.edition)
        val prior=store.mediaPredecessors(w,member.id).filter{it.receipt.sha256!=sha}.filter{candidate->
            if(video){
                val previous=JSONObject(candidate.metadata).optString("mediaPredecessorWork",w.id)
                val a=if(previous!=w.id)store.work(previous)?.let(::cutWitness)else null
                val b=cutWitness(w)
                a==null||b==null||a.key==b.key
            }else {
                val previous=JSONObject(candidate.metadata).optString("mediaPredecessorWork",w.id)
                if(previous==w.id)candidate.memberIds==listOf(member.id)
                else !ugoira&&store.work(previous)?.let{priorWork->
                    store.comparablePublisherNonvideo(priorWork,w)&&candidate.memberIds==listOf(priorWork.members.single().id)
                }==true
            }
        }
        if(prior.isEmpty())return output.copy(metadata=meta.toString())
        val extension=when{raster->when(output.mime){"image/webp"->"webp";"image/jpeg"->"jpg";"image/gif"->"gif";"image/apng"->"apng";"application/zip"->"ugoira.zip";else->"png"};audio->"flac";packetAudio->"m4a";else->"mp4"}
        val stem=if(ugoira)output.name.dropLast(".ugoira.zip".length)else output.name.substringBeforeLast('.')
        val name=stem+" ["+sha.take(16)+"]."+extension
        val prepared=output.copy(name=name,relativePath=output.relativePath.substringBeforeLast('/',"").let{if(it.isEmpty())name else "$it/$name"},metadata=meta.toString())
        if(prior.size!=1)return prepared.copy(metadata=meta.put("mediaEditionHold","Multiple possible predecessors").toString())
        val old=prior.single();val pm=JSONObject(old.metadata)
        val oldWork=pm.optString("mediaPredecessorWork",w.id);val oldMember=old.memberIds.singleOrNull()?:return prepared
        if(oldWork==w.id){
            if(oldMember!=member.id)return prepared
            if(pm.optString("mediaWork",w.id)!=w.id||pm.optString("mediaIdentity",w.identity)!=w.identity||pm.optString("mediaEdition",w.edition)!=w.edition||pm.optString("mediaSource",w.sourceId)!=w.sourceId)return prepared
        }else{
            val priorWork=store.work(oldWork)?:return prepared
            if(!(if(video)store.comparablePublisherMedia(priorWork,w) else store.comparablePublisherNonvideo(priorWork,w))||priorWork.members.single().id!=oldMember)return prepared
        }
        val wavePrior=audio&&old.receipt.path.endsWith(".wav",true)
        val priorMime=if(ugoira&&old.receipt.path.endsWith(".ugoira.zip",true))"application/zip"else rasterMime(old.receipt.path)
        val pngWebp=raster&&priorMime=="image/png"&&output.mime=="image/webp"
        val pngPng=raster&&priorMime=="image/png"&&output.mime=="image/png"
        val decodedRaster=raster&&NexusDecodedRasterEditionEvidence.supported(priorMime,output.mime)
        val decodedSpatial=raster&&!ugoira&&!gif&&NexusDecodedRasterEditionEvidence.spatialSupported(priorMime,output.mime)
        val gifPair=gif&&priorMime=="image/gif"
        val ugoiraPair=ugoira&&priorMime=="application/zip"
        val apngPair=apng&&priorMime in setOf("image/png","image/apng")
        if(raster&&!pngWebp&&!pngPng&&!decodedRaster&&!decodedSpatial&&!gifPair&&!ugoiraPair&&!apngPair)return prepared.copy(metadata=meta.put("mediaEditionHold","No admitted exact raster predecessor container").toString())
        if(!raster&&!wavePrior&&!old.receipt.path.endsWith("."+extension,true))return prepared.copy(metadata=meta.put("mediaEditionHold","Unsupported predecessor container for exact track proof").toString())
        val key=digest(w.id+"\n"+member.id+"\n"+w.edition+"\n"+sha)
        fun bound()=prepared.copy(metadata=meta.put("mediaEarlierSha",old.receipt.sha256).put("mediaEarlierWork",oldWork).put("mediaEarlierMember",oldMember).put("mediaReplacementJournal",key).toString())
        if(read(c,w.module,key)!=null)return bound()
        val file=File(dir,"media-prior-"+old.receipt.sha256+"."+(if(wavePrior)"wav" else if(raster)old.receipt.path.substringAfterLast('.') else extension)).canonicalFile;require(file.parentFile==dir.canonicalFile)
        try{
            active(stop)
            if(raster){
                // Same member or independently witnessed publisher route;
                // full decoded/metadata proof below remains mandatory.
                if(ugoira&&(oldWork!=w.id||oldMember!=member.id))return prepared
                if((pngWebp||decodedRaster||gifPair||ugoiraPair)&&!decodedSpatial&&output.file.length()>=old.receipt.bytes)return prepared.copy(metadata=meta.put("mediaEditionHold","No possible exact storage improvement").toString())
                NexusDownloadV11Publication.restore(c,old.receipt,file,stop)
                if(ugoiraPair){
                    val candidate=NexusUgoiraEditionEvidence.improvement(file,output.file,member.metadata,member.bytes,member.sha256,stop)
                        ?:return prepared.copy(metadata=meta.put("mediaEditionHold","Ugoira publisher roster or exact original payload differs").toString())
                    android.os.ParcelFileDescriptor.open(output.file,android.os.ParcelFileDescriptor.MODE_READ_ONLY).use{handle->
                        NexusUgoiraDrawable.open(c,handle,androidx.compose.ui.unit.IntSize(1920,1920)){active(stop)}.use{animation->
                            animation.verifyCompletePublisherMembers(stop)
                            require(animation.intrinsicWidth>0&&animation.intrinsicHeight>0){"Invalid reopened Ugoira frame"}
                        }
                    }
                    val row=JSONObject().put("state","prepared").put("module",w.module).put("work",w.id).put("member",member.id).put("source",w.sourceId)
                        .put("identity",w.identity).put("edition",w.edition).put("oldWork",oldWork).put("oldMember",oldMember)
                        .put("old",receipt(old.receipt)).put("newSha",sha).put("newBytes",output.file.length())
                        .put("method",NexusUgoiraEditionEvidence.METHOD).put("raster",true).put("priorMime",priorMime).put("nextMime",output.mime)
                        .put("ugoiraOriginalSha",candidate.originalSha).put("ugoiraOriginalBytes",candidate.originalBytes)
                        .put("ugoiraTimingSha",candidate.timingSha).put("ugoiraFrames",candidate.frames)
                        .put("ugoiraDurationMs",candidate.durationMs).put("ugoiraReopened",true)
                    save(c,w.module,key,row);return bound()
                }
                val apngProof=if(apngPair)NexusApngEditionEvidence.improvement(file,output.file,stop)else null
                if(apngProof!=null){
                    for(original in listOf(file,output.file)){
                        val handle=android.os.ParcelFileDescriptor.open(original,android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                        val animation=checkNotNull(NexusApngDrawable.open(handle,c.cacheDir,androidx.compose.ui.unit.IntSize(1920,1920)){active(stop)})
                        animation.use{
                            require(it.intrinsicWidth==apngProof.width&&it.intrinsicHeight==apngProof.height)
                            it.verifyCompleteEdition(apngProof.frames,apngProof.plays,stop)
                        }
                    }
                }else if(apngPair&&(priorMime=="image/apng"||output.mime=="image/apng"))
                    return prepared.copy(metadata=meta.put("mediaEditionHold","APNG exact compressed frame streams or metadata differs").toString())
                val gifProof=if(gifPair){
                    val candidate=NexusGifEditionEvidence.improvement(file,output.file,stop)
                        ?:return prepared.copy(metadata=meta.put("mediaEditionHold","GIF decoded frame or exact timeline/metadata differs").toString())
                    if(!NexusGifEditionEvidence.platformReopens(file,candidate)||!NexusGifEditionEvidence.platformReopens(output.file,candidate))
                        return prepared.copy(metadata=meta.put("mediaEditionHold","GIF animated viewer reopening unavailable").toString())
                    candidate
                }else null
                val ordinaryProof=when{
                    apngProof!=null->NexusPngEditionEvidence.Proof(NexusApngEditionEvidence.METHOD,apngProof.width,apngProof.height,
                        apngProof.width,apngProof.height,apngProof.digest)
                    gifProof!=null->NexusPngEditionEvidence.Proof(NexusGifEditionEvidence.METHOD,gifProof.width,gifProof.height,
                        gifProof.width,gifProof.height,gifProof.digest)
                    pngWebp->NexusPngEditionEvidence.webpImprovement(file,output.file,stop)
                    pngPng->NexusPngEditionEvidence.improvement(file,output.file,stop)
                    else->NexusDecodedRasterEditionEvidence.improvement(file,priorMime,output.file,output.mime,stop)
                }
                // Keep the existing PNG bounded streaming proof first. The
                // additional decoded route is needed only for a still whose
                // old/new containers lack that native agreement mechanism.
                val spatialProof=if(ordinaryProof==null&&decodedSpatial&&apngProof==null&&gifProof==null)
                    NexusDecodedRasterEditionEvidence.spatialImprovement(file,priorMime,output.file,output.mime,stop) else null
                val proof=ordinaryProof?:spatialProof?.raster
                    ?:return prepared.copy(metadata=meta.put("mediaEditionHold","No exact metadata-preserving raster improvement").toString())
                val row=JSONObject().put("state","prepared").put("module",w.module).put("work",w.id).put("member",member.id).put("source",w.sourceId)
                    .put("identity",w.identity).put("edition",w.edition).put("oldWork",oldWork).put("oldMember",oldMember)
                    .put("old",receipt(old.receipt)).put("newSha",sha).put("newBytes",output.file.length())
                    .put("method",proof.kind).put("durationUs",0L).put("raster",true)
                    .put("priorMime",priorMime).put("nextMime",output.mime)
                    .put("priorWidth",proof.priorWidth).put("priorHeight",proof.priorHeight)
                    .put("nextWidth",proof.nextWidth).put("nextHeight",proof.nextHeight).put("metadataProof",proof.metadata)
                if(spatialProof!=null)row.put("spatialDetailBlocks",spatialProof.detailBlocks).put("opaqueSrgbSpatial",true)
                if(apngProof!=null)row.put("apngFrames",apngProof.frames).put("apngPlays",apngProof.plays).put("apngReopened",true)
                if(gifProof!=null)row.put("gifFrames",gifProof.frames).put("gifDeclaredDelayCentiseconds",gifProof.delayCentiseconds)
                    .put("gifAnimatedReopened",true)
                save(c,w.module,key,row);return bound()
            }
            if(audio){
                // Only a complete recording from the same exact canonical
                // source member/edition, never a title/artist similarity or
                // another track in the same album. Avoid restoring a prior
                // recording when there is no possible storage improvement.
                if(output.file.length()>=old.receipt.bytes)
                    return prepared.copy(metadata=meta.put("mediaEditionHold","No exact recording lossless storage improvement").toString())
                NexusDownloadV11Publication.restore(c,old.receipt,file,stop)
                val proof=(if(wavePrior)NexusFlacEditionEvidence.waveImprovement(file,output.file,stop)
                    else NexusFlacEditionEvidence.improvement(file,output.file,stop))
                    ?:return prepared.copy(metadata=meta.put("mediaEditionHold","No exact decoded PCM and metadata-preserving improvement").toString())
                val row=JSONObject().put("state","prepared").put("module",w.module).put("work",w.id).put("member",member.id).put("source",w.sourceId)
                    .put("identity",w.identity).put("edition",w.edition).put("oldWork",oldWork).put("oldMember",oldMember)
                    .put("old",receipt(old.receipt)).put("newSha",sha).put("newBytes",output.file.length())
                    .put("method",if(wavePrior)"same-member-exact-wav-flac-pcm-and-metadata-smaller-original/1"
                        else "same-member-exact-flac-pcm-and-metadata-smaller-original/1")
                    .put("durationUs",proof.durationUs).put("losslessAudio",proof.json())
                save(c,w.module,key,row);return bound()
            }
            if(packetAudio){
                // Unlike video publisher-version comparison, a recording
                // must be the exact same canonical source member and edition.
                if(output.file.length()>=old.receipt.bytes)
                    return prepared.copy(metadata=meta.put("mediaEditionHold","No exact smaller audio container").toString())
                val next=NexusDownloadV11MediaEvidence.inspectAudioContainer(output.file,stop)
                if(next.tracks.isEmpty()||next.tracks.any{it.handler!="soun"||!it.mime.startsWith("audio/")})
                    return prepared.copy(metadata=meta.put("mediaEditionHold","Audio container contains unqualified non-audio tracks").toString())
                NexusDownloadV11Publication.restore(c,old.receipt,file,stop)
                val previous=NexusDownloadV11MediaEvidence.inspectAudioContainer(file,stop)
                val method=NexusDownloadV11MediaEvidence.audioImprovementKind(previous,next,old.receipt.bytes,output.file.length())
                    ?:return prepared.copy(metadata=meta.put("mediaEditionHold","No exact audio-packet and metadata-preserving size improvement").toString())
                val row=JSONObject().put("state","prepared").put("module",w.module).put("work",w.id).put("member",member.id).put("source",w.sourceId)
                    .put("identity",w.identity).put("edition",w.edition).put("oldWork",oldWork).put("oldMember",oldMember)
                    .put("old",receipt(old.receipt)).put("newSha",sha).put("newBytes",output.file.length())
                    .put("method",method).put("durationUs",previous.tracks.maxOf{it.clockUs}).put("packetAudio",true)
                    .put("priorEvidence",previous.json()).put("nextEvidence",next.json())
                save(c,w.module,key,row);return bound()
            }
            val earlierCatalogue=if(oldWork!=w.id)store.work(oldWork)else null
            val cutPair=earlierCatalogue?.let{sameCut(store,it,w)}
            // Explicit and contradictory cut labels must not be reduced to
            // a common title or incidental packet/size improvement.
            if(earlierCatalogue!=null){
                val a=cutWitness(earlierCatalogue);val b=cutWitness(w)
                if(a!=null&&b!=null&&a.key!=b.key)return prepared.copy(metadata=meta.put("mediaEditionHold","Distinct publisher cut qualifiers").toString())
            }
            val next=NexusDownloadV11MediaEvidence.inspect(output.file,stop)
            val exactCanonical=oldWork==w.id&&oldMember==member.id&&pm.optBoolean("mediaEditionCandidate")&&
                pm.optString("mediaWork")==w.id&&pm.optString("mediaIdentity")==w.identity&&
                pm.optString("mediaEdition")==w.edition&&pm.optString("mediaSource")==w.sourceId
            if(next.tracks.none{it.validEnglishText}&&output.file.length()>=old.receipt.bytes&&!exactCanonical&&cutPair==null)
                return prepared.copy(metadata=meta.put("mediaEditionHold","No evidenced additional timed text or storage improvement").toString())
            NexusDownloadV11Publication.restore(c,old.receipt,file,stop)
            val previous=NexusDownloadV11MediaEvidence.inspect(file,stop)
            var method=NexusDownloadV11MediaEvidence.improvementKind(previous,next,old.receipt.bytes,output.file.length())
            val cutProof=if(cutPair!=null&&(method==null||cutPair.first.edition!=cutPair.second.edition))try{
                val (a,b)=cutPair
                NexusVideoSpatialEdition.cutImprovement(file,output.file,old.receipt.sha256,sha,a.edition,b.edition,maskFor(a,b),stop)
            }catch(cancel:InterruptedIOException){throw cancel}
            catch(error:Exception){active(stop);null}
            else null
            if(cutProof!=null)method=CUT_METHOD
            
            // The stricter retirement comparison may fail on ordinary
            // independently encoded 480p/720p display rounding or when the
            // preferred release arrived first. Assess both directions with
            // full decoded geometry and identical complete clocks; preserve
            // both remote objects regardless of the resulting preference.
            if(cutProof==null&&cutPair!=null&&(method==null||cutPair.first.edition!=cutPair.second.edition)){
                val preference=try{
                    val (a,b)=cutPair
                    NexusVideoSpatialEdition.cutPreference(file,output.file,old.receipt.sha256,sha,a.edition,b.edition,maskFor(a,b),stop)
                }catch(cancel:InterruptedIOException){throw cancel}
                catch(error:Exception){active(stop);null}
                if(preference!=null){
                    val row=JSONObject().put("state","prepared").put("module",w.module).put("work",w.id).put("member",member.id).put("source",w.sourceId)
                        .put("identity",w.identity).put("edition",w.edition).put("oldWork",oldWork).put("oldMember",oldMember)
                        .put("old",receipt(old.receipt)).put("newSha",sha).put("newBytes",output.file.length())
                        .put("method",CUT_PREFERENCE).put("publisherCutKey",cutPair.first.key).put("cutPreference",preference.json())
                    save(c,w.module,key,row);return bound()
                }
                if(cutPair.first.edition!=cutPair.second.edition)
                    return prepared.copy(metadata=meta.put("mediaEditionHold","No verified same-cut edition correspondence").toString())
            }
            val spatial=if(method==null&&exactCanonical&&NexusVideoSpatialEdition.mayImprove(file,output.file))
                NexusVideoSpatialEdition.improvement(file,output.file,old.receipt.sha256,sha,stop) else null
            if(spatial!=null)method="same-member-exact-complete-decoded-avc-spatial-superset/1"
            if(method==null)return prepared.copy(metadata=meta.put("mediaEditionHold","Not an exact audiovisual and metadata-preserving improvement").toString())
            val duration=previous.tracks.filter{it.handler in setOf("vide","soun")}.maxOf{it.clockUs}
            val row=JSONObject().put("state","prepared").put("module",w.module).put("work",w.id).put("member",member.id).put("source",w.sourceId)
                .put("identity",w.identity).put("edition",w.edition).put("oldWork",oldWork).put("oldMember",oldMember).put("old",receipt(old.receipt)).put("newSha",sha).put("newBytes",output.file.length())
                .put("method",method).put("durationUs",duration).put("priorEvidence",previous.json()).put("nextEvidence",next.json())
            if(spatial!=null)row.put("spatialVideo",spatial.json())
            if(cutProof!=null)row.put("publisherCutKey",checkNotNull(cutPair).first.key).put("cutVideo",cutProof.json())
            save(c,w.module,key,row);return bound()
        }catch(e:InterruptedIOException){throw e}
        catch(e:OutOfMemoryError){active(stop);return prepared.copy(metadata=meta.put("mediaEditionHold","Not enough current decoder workspace for exact rendition proof").toString())}
        catch(e:Exception){active(stop);return prepared.copy(metadata=meta.put("mediaEditionHold","Exact rendition proof unavailable").toString())}
        finally{if(file.isFile)file.delete()}
    }
    fun complete(c:Context,store:NexusDownloadV11Store,w:Work,published:List<NexusDownloadV11Store.Published>,stop:()->Boolean){
        if(w.module !in eligibleModules)return
        for(p in published){val meta=JSONObject(p.metadata);val key=meta.optString("mediaReplacementJournal");if(key.isBlank()||!meta.optBoolean("mediaEditionCandidate"))continue
            val row=checkNotNull(read(c,w.module,key));require(row.getString("work")==w.id&&row.getString("edition")==w.edition&&row.getString("source")==w.sourceId&&row.getString("identity")==w.identity&&
                p.memberIds==listOf(row.getString("member"))&&row.getString("newSha")==p.receipt.sha256&&row.getLong("newBytes")==p.receipt.bytes)
            if(!row.has("new")){row.put("new",receipt(p.receipt)).put("state","published");save(c,w.module,key,row)}
            runCatching{settle(c,store,key,row,stop)}.onFailure{if(it is InterruptedIOException)throw it}
        }
    }
    fun recover(c:Context,module:String,stop:()->Boolean){
        if(module !in eligibleModules)return
        NexusDownloadV11Store(c).use{store->for(file in root(c,module).listFiles().orEmpty().filter{it.name.endsWith(".json")}.sortedBy{it.lastModified()}.take(16)){
            active(stop);val key=file.name.removeSuffix(".json");val row=read(c,module,key)?:continue
            if(NexusDownloadV11RetirementRecovery.terminal(row.optString("state"))){file.renameTo(File(file.parentFile,key+".settled"));continue}
            if(!row.has("new")){
                val w=store.work(row.getString("work"));val member=row.getString("member")
                val candidate=if(w==null)null else store.mediaPredecessors(w,member).singleOrNull{it.receipt.sha256==row.getString("newSha")&&it.receipt.bytes==row.getLong("newBytes")&&JSONObject(it.metadata).optString("mediaReplacementJournal")==key}
                if(candidate==null){file.setLastModified(System.currentTimeMillis());continue}
                row.put("new",receipt(candidate.receipt)).put("state","published");save(c,module,key,row)
            }
            runCatching{settle(c,store,key,row,stop)}.onFailure{if(it is InterruptedIOException)throw it}
            if(file.isFile)file.setLastModified(System.currentTimeMillis())
        }}
    }
    private fun settle(c:Context,store:NexusDownloadV11Store,key:String,j:JSONObject,stop:()->Boolean){
        com.openlocal.office.core.FgDownloadNetwork.begin(c).use{network->
        val recovery=NexusDownloadV11RetirementRecovery
        if(recovery.terminal(j.optString("state")))return
        val old=receipt(j.getJSONObject("old"));val next=receipt(j.getJSONObject("new"));val work=j.getString("work");val member=j.getString("member");val module=j.getString("module")
        if(j.optString("method")=="same-member-exact-complete-decoded-avc-spatial-superset/1"){
            val proof=j.optJSONObject("spatialVideo")?:return
            if(j.optString("oldWork")!=work||j.optString("oldMember")!=member||proof.optLong("frames")<=0L||
                proof.optLong("detailFrames")<minOf(2L,proof.optLong("frames"))||!proof.optString("digest").matches(Regex("[0-9a-f]{64}"))||
                proof.optLong("durationUs")!=j.getLong("durationUs")||proof.optInt("priorWidth")<=0||proof.optInt("priorHeight")<=0||
                proof.optInt("nextWidth")<=proof.optInt("priorWidth")||proof.optInt("nextHeight")<=proof.optInt("priorHeight")||
                proof.optInt("nextWidth")%proof.optInt("priorWidth")!=0||proof.optInt("nextHeight")%proof.optInt("priorHeight")!=0||
                proof.optInt("nextWidth")/proof.optInt("priorWidth")!=proof.optInt("nextHeight")/proof.optInt("priorHeight"))return
        }
        // Crash recovery revalidates the currently retained publisher
        // witness for any nonvideo cross-route proof before new retirement.
        // Same-member proof needs no publisher locator. The Store separately
        // fences complete current old/new binding and reservation identities.
        val oldWorkId=j.optString("oldWork",work);val oldMemberId=j.optString("oldMember",member)
        val exactNonvideoLineage=if(oldWorkId==work)oldMemberId==member else {
            val previous=store.work(oldWorkId);val replacement=store.work(work)
            previous!=null&&replacement!=null&&store.comparablePublisherNonvideo(previous,replacement)&&
                previous.members.single().id==oldMemberId&&replacement.members.single().id==member
        }
        if(j.optString("method")==CUT_PREFERENCE){
            val a=store.work(oldWorkId)?:return;val b=store.work(work)?:return
            val pair=sameCut(store,a,b)?:return
            val proof=j.optJSONObject("cutPreference")?:return
            val prior=NexusVideoEditionPolicy.Rendition(proof.optInt("priorWidth"),proof.optInt("priorHeight"),null,pair.first.edition)
            val fresh=NexusVideoEditionPolicy.Rendition(proof.optInt("nextWidth"),proof.optInt("nextHeight"),null,pair.second.edition)
            val grid=NexusVideoEditionPolicy.correspondenceGrid(prior.width?:0,prior.height?:0,fresh.width?:0,fresh.height?:0)?:return
            val preferred=NexusVideoEditionPolicy.preferredPair(prior,fresh)?:return
            val masks=org.json.JSONArray(maskFor(pair.first,pair.second).map{org.json.JSONArray(listOf(it.left,it.top,it.right,it.bottom))})
            if(j.optString("publisherCutKey")!=pair.first.key||a.members.single().id!=oldMemberId||b.members.single().id!=member||
                proof.optString("schema")!="nexus.decoded-cut-preference/1"||proof.optBoolean("exactEquivalence",true)||proof.optBoolean("retirementAuthorized",true)||
                proof.optString("priorEdition")!=pair.first.edition.name||proof.optString("nextEdition")!=pair.second.edition.name||
                proof.optInt("preferred",-1)!=preferred||proof.optInt("gridWidth")!=grid.first||proof.optInt("gridHeight")!=grid.second||
                proof.optJSONArray("mask")?.toString()!=masks.toString()||proof.optLong("frames")<=0L||proof.optLong("durationUs")<=0||
                !proof.optString("digest").matches(Regex("[0-9a-f]{64}"))||proof.optDouble("maximumFramePlaneMeanError").let{!it.isFinite()||it !in 0.0..4.0})return
            if(proof.optString("audioAuthority")=="complete-native-main-pcm"){
                val audio=proof.optJSONObject("mainAudio")?:return
                val rate=audio.optInt("sampleRate");val channels=audio.optInt("channels");val frames=audio.optLong("sampleFrames")
                if(audio.optString("schema")!="nexus.decoded-cut-main-audio/1"||rate<=0||channels<=0||frames<=0||
                    audio.optLong("firstUs",-1)<0||audio.optLong("durationUs")<=0||audio.optLong("durationUs")>proof.optLong("durationUs")||
                    !audio.optString("digest").matches(Regex("[0-9a-f]{64}"))||audio.optBoolean("retirementAuthorized",true)||
                    audio.optDouble("maximumRelativeError").let{!it.isFinite()||it !in 0.0..0.01})return
                val endpoint=runCatching{Math.addExact(audio.getLong("firstUs"),Math.multiplyExact(frames,1_000_000L)/rate)}.getOrNull()?:return
                if(kotlin.math.abs(endpoint-audio.getLong("durationUs"))>1_000_000L/rate+1)return
            }else if(proof.has("audioAuthority")&&proof.optString("audioAuthority")!="exact-container-and-packets")return
            if(store.recordDecodedCutPreference(a,oldMemberId,old,b,member,next,pair.first.key,proof)){
                j.put("state","held").put("reason","Preferred decoded rendition retained; both original objects preserved")
                save(c,module,key,j)
            }
            return // This proof can never reach the provider retirement route.
        }
        if(j.optString("method")==CUT_METHOD){
            val a=store.work(oldWorkId)?:return;val b=store.work(work)?:return
            val pair=sameCut(store,a,b)?:return
            val proof=j.optJSONObject("cutVideo")?:return
            val prior=NexusVideoEditionPolicy.Rendition(proof.optInt("priorWidth"),proof.optInt("priorHeight"),null,pair.first.edition)
            val fresh=NexusVideoEditionPolicy.Rendition(proof.optInt("nextWidth"),proof.optInt("nextHeight"),null,pair.second.edition)
            val grid=NexusVideoEditionPolicy.cutGrid(prior.width?:0,prior.height?:0,fresh.width?:0,fresh.height?:0)?:return
            val masks=org.json.JSONArray(maskFor(pair.first,pair.second).map{org.json.JSONArray(listOf(it.left,it.top,it.right,it.bottom))})
            if(j.optString("publisherCutKey")!=pair.first.key||a.members.single().id!=oldMemberId||b.members.single().id!=member||
                proof.optString("priorEdition")!=pair.first.edition.name||proof.optString("nextEdition")!=pair.second.edition.name||
                !NexusVideoEditionPolicy.preferredReplacement(prior,fresh)||proof.optInt("gridWidth")!=grid.width||proof.optInt("gridHeight")!=grid.height||
                proof.optInt("priorScale")!=grid.priorScale||proof.optInt("nextScale")!=grid.nextScale||
                proof.optJSONArray("mask")?.toString()!=masks.toString()||proof.optLong("frames")<=0L||
                proof.optLong("durationUs")!=j.getLong("durationUs")||!proof.optString("digest").matches(Regex("[0-9a-f]{64}"))||
                fresh.pixels>prior.pixels&&proof.optLong("nextDetailFrames")<minOf(2L,proof.optLong("frames")))return
        }
        val owner=FgPermanentStorage.current(c)?.takeUnless{it.paused||it.expired}?:return
        require(owner.browser==old.account&&next.account==old.account&&old.remoteId!=next.remoteId)
        val cloud=FgTeraboxClient.forScope(c,old.account);val reg=NexusRegistry(c)
        fun finishLocal(result:NexusDownloadV11RetirementRecovery.Resolution){
            // Durable alias/ownership and disposition first. A crash during
            // local index or Registry cleanup does not re-open deletion.
            if(!store.retireMediaPredecessor(work,member,old,next,result))return
            if(result.path.isNotEmpty()){
                if(reg.retireMediaEditionLocation(old.account,old.remoteId,old.sha256,old.bytes,old.checksum,next.sha256,key,result.path,result.observedAt))
                    FgTeraboxSearchIndex(c,cloud,old.account,null).use{it.noteFileDeparture(old.account,result.path,old.remoteId,old.bytes,old.checksum)}
                else j.put("registryLocationRetained",true)
            }else j.put("registryLocationRetained",true)
            j.put("state",result.cause.terminal);save(c,module,key,j)
        }
        val already=store.committedMediaRetirement(work,member,old,next)
        if(already!=null){
            val result=recovery.recoverCommitted(j,old,reg.remote(old.account,old.remoteId)?.path,already.resolution,System.currentTimeMillis());save(c,module,key,j)
            if(result.path.isEmpty())finishLocal(result)else NexusPublicationLock.withFolderLock(c.filesDir,old.account,result.path.substringBeforeLast('/').ifEmpty{"/"},stop){finishLocal(result)}
            return
        }
        val phase=recovery.step(j.getString("state"))
        val priorRequest=phase==NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE||phase==NexusDownloadV11RetirementRecovery.Step.LOCAL_ONLY
        fun retirementEnabled()=NexusAutomationPolicy.enabled(c,Feature.DUPLICATES)
        // The new independently verified edition is already published.
        // Leave the old original in place while cleanup is disabled. Prior
        // accepted/uncertain operations can still reconcile their receipts.
        if(!priorRequest&&!retirementEnabled())return
        if(!store.canRetireMediaPredecessor(work,member,old,next)&&!(priorRequest&&store.pendingMediaRetirement(work,member,old,next)))return
        val a=reg.remote(old.account,old.remoteId);val b=reg.remote(next.account,next.remoteId)?:return
        require(b.sha256==next.sha256&&b.length==next.bytes&&b.md5.equals(next.checksum,true))
        require(NexusDownloadV11Publication.verify(c,next,stop))
        val recorded=recovery.resolution(j);val step=recovery.step(j.getString("state"))
        val path=recorded?.path?:if(step==NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE)recovery.requestPath(j,old,a?.path)else a?.path
        if(path.isNullOrEmpty())return
        NexusPublicationLock.withFolderLocks(c.filesDir,old.account,listOf(path.substringBeforeLast('/').ifEmpty{"/"},b.path.substringBeforeLast('/').ifEmpty{"/"}),stop){
            active(stop);if(!store.reserveMediaRetirement(work,member,old,next)&&!(priorRequest&&store.pendingMediaRetirement(work,member,old,next)))return@withFolderLocks
            try{
                val newPin=NexusViewerOriginalPin().bind(next.account,b.path,next.bytes,null,cloud.selectedFileMetadata(b.path));newPin.requireRetained(next.account,b.path,next.remoteId,next.bytes,next.checksum)
                if(recorded!=null){finishLocal(recorded);return@withFolderLocks}
                if(step==NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE){
                    if(cloud.confirmedPathAbsent(old.account,path)){
                        val result=recovery.observeAbsence(j,path,System.currentTimeMillis());save(c,module,key,j);finishLocal(result);return@withFolderLocks
                    }
                    if(j.getString("state")=="delete-accepted")return@withFolderLocks
                }
                // No new predecessor deletion or re-dispatch while paused.
                // The preceding branch only reconciles an already-issued request.
                if(!retirementEnabled())return@withFolderLocks
                val current=reg.remote(old.account,old.remoteId)?:return@withFolderLocks
                if(current.path!=path||current.sha256!=old.sha256||current.length!=old.bytes||!current.md5.equals(old.checksum,true))return@withFolderLocks
                val oldPin=NexusViewerOriginalPin().bind(old.account,path,old.bytes,null,cloud.selectedFileMetadata(path));oldPin.requireRetained(old.account,path,old.remoteId,old.bytes,old.checksum)
                val revision=oldPin.qualifiedRevision()
                if(step==NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE&&!recovery.mayRetryPresent(j,revision))return@withFolderLocks
                if(step!=NexusDownloadV11RetirementRecovery.Step.INSPECT_EXACT_OLD&&step!=NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE)return@withFolderLocks
                if(!store.canRetireMediaPredecessor(work,member,old,next))return@withFolderLocks
                val exclusive=com.openlocal.office.core.FgActiveOriginalUse.tryDelete(c,old.account,path,old.remoteId)
                    ?:return@withFolderLocks
                exclusive.use{
                if(NexusSubtitleGroupOrganization.conflicts(c,old.account,path,old.remoteId)||
                    NexusSubtitleGroupOrganization.conflicts(c,next.account,next.path,next.remoteId))return@withFolderLocks
                val exactPacketAudio=j.optBoolean("packetAudio")&&module=="Audio"&&old.bytes>next.bytes&&
                    j.optString("method")=="same-member-exact-audio-packets-smaller-mp4-container/1"&&
                    exactNonvideoLineage&&
                    j.optJSONObject("priorEvidence")?.toString()==j.optJSONObject("nextEvidence")?.toString()&&
                    j.optJSONObject("priorEvidence")?.optJSONArray("tracks")?.let{tracks->
                        tracks.length()>0&&(0 until tracks.length()).all{i->
                            val track=tracks.optJSONObject(i)
                            track!=null&&track.optString("handler")=="soun"&&track.optString("mime").startsWith("audio/")
                        }
                    }==true
                if((j.optBoolean("raster")||j.has("losslessAudio")||j.optBoolean("packetAudio"))&&!exactNonvideoLineage)return@withFolderLocks
                if(j.optBoolean("packetAudio")&&!exactPacketAudio)return@withFolderLocks
                val exactDecodedRaster=j.optBoolean("raster")&&j.optString("method")==NexusDecodedRasterEditionEvidence.METHOD&&
                    exactNonvideoLineage&&
                    j.optInt("priorWidth")>0&&j.optInt("priorHeight")>0&&
                    j.optInt("priorWidth")==j.optInt("nextWidth")&&j.optInt("priorHeight")==j.optInt("nextHeight")&&
                    j.optString("metadataProof").matches(Regex("[0-9a-f]{64}"))&&next.bytes<old.bytes&&
                    NexusDecodedRasterEditionEvidence.supported(j.optString("priorMime"),j.optString("nextMime"))
                if(j.optString("method")==NexusDecodedRasterEditionEvidence.METHOD&&!exactDecodedRaster)return@withFolderLocks
                val spatialScale=NexusRasterSpatialReducer.scale(j.optInt("priorWidth"),j.optInt("priorHeight"),j.optInt("nextWidth"),j.optInt("nextHeight"))
                val exactDecodedSpatial=j.optBoolean("raster")&&j.optString("method")==NexusDecodedRasterEditionEvidence.SPATIAL_METHOD&&
                    exactNonvideoLineage&&spatialScale!=null&&j.optBoolean("opaqueSrgbSpatial")&&
                    j.optLong("spatialDetailBlocks")>=minOf(2L,j.optInt("priorWidth").toLong()*j.optInt("priorHeight"))&&
                    j.optLong("spatialDetailBlocks")<=j.optInt("priorWidth").toLong()*j.optInt("priorHeight")&&
                    j.optString("metadataProof").matches(Regex("[0-9a-f]{64}"))&&
                    NexusDecodedRasterEditionEvidence.spatialSupported(j.optString("priorMime"),j.optString("nextMime"))
                if(j.optString("method")==NexusDecodedRasterEditionEvidence.SPATIAL_METHOD&&!exactDecodedSpatial)return@withFolderLocks
                val exactGif=j.optBoolean("raster")&&j.optString("method")==NexusGifEditionEvidence.METHOD&&
                    exactNonvideoLineage&&j.optString("priorMime")=="image/gif"&&j.optString("nextMime")=="image/gif"&&
                    j.optInt("priorWidth")>0&&j.optInt("priorHeight")>0&&j.optInt("priorWidth")==j.optInt("nextWidth")&&j.optInt("priorHeight")==j.optInt("nextHeight")&&
                    j.optLong("gifFrames")>=2L&&j.optLong("gifDeclaredDelayCentiseconds",-1)>=0&&j.optBoolean("gifAnimatedReopened")&&
                    j.optString("metadataProof").matches(Regex("[0-9a-f]{64}"))&&next.bytes<old.bytes
                if(j.optString("method")==NexusGifEditionEvidence.METHOD&&!exactGif)return@withFolderLocks
                val exactApng=j.optBoolean("raster")&&j.optString("method")==NexusApngEditionEvidence.METHOD&&
                    exactNonvideoLineage&&
                    j.optString("priorMime") in setOf("image/png","image/apng")&&j.optString("nextMime") in setOf("image/png","image/apng")&&
                    j.optInt("priorWidth")>0&&j.optInt("priorHeight")>0&&j.optInt("priorWidth")==j.optInt("nextWidth")&&j.optInt("priorHeight")==j.optInt("nextHeight")&&
                    j.optLong("apngFrames")>=2L&&j.optLong("apngPlays",-1)>=0&&j.optBoolean("apngReopened")&&
                    j.optString("metadataProof").matches(Regex("[0-9a-f]{64}"))&&next.bytes<old.bytes
                if(j.optString("method")==NexusApngEditionEvidence.METHOD&&!exactApng)return@withFolderLocks
                val exactUgoira=j.optBoolean("raster")&&j.optString("method")==NexusUgoiraEditionEvidence.METHOD&&module=="Artworks"&&
                    j.optString("oldWork")==work&&j.optString("oldMember")==member&&j.optString("priorMime")=="application/zip"&&j.optString("nextMime")=="application/zip"&&
                    old.path.endsWith(".ugoira.zip",true)&&next.path.endsWith(".ugoira.zip",true)&&next.bytes<old.bytes&&
                    j.optString("ugoiraOriginalSha").matches(Regex("[0-9a-f]{64}"))&&j.optLong("ugoiraOriginalBytes")>0&&
                    j.optString("ugoiraTimingSha").matches(Regex("[0-9a-f]{64}"))&&j.optInt("ugoiraFrames")>0&&j.optLong("ugoiraDurationMs")>0&&j.optBoolean("ugoiraReopened")
                if(j.optString("method")==NexusUgoiraEditionEvidence.METHOD&&!exactUgoira)return@withFolderLocks
                if(!NexusGalleryEditionFacts.stage(c,old.account,revision,newPin.qualifiedRevision(),old.sha256,next.sha256,key)){
                    j.put("state","held").put("reason","Exact equivalent metadata or owner rating could not be preserved");save(c,module,key,j)
                    return@withFolderLocks
                }
                val preserved=if(j.optBoolean("raster"))reg.preserveRasterEditionState(old.account,old.remoteId,next.remoteId,old.sha256,next.sha256,revision,newPin.qualifiedRevision(),key,
                    j.optString("method")=="png-webp-exact-opaque-lossless-smaller-storage/1"&&
                        j.optInt("priorWidth")==j.optInt("nextWidth")&&j.optInt("priorHeight")==j.optInt("nextHeight")&&
                        j.optString("metadataProof").matches(Regex("[0-9a-f]{64}"))&&next.bytes<old.bytes,
                    exactDecodedRaster,j.optString("priorMime"),j.optString("nextMime"),exactGif,exactUgoira,exactApng,exactDecodedSpatial)
                    else reg.preserveMediaEditionState(old.account,old.remoteId,next.remoteId,old.sha256,next.sha256,revision,newPin.qualifiedRevision(),j.getLong("durationUs"),key,
                        j.has("losslessAudio"),j.optString("method")=="same-member-exact-wav-flac-pcm-and-metadata-smaller-original/1"&&
                            j.optJSONObject("losslessAudio")?.optString("priorContainer")=="wav",exactPacketAudio)
                if(!preserved){
                    if(step==NexusDownloadV11RetirementRecovery.Step.INSPECT_EXACT_OLD){j.put("state","held").put("reason","Ambiguous retained playback/track selection or related original");save(c,module,key,j)}
                    return@withFolderLocks
                }
                // Only strict equal-size full-sample raster proofs or
                // all-packet audio with exact authored metadata establish
                // that the prior derived still/embedded cover is valid.
                // A higher-resolution image needs its own preview.
                val exactRaster=j.optBoolean("raster")&&j.optString("method") in
                    setOf("png-identical-pixels-smaller-storage","png-webp-exact-opaque-lossless-smaller-storage/1",NexusDecodedRasterEditionEvidence.METHOD,NexusGifEditionEvidence.METHOD,NexusApngEditionEvidence.METHOD)&&
                    j.optInt("priorWidth")>0&&j.optInt("priorWidth")==j.optInt("nextWidth")&&
                    j.optInt("priorHeight")>0&&j.optInt("priorHeight")==j.optInt("nextHeight")&&
                    j.optString("metadataProof").matches(Regex("[0-9a-f]{64}"))&&next.bytes<old.bytes
                if(exactRaster||exactPacketAudio||exactUgoira){
                    val newer=newPin.qualifiedRevision()
                    val oldSource=NexusCloudPreviewSource(old.account,revision.path,revision.path.substringAfterLast('/'),
                        old.bytes,revision.modified,old.remoteId.toString(),old.checksum,false)
                    val newSource=NexusCloudPreviewSource(next.account,newer.path,newer.path.substringAfterLast('/'),
                        next.bytes,newer.modified,next.remoteId.toString(),next.checksum,false)
                    val previewKind=if(exactPacketAudio)"audio-cover" else if(exactUgoira)"visible" else "original-still"
                    if(oldSource.kind==previewKind&&newSource.kind==previewKind){
                        try{
                            if(com.openlocal.office.core.FgDerivedPreviewCache.copyVerifiedDurable(c,oldSource.key,newSource.key))
                                j.put("exactPriorPreviewPreserved",true)
                        }catch(e:InterruptedIOException){throw e}
                        catch(e:InterruptedException){Thread.currentThread().interrupt();throw InterruptedIOException("Preview preservation paused")}
                        catch(_:Exception){/* Regular independent preview producer remains available. */}
                    }
                }
                active(stop);if(!store.canRetireMediaPredecessor(work,member,old,next))return@withFolderLocks
                if(!retirementEnabled())return@withFolderLocks
                recovery.request(j,old,revision);save(c,module,key,j)
                if(!store.markMediaRetirementStarted(work,member,old,next))return@withFolderLocks
                if(!retirementEnabled())return@withFolderLocks
                cloud.deleteSelectedCloud(old.account,revision,old.checksum)
                j.put("state","delete-accepted");save(c,module,key,j)
                if(!cloud.confirmedPathAbsent(old.account,path))return@withFolderLocks
                val result=recovery.observeAbsence(j,path,System.currentTimeMillis());save(c,module,key,j);finishLocal(result)
                }
            }finally{store.releaseMediaRetirement(work,member,old,next)}
        }
        }
    }
}
