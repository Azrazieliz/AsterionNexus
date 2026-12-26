package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A learned original goal is part of the production seed/journal identity.
 * Keep the exact completed selection before any PCM is produced, so resource
 * changes or interruption cannot silently plan a different arrangement. */
internal object NexusSoundGoalPin {
    const val POLICY="asterion.sound-acquired-acoustic-goal/1"
    private const val SCHEMA="nexus.sound-acoustic-goal-pin/1"
    private val p=NexusCorpusProtocol
    @Synchronized fun obtain(c:Context,basis:String,revision:String,route:JSONObject?,count:Int,capacity:Int,
                             signal:CancellationSignal,construct:(List<String>)->JSONObject):JSONObject {
        require(p.sha.matches(basis)&&p.sha.matches(revision)&&count>0&&capacity>2)
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-sound-goal-plans")
        require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        val path=File(root,basis+".signed");require(path.canonicalFile==path)
        val file=AtomicFile(path);val routeDigest=route?.let(p::digest).orEmpty()
        fun verify(row:JSONObject):JSONObject{
            require(row.getString("schema")==SCHEMA&&row.getString("basis")==basis&&row.getString("revision")==revision&&row.getString("route")==routeDigest)
            val goals=row.getJSONArray("goals");require(goals.length()==count)
            for(i in 0 until count){
                val goal=goals.getJSONObject(i)
                require(goal.getString("revision")==revision&&goal.getString("policy")==POLICY&&!goal.getBoolean("claimsObservedFuture")&&!goal.getBoolean("independentMusicalQualityAccepted")&&
                    goal.getString("goal").isNotBlank()&&p.utf8(goal.getString("goal")).size+2<=capacity&&goal.getDouble("scoreNll").isFinite())
            }
            return row
        }
        NexusPhoneReview.load(file)?.let{return verify(it)}
        val values=JSONArray();val previous=ArrayList<String>()
        repeat(count){
            signal.throwIfCanceled()
            val goal=construct(previous.toList());values.put(goal);previous+=goal.getString("goal")
        }
        val row=verify(JSONObject().put("schema",SCHEMA).put("basis",basis).put("revision",revision).put("route",routeDigest).put("goals",values))
        signal.throwIfCanceled();NexusPhoneReview.save(file,row);return row
    }
}
