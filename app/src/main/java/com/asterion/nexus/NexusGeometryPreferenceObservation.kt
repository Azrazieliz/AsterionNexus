package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.ln1p

/** Compatible exact independent structural geometry readbacks, never mesh
 * bytes, character identity, technical acceptance or owner appreciation.
 * Only ordinary verified published E03 results can reuse these receipts.
 * No sealed/development trial, private lab exercise, metadata-only card or
 * preview is an independently observed Library geometry specimen. */
internal object NexusGeometryPreferenceObservation {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.geometry-preference-observation/1"
    data class Cached(val sha:String,val bytes:Long,val values:List<Double>,val observation:String,val pin:String)
    internal fun vector(row:JSONObject):List<Double>{
        require(row.getString("schema")=="nexus.geometry-trial-observation/2"&&row.getBoolean("independentStructuralReadback")&&
            row.getLong("unmeasuredPrimitives")==0L)
        val parts=row.getLong("trianglePrimitives");val triangles=row.getLong("triangles");val vertices=row.getLong("vertices")
        require(parts>0&&vertices>0&&triangles>0&&triangles==row.getLong("measuredTriangles"))
        fun count(n:Long):Double{require(n>=0);return ln1p(n.toDouble())/ln1p(Long.MAX_VALUE.toDouble())}
        fun ratio(key:String)=row.getLong(key).also{require(it in 0..parts)}.toDouble()/parts
        return listOf(count(vertices),count(triangles),count(parts),count(row.getLong("materials")),count(row.getLong("embeddedImages")),
            ratio("uvPrimitives"),ratio("riggedPrimitives"),ratio("materialPrimitives"),
            row.getLong("zeroAreaTriangles").also{require(it in 0..triangles)}.toDouble()/triangles).also{
            require(it.all{v->v.isFinite()&&v in 0.0..1.0})
        }
    }
    private fun signedFile(c:Context,sha:String,bytes:Long):AtomicFile{
        require(p.sha.matches(sha)&&bytes>0)
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-retained-geometry-preference")
        require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        return AtomicFile(File(root,p.digest("$SCHEMA/$sha/$bytes")+".signed"))
    }
    fun retain(c:Context,sha:String,bytes:Long,actual:JSONObject){
        require(actual.getString("outputSha256")==sha)
        val values=vector(actual)
        val record=JSONObject().put("schema",SCHEMA).put("sourceSha256",sha).put("sourceBytes",bytes)
            .put("observer","nexus.geometry-trial-observation/2").put("measurement",p.digest(actual))
            .put("observedFacts",JSONArray(values)).put("ordinaryGeneratedOutput",true).put("ownerAccepted",false)
        val file=signedFile(c,sha,bytes)
        val prior=NexusPhoneReview.load(file)
        if(prior==null||!p.same(prior,record))NexusPhoneReview.save(file,record)
    }
    private fun exactPin(c:Context,sha:String,bytes:Long):String?{
        val registry=NexusRegistry(c)
        if(registry.isPublicationStaging(sha))return null
        val rows=registry.retainedResultIndex().use{h->h.readableDatabase.rawQuery(
            """SELECT account,fs_id,path,remote_md5 FROM remote_locations WHERE sha256=? AND bytes=? AND verified_at>0
                AND EXISTS(SELECT 1 FROM locations l WHERE l.sha256=? AND l.source_kind='nexus-geometry')
                ORDER BY account,fs_id""",arrayOf(sha,bytes.toString(),sha)).use{q->
                buildList{while(q.moveToNext())add(listOf(q.getString(0),q.getLong(1).toString(),q.getString(2),q.getString(3)))}
            }}
        for(row in rows){
            val account=row[0];val id=row[1].toLong();val path=row[2];val md5=row[3]
            if(!FgTeraboxClient.scopeActive(c,account)||!md5.matches(Regex("[0-9a-f]{32}")))continue
            val selected=FgTeraboxSearchIndex.currentExactObjectLocation(c,account,id,bytes,md5)?:continue
            if(selected.path!=path)continue
            val item=NexusCloudIdentity.verifiedRegistration(c,NexusCloudOperations.Remote(account,id,path,bytes,md5))?:continue
            if(item.sha256!=sha||item.length!=bytes||item.mime!=NexusGeometryRetained.MIME)continue
            return p.digest(JSONObject().put("account",account).put("id",id).put("path",path).put("bytes",bytes)
                .put("modified",selected.modified).put("md5",md5).put("sha256",sha))
        }
        return null
    }
    fun cachedCloud(c:Context,sha:String,bytes:Long):Cached?{
        val pin=exactPin(c,sha,bytes)?:return null
        val compact=NexusPhoneReview.load(signedFile(c,sha,bytes))
        if(compact!=null){
            require(compact.getString("schema")==SCHEMA&&compact.getString("sourceSha256")==sha&&compact.getLong("sourceBytes")==bytes&&
                compact.getString("observer")=="nexus.geometry-trial-observation/2"&&compact.getBoolean("ordinaryGeneratedOutput")&&!compact.getBoolean("ownerAccepted"))
            val digest=compact.getString("measurement");require(p.sha.matches(digest))
            val values=compact.getJSONArray("observedFacts");require(values.length()==9)
            return Cached(sha,bytes,List(9){values.getDouble(it).also{v->require(v.isFinite()&&v in 0.0..1.0)}},digest,pin)
        }
        // Historical independently read own E03 outputs used this signed
        // observation cache. The exact ordinary generated-output membership
        // above excludes authored lab-only exercises. No training or sealed
        // trial cache is consumed as preference evidence.
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-geometry-lab-observations")
        if(!root.isDirectory||root.canonicalFile!=root)return null
        val prior=NexusPhoneReview.load(AtomicFile(File(root,p.digest("geometry-observation/2/$sha/$bytes")+".signed")))?:return null
        require(prior.getString("sourceSha256")==sha&&prior.getLong("sourceBytes")==bytes&&
            prior.getString("observer")=="nexus.geometry-trial-observation/2")
        val actual=prior.getJSONObject("observation")
        return Cached(sha,bytes,vector(actual),p.digest(actual),pin)
    }
    fun currentCloud(c:Context,receipt:Cached)=exactPin(c,receipt.sha,receipt.bytes)==receipt.pin
}
