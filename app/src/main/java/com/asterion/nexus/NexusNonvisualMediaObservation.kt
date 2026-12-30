package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.pdf.PdfRenderer
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.openlocal.office.core.BookArchive
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgRounderVideoPreviews
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.InterruptedIOException

/**
 * Native observations of an exact, currently admitted provider revision.
 * These are structural/embedded metadata, not author authentication,
 * semantic understanding or proof that every original byte was decoded.
 * No originals are retained. The generic organizer uses only actual file
 * type evidence for existing approved routes, never embedded text as identity.
 */
internal object NexusNonvisualMediaObservation {
    private const val SCHEMA="nexus.native-container-observation/1"
    fun supported(kind:String,extension:String)=kind=="audio"||kind=="video"||kind=="midi"||
        extension in setOf("epub","cbz","pdf")||extension in NexusOfficeContainerObservation.extensions||
        extension in NexusLegacyContainerObservation.extensions
    data class Observation(val body:JSONObject){
        fun agrees(kind:String,extension:String):Boolean=when{
            kind=="audio"->body.optInt("audioTracks")>0&&body.optInt("videoTracks")==0
            kind=="video"->body.optInt("videoTracks")>0
            extension=="epub"->body.optString("container")=="epub"&&body.optInt("chapters")>0
            extension=="cbz"->body.optString("container")=="cbz"&&body.optInt("imageMembers")>0
            extension=="pdf"->body.optString("container")=="pdf"&&body.optInt("pages")>0
            kind=="midi"->body.optString("container")=="standard-midi-file"&&body.optInt("midiTracks")>0&&
                body.optBoolean("completeMidiEventFraming")
            extension in NexusOfficeContainerObservation.extensions->body.optString("container")==extension&&
                body.optBoolean("requiredPackageXmlVerified")&&body.optBoolean("documentPackageVerified")
            extension in NexusLegacyContainerObservation.extensions->body.optString("container")==extension&&
                body.optBoolean("fullOriginalMd5Verified")&&body.optBoolean("legacyDocumentStructureObserved")&&
                (extension !in setOf("cbr","cb7")||body.optBoolean("archiveRosterVerified")&&body.optLong("archiveImageNamedMembers")>0)
            else->false
        }
    }
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_nonvisual_container_facts.sqlite",null,1) {
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE observation(account TEXT NOT NULL,fs_id INTEGER NOT NULL,path TEXT NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,md5 TEXT NOT NULL,schema TEXT NOT NULL,facts TEXT NOT NULL,PRIMARY KEY(account,fs_id))")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unknown container evidence schema")
        fun read(account:String,pin:FgCloudRevision.Selection):Observation?=readableDatabase.rawQuery(
            "SELECT facts FROM observation WHERE account=? AND fs_id=? AND path=? AND bytes=? AND modified=? AND md5=? AND schema=?",
            arrayOf(account,pin.objectId.toString(),pin.path,pin.size.toString(),pin.modified.toString(),checkNotNull(pin.md5),SCHEMA)
        ).use{if(it.moveToFirst())Observation(JSONObject(it.getString(0)))else null}
        fun write(account:String,pin:FgCloudRevision.Selection,facts:JSONObject) {
            val row=ContentValues().apply{
                put("account",account);put("fs_id",pin.objectId);put("path",pin.path);put("bytes",pin.size);put("modified",pin.modified)
                put("md5",pin.md5);put("schema",SCHEMA);put("facts",facts.toString())
            }
            check(writableDatabase.insertWithOnConflict("observation",null,row,SQLiteDatabase.CONFLICT_REPLACE)>0)
        }
    }
    /** Opened-file Info may show exact already acquired descriptive facts
     * without downloading originals or initiating a new recognition task. */
    fun retainedMetadata(c:Context,account:String,pin:FgCloudRevision.Selection):JSONObject? {
        if(pin.md5==null||pin.size<=0||!FgTeraboxClient.retainedScopeActive(c,account))return null
        val result=Store(c).use{it.read(account,pin)?.body}
        return result?.takeIf{FgTeraboxClient.retainedScopeActive(c,account)}
    }
    private fun live(provider:FgTeraboxClient,account:String,pin:FgCloudRevision.Selection,stop:()->Boolean) {
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Container inspection paused")
        provider.requireScope(account)
        pin.requireDetails(provider.selectedFileMetadata(pin.path))
        provider.requireScope(account)
    }
    private fun descriptor(c:Context,uri:android.net.Uri,bytes:Long):ParcelFileDescriptor {
        val fd=c.contentResolver.openFileDescriptor(uri,"r")?:error("Seekable selected original unavailable")
        try{
            check(Os.lseek(fd.fileDescriptor,0L,OsConstants.SEEK_END)==bytes){"Selected original is not an exact seekable document"}
            Os.lseek(fd.fileDescriptor,0L,OsConstants.SEEK_SET)
            return fd
        }catch(failure:Throwable){fd.close();throw failure}
    }

    /** Reuse native E07 observations of this exact independently registered
     * source, never title/author tags as semantic identity. Existing owner
     * approved routing remains separate from this descriptive evidence. */
    private fun withTextEvidence(c:Context,account:String,pin:FgCloudRevision.Selection,facts:JSONObject):Observation{
        val value=NexusCorpusProtocol.copy(facts)
        value.remove("nativeTextEvidence")
        if(value.optInt("audioTracks",0)>0&&value.optInt("videoTracks",0)==0){
            try{
                NexusOrdinaryAcousticObservation.retainedForSelected(c,account,pin)?.let{audio->
                    value.put("acousticEvidence",audio)
                    value.put("relatedAcousticObservations",NexusOrdinaryAcousticObservation.related(c,audio.getString("originalSha256"),pin.size,6))
                }
            }catch(_:Exception){/* optional acoustic observation never changes structural routing */}
        }
        if(value.optString("container") in setOf("epub","pdf")||pin.path.endsWith(".txt",true)||pin.path.endsWith(".docx",true)){
            try{
                val sha=NexusCloudIdentity.verifiedRegistration(c,NexusCloudOperations.Remote(account,pin.objectId,pin.path,pin.size,checkNotNull(pin.md5)))?.sha256
                if(sha!=null){
                    NexusLiterarySemantics.requestOrdinary(c,sha)
                    NexusLiterarySemantics.ordinaryObservation(c,sha)?.let{observed->
                        value.put("nativeTextEvidence",observed)
                        value.put("relatedNativeTextObservations",NexusLiterarySemantics.ordinaryRelated(c,sha,6))
                    }
                }
            }catch(_:Exception){
                // Optional native semantic study cannot invalidate genuine
                // structural container evidence or force another Review.
            }
        }
        return Observation(value)
    }

    /** Legacy and MIDI fully consume the selected stream with independent
     * provider MD5/extent and measured SHA. Unlike native metadata/seekable
     * container probes, that is sufficient to retain cloud-only content
     * custody. A previously retained legacy fact has no wall-clock readback
     * timestamp, so retain the exact evidence with an unknown readback
     * clock (zero). Chronological/staging consumers still require real
     * readback time; never imply a repeated full read. */
    private fun retainFullProof(c:Context,account:String,pin:FgCloudRevision.Selection,facts:JSONObject,
                                actualReadAt:Long?):JSONObject{
        val sha=facts.optString("observedOriginalSha256")
        val md5=pin.md5?:return facts
        val valid=facts.optBoolean("providerRevisionVerified")&&facts.optBoolean("fullOriginalMd5Verified")&&
            (facts.optBoolean("legacyDocumentStructureObserved")||facts.optBoolean("completeMidiEventFraming"))&&
            NexusCorpusProtocol.sha.matches(sha)
        if(!valid)return facts
        val proofAt=actualReadAt?:facts.optLong("completeReadbackAt",0L)
        if(proofAt<0||proofAt>System.currentTimeMillis())return facts
        val checked=NexusCorpusProtocol.copy(facts).put("fullOriginalShaVerified",true)
        checked.remove("cloudContentProofRetained")
        try{
            val registry=NexusRegistry(c)
            val prior=registry.remote(account,pin.objectId)
            if(prior!=null&&(prior.length!=pin.size||prior.sha256!=sha||prior.md5.isNotBlank()&&prior.md5!=md5))
                return checked
            if(prior==null||prior.path!=pin.path||!registry.hasVerifiedCloudLocation(prior)){
                registry.registerVerifiedRemoteFromReadback(sha,account,pin.objectId,pin.path,pin.size,md5,
                    FgTeraboxClient.mime(pin.path),pin.path.substringAfterLast('/'),proofAt)
            }
            registry.resolveCloudObjectRating(account,pin.objectId,pin.size,pin.modified,md5,sha)
            return checked.put("cloudContentProofRetained",true)
        }catch(failure:Exception){
            if(Thread.currentThread().isInterrupted||failure is InterruptedIOException||failure is java.util.concurrent.CancellationException)throw failure
            android.util.Log.w("NexusContainerEvidence","Exact structural evidence retained; Registry proof deferred",failure)
            return checked
        }
    }

    /** Must be called only after the actual source is inspected and the
     * existing destination route is admitted. On cache hit the live revision
     * is still checked; the native parser need not reread unchanged metadata. */
    fun observe(c:Context,provider:FgTeraboxClient,account:String,pin:FgCloudRevision.Selection,
                kind:String,extension:String,stop:()->Boolean):Observation{
        require(supported(kind,extension)&&pin.md5!=null&&pin.size>0)
        com.openlocal.office.core.FgActiveOriginalUse.read(c,account,pin.path,pin.objectId).use{
        live(provider,account,pin,stop)
        Store(c).use{store->
            store.read(account,pin)?.let{return withTextEvidence(c,account,pin,retainFullProof(c,account,pin,it.body,null))}
            val facts=JSONObject().put("schema",SCHEMA).put("providerRevisionVerified",true)
                .put("fullOriginalShaVerified",false).put("embeddedAttributionVerified",false)
            when {
                kind=="audio"||kind=="video"->media(provider,pin,facts,stop)
                kind=="midi"||extension in NexusOfficeContainerObservation.extensions->{
                    val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(account,pin)
                    val observed=if(kind=="midi"){
                        // The MIDI grammar consumes the full file including
                        // skipped chunks and exact EOF. Digest these bytes on
                        // the same provider stream; no event list is retained.
                        NexusLegacyContainerObservation.VerifiedInput(
                            provider.openCompleteVerificationStream(pin.path,pin),pin.size,stop).use{input->
                            NexusMidiContainerObservation.inspect(input,pin.size,stop)
                                .put("observedOriginalSha256",input.finish(checkNotNull(pin.md5)))
                                .put("fullOriginalMd5Verified",true)
                        }
                    }else descriptor(c,uri,pin.size).use{fd->
                        NexusOfficeContainerObservation.inspect(c,fd,pin.size,extension,stop)
                    }
                    val keys=observed.keys()
                    while(keys.hasNext()){
                        val key=keys.next();facts.put(key,observed.get(key))
                    }
                }
                extension in NexusLegacyContainerObservation.extensions->{
                    val observed=NexusLegacyContainerObservation.inspect(c,account,pin,extension,stop)
                    val keys=observed.keys()
                    while(keys.hasNext()){
                        val key=keys.next();facts.put(key,observed.get(key))
                    }
                }
                extension=="epub"||extension=="cbz"->{
                    val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(account,pin.path,pin.size,
                        pin.objectId.toString(),pin.modified,pin.md5)
                    // BookArchive's supported seekable descriptor path is
                    // reused, but the explicit descriptor admission prevents
                    // its streaming-only whole-book spool fallback.
                    BookArchive(c,uri,extension=="epub",null,BookArchive.DescriptorSource{
                        if(stop())throw InterruptedIOException("Container inspection paused")
                        descriptor(c,uri,pin.size)
                    }).use{book->
                        facts.put("container",extension).put("chapters",book.chapterCount()).put("imageMembers",book.imageCount())
                        if(extension=="epub"){
                            facts.put("embeddedTitle",book.title()).put("embeddedCreator",book.author())
                            facts.put("declaredLanguages",book.metadata().optJSONArray("declaredLanguages")?:JSONArray())
                        }
                    }
                }
                extension=="pdf"->{
                    val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(account,pin.path,pin.size,
                        pin.objectId.toString(),pin.modified,pin.md5)
                    val fd=descriptor(c,uri,pin.size)
                    val renderer=try{PdfRenderer(fd)}catch(failure:Throwable){fd.close();throw failure}
                    renderer.use{facts.put("container","pdf").put("pages",it.pageCount)}
                }
            }
            live(provider,account,pin,stop)
            val observedAt=System.currentTimeMillis()
            if(facts.optBoolean("fullOriginalMd5Verified"))facts.put("completeReadbackAt",observedAt)
            val retained=retainFullProof(c,account,pin,facts,observedAt)
            store.write(account,pin,retained)
            return withTextEvidence(c,account,pin,retained)
        }
        }
    }

    private fun media(provider:FgTeraboxClient,pin:FgCloudRevision.Selection,facts:JSONObject,stop:()->Boolean) {
        val tracks=JSONArray()
        var audio=0;var video=0;var other=0
        val ex=MediaExtractor()
        try{
            FgRounderVideoPreviews.originalMetadataSource(provider,pin){stop()}.use{source->
                ex.setDataSource(source)
                check(ex.trackCount>0){"No native media tracks"}
                for(index in 0 until ex.trackCount){
                    if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Container inspection paused")
                    val format=ex.getTrackFormat(index)
                    val mime=format.getString("mime").orEmpty()
                    when{
                        mime.startsWith("audio/")->audio++
                        mime.startsWith("video/")->video++
                        else->other++
                    }
                    val row=JSONObject().put("mime",mime)
                    for(key in listOf("width","height","sample-rate","channel-count")){
                        if(format.containsKey(key))runCatching{row.put(key,format.getInteger(key))}
                    }
                    if(format.containsKey("durationUs"))runCatching{row.put("durationUs",format.getLong("durationUs"))}
                    tracks.put(row)
                }
            }
        }finally{ex.release()}
        facts.put("container","native-timed-media").put("audioTracks",audio).put("videoTracks",video)
            .put("otherTracks",other).put("trackFacts",tracks)
        // Optional author-provided tags are claimed metadata, not owner
        // taste evidence or independently established creator identity.
        val retriever=MediaMetadataRetriever()
        try{
            FgRounderVideoPreviews.originalMetadataSource(provider,pin){stop()}.use{source->
                retriever.setDataSource(source)
                val attributes=JSONObject()
                for((name,key) in listOf("title" to MediaMetadataRetriever.METADATA_KEY_TITLE,
                    "artist" to MediaMetadataRetriever.METADATA_KEY_ARTIST,"genre" to MediaMetadataRetriever.METADATA_KEY_GENRE,
                    "album" to MediaMetadataRetriever.METADATA_KEY_ALBUM,
                    "albumArtist" to MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST,
                    "durationMs" to MediaMetadataRetriever.METADATA_KEY_DURATION,
                    "mime" to MediaMetadataRetriever.METADATA_KEY_MIMETYPE)){
                    retriever.extractMetadata(key)?.takeIf{it.isNotBlank()}?.let{attributes.put(name,it)}
                }
                facts.put("embedded",attributes)
            }
        }catch(failure:Exception){
            if(stop()||Thread.currentThread().isInterrupted)throw failure
            // The independently parsed track facts remain useful even if
            // this optional metadata parser cannot decode embedded tags.
            facts.put("embeddedUnavailable",true)
        }finally{retriever.release()}
    }
}
