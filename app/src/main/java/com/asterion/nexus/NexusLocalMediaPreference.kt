package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaMetadataRetriever
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.util.Locale
import kotlin.math.*

/** Independent factual readbacks of already local exact Library originals.
 * Neither representation, source possession nor automatic study is a vote.
 * The common owner authority separately admits genuine ratings and validates
 * each prediction against independent rated cohorts. No remote hydration. */
internal object NexusLocalMediaPreference {
    private const val VIDEO="nexus.private-video-observation"
    private const val VIDEO_REV="native-adjacent-luma-rgb-grid/1"
    private const val GEOMETRY="nexus.private-geometry-observation"
    private const val GEOMETRY_REV="geometry-trial-readback/2"
    private val videoDomains=setOf("artworks","cosplays","porn","hentai","video")
    private val p=NexusCorpusProtocol
    private fun norm(s:String)=s.lowercase(Locale.ROOT)
    private class Queue(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-local-media-preference.db",null,1),java.io.Closeable{
        override fun onCreate(db:SQLiteDatabase){db.execSQL("CREATE TABLE pending(sha TEXT PRIMARY KEY, due INTEGER NOT NULL DEFAULT 0)")}
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unsupported media study schema")
    }
    private data class Bank(val space:String,val revision:String)
    private fun bank(domain:String,mime:String):Bank?=when{
        domain in videoDomains&&mime.startsWith("video/")->Bank(VIDEO,VIDEO_REV)
        domain=="3d assets"&&mime==NexusGeometryRetained.MIME->Bank(GEOMETRY,GEOMETRY_REV)
        else->null
    }
    fun supportedDomains(c:Context):Set<String> = buildSet {
        for(domain in videoDomains)if(NexusPersonalUnderstanding.studyPopulationReady(c,domain,VIDEO,VIDEO_REV))add(domain)
        if(NexusPersonalUnderstanding.studyPopulationReady(c,"3d assets",GEOMETRY,GEOMETRY_REV))add("3d assets")
    }
    fun queue(c:Context,sha:String,domain:String,restored:Boolean=false){
        if(!p.sha.matches(sha))return
        val registry=NexusRegistry(c);val row=registry.find(sha)?:return
        val b=bank(norm(domain),row.mime.lowercase(Locale.ROOT))?:return
        val local=registry.localPresent(row)&&(!restored||registry.preferenceLocalOriginalAvailable(row))
        if(!local&&(b.space!=GEOMETRY||NexusGeometryPreferenceObservation.cachedCloud(c,sha,row.length)==null))return
        val w=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha)?.takeIf{it.domain.equals(domain,true)}?:return
        if(NexusPersonalUnderstanding.hasRepresentation(c,w,b.space,b.revision))return
        if(!NexusPreferenceEvidence.studyAllowed(c,w,b.space,b.revision))return
        Queue(c).use{it.writableDatabase.execSQL(if(restored)"INSERT OR REPLACE INTO pending(sha) VALUES(?)" else "INSERT OR IGNORE INTO pending(sha) VALUES(?)",arrayOf(sha))}
    }
    /** Fixed cadence within each stratified window, not widely separated
     * frames mistaken for physical velocity. If any requested observation
     * cannot be decoded, do not claim a complete sample protocol. */
    private fun video(file:java.io.File,signal:CancellationSignal):Pair<List<Double>,JSONObject>{
        val retriever=MediaMetadataRetriever()
        try{
            retriever.setDataSource(file.absolutePath)
            val duration=checkNotNull(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull())
            require(duration>=500L)
            val w=96;val h=54;val cadence=250L;val windows=8
            val summary=NexusObservedMotionSummary()
            fun pixels(at:Long):IntArray{
                signal.throwIfCanceled()
                val frame=checkNotNull(retriever.getScaledFrameAtTime(Math.multiplyExact(at,1000L),MediaMetadataRetriever.OPTION_CLOSEST,w,h))
                try{
                    val normalized=if(frame.width==w&&frame.height==h)frame else android.graphics.Bitmap.createScaledBitmap(frame,w,h,true)
                    try{return IntArray(w*h).also{normalized.getPixels(it,0,w,0,0,w,h)}}finally{if(normalized!==frame)normalized.recycle()}
                }finally{frame.recycle()}
            }
            // Avoid overlapping windows on clips shorter than the full
            // planned cadence. Number of actual windows recorded separately.
            val count=minOf(windows.toLong(),(duration/cadence-1).coerceAtLeast(1L)).toInt()
            for(i in 0 until count){
                val start=((duration-cadence-1).toDouble()*(i+0.5)/count).toLong()
                summary.add(pixels(start),pixels(start+cadence),w,h)
            }
            return summary.finish().toList() to JSONObject().put("durationMs",duration).put("requestedPairs",count)
                .put("grid",JSONArray(listOf(w,h))).put("cadenceMs",cadence).put("scope","stratified decoded frame pairs; not full motion or identity")
        }finally{retriever.release()}
    }
    private fun geometry(file:java.io.File,signal:CancellationSignal):Pair<List<Double>,JSONObject>{
        // Existing independent E03 GLB reader validates active mesh structure.
        // Only complete triangle coverage contributes numerical facts; counts
        // are primitive-local/active-instance observations, not quality scores.
        require(file.length() in 1..Int.MAX_VALUE.toLong())
        NexusGeometryRetained.checkGlb(file,file.length(),signal::throwIfCanceled)
        val row=RandomAccessFile(file,"r").use{r->NexusGeometryTrialObservation.inspect(r.channel.map(FileChannel.MapMode.READ_ONLY,0,r.length()),
            signal::throwIfCanceled,r.length(),minOf(r.length(),NexusJournalWire.residentLimit(8).toLong()))}
        return NexusGeometryPreferenceObservation.vector(row) to JSONObject().put("observation",p.digest(row))
            .put("scope","complete observed triangle primitives, not artistic acceptance")
    }
    fun advance(c:Context,signal:CancellationSignal):Boolean{
        val sha=Queue(c).use{h->h.readableDatabase.rawQuery("SELECT sha FROM pending WHERE due<=? ORDER BY due,sha LIMIT 1",arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getString(0)else null}}?:return false
        val complete=try{observe(c,sha,signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();false}
        Queue(c).use{h->if(complete)h.writableDatabase.delete("pending","sha=?",arrayOf(sha))else h.writableDatabase.execSQL("UPDATE pending SET due=? WHERE sha=?",arrayOf<Any>(System.currentTimeMillis()+86400000L,sha))}
        return complete
    }
    private fun observe(c:Context,sha:String,signal:CancellationSignal):Boolean{
        signal.throwIfCanceled()
        val work=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha)?:return true
        val registry=NexusRegistry(c);val item=registry.find(sha)?:return false
        val b=bank(norm(work.domain),norm(item.mime))?:return true
        if(NexusPersonalUnderstanding.hasRepresentation(c,work,b.space,b.revision))return true
        if(!NexusPreferenceEvidence.studyAllowed(c,work,b.space,b.revision))return true
        // A signed already measured ordinary E03 output may now live only
        // in TeraBox. The independent exact current cloud source and compact
        // observation suffice; do not stage or measure that GLB again.
        if(b.space==GEOMETRY){
            val cached=NexusGeometryPreferenceObservation.cachedCloud(c,sha,item.length)
            if(cached!=null){
                signal.throwIfCanceled()
                val current=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)?:return false
                if(!current.domain.equals(work.domain,true)||!NexusPreferenceEvidence.studyAllowed(c,current,b.space,b.revision))return false
                if(!NexusGeometryPreferenceObservation.currentCloud(c,cached))return false
                val receipt=p.digest(JSONObject().put("sha256",sha).put("bytes",item.length).put("revision",b.revision)
                    .put("measuredSource",cached.observation).put("currentExactCloudSource",cached.pin)
                    .put("vectorSha256",p.digest(JSONArray(cached.values).toString())).put("ownerAppreciationInferred",false))
                NexusPersonalUnderstanding.recordRepresentation(c,current,NexusPersonalUnderstanding.Representation(b.space,b.revision,sha,cached.values,receipt),
                    "retained-geometry-preference:$sha:$receipt",System.currentTimeMillis())
                NexusPreferenceEvidence.markLibraryChanged(c,sha)
                return true
            }
        }
        if(!registry.localPresent(item))return false
        val source=registry.original(item)
        if(!NexusOriginalStore.matches(source,item.length,sha){signal.throwIfCanceled()})return false
        val (values,observation)=NexusPhoneBudget.exclusive(c,signal){if(b.space==VIDEO)video(source,signal)else geometry(source,signal)}
        signal.throwIfCanceled()
        val current=registry.find(sha)?:return false
        val descriptor=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha)?:return false
        require(descriptor.domain.equals(work.domain,true)&&current.length==item.length&&current.locationId==item.locationId&&registry.localPresent(current)&&
            NexusOriginalStore.matches(source,item.length,sha){signal.throwIfCanceled()})
        if(!NexusPreferenceEvidence.studyAllowed(c,descriptor,b.space,b.revision))return true
        require(values.all{it.isFinite()&&it in 0.0..1.0})
        val receipt=p.digest(observation.put("sha256",sha).put("bytes",item.length).put("sourceLocation",item.locationId).put("revision",b.revision).put("vectorSha256",p.digest(JSONArray(values).toString())))
        NexusPersonalUnderstanding.recordRepresentation(c,descriptor,NexusPersonalUnderstanding.Representation(b.space,b.revision,sha,values,receipt),
            "local-media-observation:$sha:${b.revision}:$receipt",System.currentTimeMillis())
        NexusPreferenceEvidence.markLibraryChanged(c,sha)
        return true
    }
}
