package com.asterion.nexus

import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Read a retained compact Theme study through its already-open, signed
 * native revision. Never treat the profile's locator as acquired evidence:
 * each complete typed resource is read and checked against its signed row
 * descriptor before exposing any observations to the ordinary learner. */
internal object NexusThemeSurveyEvidence {
    private const val SCHEMA="asterion.theme-survey-evidence/1"
    private const val MARKER="themeSurveyEvidenceTransport"
    private val hex=Regex("[0-9a-f]{64}")

    fun reopen(native:NativePackage,data:JSONObject,signal:CancellationSignal):JSONObject{
        if(!data.has(MARKER))return data
        require(data.getString(MARKER)==SCHEMA)
        // Avoid copying the large rows a second time. Mutation is only of the
        // private query result, never of the signed Knowledge file.
        val original=rows(native,data.getJSONArray("originals"),"originals",signal)
        val survey=rows(native,data.getJSONArray("surveys"),"surveys",signal)
        signal.throwIfCanceled()
        return data.put("originals",original).put("surveys",survey)
    }

    fun rows(native:NativePackage,roster:JSONArray,role:String,signal:CancellationSignal):JSONArray{
        require(role in setOf("originals","surveys")&&roster.length()>0)
        val results=JSONArray()
        val seen=HashSet<String>()
        for(i in 0 until roster.length()){
            signal.throwIfCanceled()
            val entry=roster.getJSONObject(i)
            val source=entry.getString("sha256");val sha=entry.getString("rowSha256")
            val id=entry.getString("resource");val bytes=entry.getLong("bytes")
            require(entry.length()==6&&entry.getString("schema")==SCHEMA&&entry.getString("role")==role&&
                hex.matches(source)&&hex.matches(sha)&&seen.add(source)&&bytes>0L&&id.isNotBlank())
            val info=JSONObject(native.request(JSONObject().put("method","resourceInfo").put("id",id).toString()))
            require(info.getString("mime")=="application/json"&&info.getLong("size")==bytes&&info.getString("sha256")==sha){
                "Signed Theme row resource metadata changed"
            }
            // A processing window is not a roster limit: only one row and
            // one bounded native byte range are read at a time, admitted by
            // current Java heap before constructing its exact JSON value.
            if(bytes>NexusJournalWire.residentLimit(16).toLong())throw NexusResidentBudget.MemoryPressure()
            val raw=ByteArray(Math.toIntExact(bytes));var at=0
            val digest=MessageDigest.getInstance("SHA-256")
            while(at<raw.size){
                signal.throwIfCanceled()
                val end=(at.toLong()+(1L shl 20)).coerceAtMost(raw.size.toLong()).toInt()
                val block=native.range(id,at.toLong(),end.toLong())
                require(block.size==end-at){"Incomplete signed Theme row range"}
                digest.update(block);block.copyInto(raw,at);at=end
            }
            require(NexusCorpusProtocol.hex(digest.digest())==sha){"Signed Theme row bytes changed"}
            val text=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString()
            val parser=JSONTokener(text)
            val row=parser.nextValue() as? JSONObject?:error("Theme evidence row is not an object")
            require(parser.nextClean()=='\u0000'&&row.getString("sha256")==source&&row.optString("schema")!=SCHEMA){
                "Signed Theme evidence row source changed"
            }
            results.put(row)
        }
        return results
    }
}
