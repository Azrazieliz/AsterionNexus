package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** Artwork can reuse the byte-verified origin and containment already observed
 * by Nexus. These are source identities, not labels, authorship, canonical
 * character identification or a claim that two unrecognized works are unrelated.
 * Owner assertions take precedence. Actual registry derivative links and exact
 * byte identities still participate in the independent population audit. */
internal object NexusArtworkObservedEvidence {
    private val p=NexusCorpusProtocol
    private const val PREFIX="nexus.observed-image-source/1:"
    private val flags=Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
    private fun key(type:String,vararg fields:String):String?{
        val payload=JSONArray().put(type).also{a->fields.forEach{a.put(it)}}
        val result=PREFIX+Base64.encodeToString(p.utf8(payload.toString()),flags)
        return result.takeIf{it.length<=4096}
    }
    private fun decoded(value:String):JSONArray?=if(!value.startsWith(PREFIX)||value.length>4096)null else runCatching{
        JSONArray(Base64.decode(value.removePrefix(PREFIX),flags).toString(Charsets.UTF_8))
    }.getOrNull()
    private fun cloudFolder(path:String)=path.substringBeforeLast('/',"").ifBlank{"/"}
    internal fun master(origin:String):String?{
        if(!origin.startsWith("artwork/1/"))return null
        val parts=origin.split('/');val suffix=parts.lastOrNull()?:return null
        val sha=if(suffix in setOf("jpeg","webp","png","jpg"))parts.getOrNull(parts.size-2)else suffix
        return sha?.takeIf(p.sha::matches)
    }
    private fun origin(kind:String,account:String,origin:String):String?=when{
        kind=="nexus-artwork"->master(origin)?.let{key("master",it)}
        // A registered download's retained origin key is an actual acquisition
        // identity. Never interpret a filename as an artistic/character label.
        kind.startsWith("downloader/")&&origin.isNotBlank()->key("origin",kind,account,origin)
        else->null
    }
    private const val CLOUD="remote_locations r JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5 JOIN originals o ON o.sha256=r.sha256"
    fun get(db:SQLiteDatabase,sha:String):JSONObject?{
        require(p.sha.matches(sha))
        val works=linkedSetOf<String>();val groups=linkedSetOf<String>()
        db.rawQuery("SELECT l.source_kind,l.account_key,l.origin_key FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.sha256=? AND o.mime LIKE 'image/%' ORDER BY l.source_kind,l.account_key,l.origin_key",arrayOf(sha)).use{r->
            while(r.moveToNext())origin(r.getString(0),r.getString(1),r.getString(2))?.let{works.add(it);groups.add(it)}
        }
        db.rawQuery("SELECT r.account,r.fs_id,r.path FROM $CLOUD WHERE r.sha256=? AND o.mime LIKE 'image/%' AND r.remote_md5<>'' ORDER BY r.account,r.fs_id",arrayOf(sha)).use{r->
            while(r.moveToNext()){
                val account=r.getString(0);val path=r.getString(2)
                key("cloud-object",account,r.getLong(1).toString())?.let{works.add(it);groups.add(it)}
                // A folder is a conservative observed session/group. Works
                // sharing it will never be apportioned to different roles.
                key("cloud-folder",account,cloudFolder(path))?.let(groups::add)
            }
        }
        if(works.isEmpty()||groups.isEmpty()||groups.size>4096)return null
        return JSONObject().put("provenance",JSONObject().put("sourceWork",works.first()).put("basis","verified-registry-original-and-observed-source-identities")
            .put("claimsCanonicalTruth",false)).put("groups",JSONArray(groups.sorted()))
    }
    /** Reverse actual identities too, so a related source outside the initial
     * selected role can still connect observations instead of leaking across
     * the independent population split. */
    fun shas(db:SQLiteDatabase,value:String,block:(String)->Unit){
        val a=decoded(value)?:return
        when(a.optString(0)){
            "master"->if(a.length()==2&&p.sha.matches(a.optString(1))){
                db.rawQuery("SELECT l.sha256,l.origin_key FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.source_kind='nexus-artwork' AND o.mime LIKE 'image/%' AND l.origin_key LIKE ?",arrayOf("%"+a.getString(1)+"%")).use{r->
                    while(r.moveToNext())if(master(r.getString(1))==a.getString(1))block(r.getString(0))
                }
            }
            "origin"->if(a.length()==4&&a.getString(1).startsWith("downloader/")){
                db.rawQuery("SELECT l.sha256 FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.source_kind=? AND l.account_key=? AND l.origin_key=? AND o.mime LIKE 'image/%'",arrayOf(a.getString(1),a.getString(2),a.getString(3))).use{r->while(r.moveToNext())block(r.getString(0))}
            }
            "cloud-object"->if(a.length()==3)db.rawQuery("SELECT r.sha256 FROM $CLOUD WHERE r.account=? AND r.fs_id=? AND o.mime LIKE 'image/%' AND r.remote_md5<>''",arrayOf(a.getString(1),a.getString(2))).use{r->while(r.moveToNext())block(r.getString(0))}
            "cloud-folder"->if(a.length()==3){
                val path=a.getString(2);val prefix=if(path=="/")"/" else "$path/"
                db.rawQuery("SELECT r.sha256 FROM $CLOUD WHERE r.account=? AND o.mime LIKE 'image/%' AND r.remote_md5<>'' AND r.path>=? AND r.path<? AND substr(r.path,1,?)=? AND instr(substr(r.path,?),'/')=0",arrayOf(a.getString(1),prefix,prefix.dropLast(1)+"0",prefix.length.toString(),prefix,(prefix.length+1).toString())).use{r->while(r.moveToNext())block(r.getString(0))}
            }
        }
    }
    internal fun isObserved(value:String)=value.startsWith(PREFIX)
}
