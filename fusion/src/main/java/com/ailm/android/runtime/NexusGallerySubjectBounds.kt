package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.zip.InflaterInputStream

/** Existing original-bound spatial support only. No model initialization,
 * original retrieval, new inference, identity assignment or owner evidence. */
object NexusGallerySubjectBounds {
    data class Bounds(val left:Double,val top:Double,val right:Double,val bottom:Double,
                      val sourceAspect:Double,val prominence:Double)

    internal fun retained(db:SQLiteDatabase,imageId:Int,sourceUri:String,size:Long,modified:Long,checksum:String):List<Bounds> {
        val original=db.rawQuery("""SELECT f.sha256 FROM images i
            JOIN fusion_image_fingerprints f ON f.image_id=i.image_id
            JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
            WHERE i.image_id=? AND i.uri=? AND i.active=1 AND i.size_bytes=?
              AND COALESCE(i.modified_at_ms,i.last_modified_ms,0)=? AND b.checksum=?
              AND (${FusionArtworkOrder.currentFingerprint}) AND (${NexusArtworkCatalogStore.ELIGIBLE_SCOPE})
        """.trimIndent(),arrayOf(imageId.toString(),sourceUri,size.toString(),modified.toString(),checksum)).use{
            if(it.moveToFirst())it.getString(0) else null
        }?.takeIf{it.matches(Regex("[a-f0-9]{64}"))}?:return emptyList()
        // Region teaching retains its actual, source-bound pixel support.
        // Old unbound profile rectangles may belong to a prior revision;
        // never use them as if they were current geometry.
        val boxes=db.rawQuery("SELECT metadata_json FROM fusion_image_profiles WHERE image_id=? AND source_uri=?",
            arrayOf(imageId.toString(),sourceUri)).use{r->
            if(!r.moveToFirst())emptyList() else try{profileBounds(JSONObject(r.getString(0)),original)}catch(_:Exception){emptyList()}
        }
        if(boxes.isNotEmpty())return boxes
        val reviewed=db.rawQuery("""SELECT DISTINCT source_support_json FROM fusion_e08_region_teaching
            WHERE source_sha=? AND scope='subject' AND positive=1 AND source_support_json<>'null'
        """.trimIndent(),arrayOf(original)).use{r->
            buildList{
                while(r.moveToNext()){
                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Banner cancelled")
                    try{reviewedBounds(JSONObject(r.getString(0)),original)?.let(::add)}
                    catch(cancelled:java.io.InterruptedIOException){throw cancelled}
                    catch(_:Exception){/* malformed retained support is not geometry */}
                }
            }.distinct()
        }
        // Whole detected subjects are preferred. Independently reviewed
        // regions remain meaningful when no whole-body bound is available.
        return reviewed
    }

    private fun profileBounds(p:JSONObject,sha:String):List<Bounds>{
        if(p.optString("native_subject_region_source_sha")!=sha||
            p.optString("native_subject_region_source")!="verified_person_onnx")return emptyList()
        val extent=p.optJSONArray("native_subject_region_extent")?.takeIf{it.length()==2}?:return emptyList()
        val w=extent.getInt(0);val h=extent.getInt(1);if(w<=0||h<=0)return emptyList()
        val boxes=p.optJSONArray("native_subject_regions")?:return emptyList()
        return buildList{
            for(i in 0 until boxes.length()){
                val row=boxes.optJSONObject(i)?:continue
                val b=row.optJSONArray("bbox")?.takeIf{it.length()==4}?:continue
                val x0=b.getDouble(0);val y0=b.getDouble(1);val x1=b.getDouble(2);val y1=b.getDouble(3)
                if(!listOf(x0,y0,x1,y1).all(Double::isFinite)||x0<0||y0<0||x1>w||y1>h||x1<=x0||y1<=y0)continue
                if(row.optDouble("detection_confidence",0.0)<=0)continue
                add(Bounds(x0/w,y0/h,x1/w,y1/h,w.toDouble()/h,(x1-x0)*(y1-y0)/(w.toDouble()*h)))
            }
        }
    }

    /** Streaming checked half-open runs: bounds are normalized relative to
     * the actual source extent, never inferred from an unverified tag. */
    internal fun reviewedBounds(s:JSONObject,sha:String):Bounds? {
        if(s.optString("schema")!="nexus.reviewed-source-region/1"||
            s.optString("encoding")!="zlib-delta-varint-half-open-runs/1"||
            s.optString("sourceSha256")!=sha||!s.optBoolean("actualOriginalSupport")||
            s.optBoolean("claimsCanonicalTruth",true))return null
        val extent=s.getJSONArray("sourceExtent");require(extent.length()==2)
        val h=extent.getLong(0);val w=extent.getLong(1);require(h>0&&w>0)
        val area=Math.multiplyExact(h,w)
        val count=s.getLong("sourcePixelCount");val runs=s.getLong("runCount")
        require(count in 1..area&&runs in 1..count)
        val wire=s.getString("runsZlibHex")
        require(wire.isNotBlank()&&wire.length%2==0&&wire.all{it in "0123456789abcdef"})
        val compressed=ByteArray(wire.length/2){i->((wire[2*i].digitToInt(16) shl 4) or wire[2*i+1].digitToInt(16)).toByte()}
        val digest=MessageDigest.getInstance("SHA-256")
        var previous=0L;var observed=0L;var left=w;var top=h;var right=0L;var bottom=0L
        InflaterInputStream(ByteArrayInputStream(compressed)).use{input->
            fun number():Long{
                var n=0L
                for(i in 0..8){
                    val k=input.read();require(k>=0);digest.update(k.toByte())
                    val payload=k and 127;n=n or (payload.toLong() shl (i*7))
                    if(k and 128==0){require(i==0||payload!=0);return n}
                }
                error("Original support coordinate overflow")
            }
            var i=0L
            while(i<runs){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Banner cancelled")
                val start=Math.addExact(previous,number());val length=number()
                val end=Math.addExact(start,length);require(length>0&&end<=area)
                val firstRow=start/w;val lastRow=(end-1)/w
                top=minOf(top,firstRow);bottom=maxOf(bottom,lastRow+1)
                if(firstRow==lastRow){left=minOf(left,start%w);right=maxOf(right,(end-1)%w+1)}
                else{left=0;right=w}
                observed=Math.addExact(observed,length);require(observed<=count)
                previous=end;i++
            }
            require(input.read()==-1&&observed==count&&digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==s.getString("runDigest"))
        }
        require(right>left&&bottom>top)
        return Bounds(left.toDouble()/w,top.toDouble()/h,right.toDouble()/w,bottom.toDouble()/h,w.toDouble()/h,count.toDouble()/area)
    }
}
