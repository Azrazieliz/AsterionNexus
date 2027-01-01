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
    private const val SCHEMA="nexus.sound-acoustic-goal-pin/2"
    private const val OLD_SCHEMA="nexus.sound-acoustic-goal-pin/1"
    private val p=NexusCorpusProtocol
    fun has(c:Context,basis:String):Boolean{
        require(p.sha.matches(basis))
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-sound-goal-plans")
        val file=File(root,basis+".signed")
        require(file.canonicalFile==file)
        return file.isFile||File(file.path+".bak").isFile
    }
    @Synchronized fun obtain(c:Context,basis:String,revision:String,route:JSONObject?,count:Int,capacity:Int,
                             signal:CancellationSignal,samplingSeed:String?=null,learnedReturn:Boolean=false,directionMemory:Boolean=false,construct:(List<String>)->JSONObject):JSONObject {
        require(p.sha.matches(basis)&&p.sha.matches(revision)&&count>0&&capacity>2)
        require(samplingSeed==null||p.sha.matches(samplingSeed))
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-sound-goal-plans")
        require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        val path=File(root,basis+".signed");require(path.canonicalFile==path)
        val file=AtomicFile(path);val routeDigest=route?.let(p::digest).orEmpty()
        fun verify(row:JSONObject):JSONObject{
            val schema=row.getString("schema")
            require(schema in setOf(SCHEMA,OLD_SCHEMA)&&row.getString("basis")==basis&&row.getString("revision")==revision&&row.getString("route")==routeDigest)
            val goals=row.getJSONArray("goals")
            require(if(schema==OLD_SCHEMA)goals.length()==count else row.getInt("expectedCount")==count&&goals.length()<=count)
            val prior=ArrayList<String>()
            for(i in 0 until goals.length()){
                val goal=goals.getJSONObject(i)
                require(goal.getString("revision")==revision&&goal.getString("policy")==POLICY&&!goal.getBoolean("claimsObservedFuture")&&!goal.getBoolean("independentMusicalQualityAccepted")&&
                    goal.getString("goal").isNotBlank()&&p.utf8(goal.getString("goal")).size+2<=capacity&&goal.getDouble("scoreNll").isFinite())
                if(samplingSeed!=null){
                    val draw=goal.getJSONObject("goalSampling")
                    require(draw.length()==3&&draw.getString("policy")=="asterion.sound-seeded-acquired-goal/1"&&
                        draw.getString("seed")==samplingSeed&&draw.getInt("section")==i)
                }else require(!goal.has("goalSampling"))
                if(directionMemory){
                    val memory=goal.getJSONObject("goalFormMemory")
                    require(memory.getString("policy")=="asterion.sound-original-direction-memory/1"&&
                        !memory.getBoolean("usesSourceMusic")&&memory.getBoolean("predictsOwnDirectionOnly")&&
                        !memory.getBoolean("independentMusicalQualityAccepted")&&
                        memory.getLong("observedTransitions") in 0L..maxOf(0L,i.toLong()-1L))
                }else require(!goal.has("goalFormMemory"))
                if(learnedReturn)NexusSoundOriginalReturn.selected(goal,prior)
                else require(!goal.has("originalReturn"))
                prior+=goal.getString("goal")
            }
            return row
        }
        val retained=NexusPhoneReview.load(file)?.let(::verify)
        if(retained!=null&&retained.getJSONArray("goals").length()==count)return retained
        val values=retained?.getJSONArray("goals")?:JSONArray()
        val previous=ArrayList<String>();for(i in 0 until values.length())previous+=values.getJSONObject(i).getString("goal")
        val row=JSONObject().put("schema",SCHEMA).put("basis",basis).put("revision",revision).put("route",routeDigest).put("expectedCount",count).put("goals",values)
        while(values.length()<count){
            signal.throwIfCanceled()
            val goal=construct(previous.toList());values.put(goal);previous+=goal.getString("goal")
            verify(row);signal.throwIfCanceled();NexusPhoneReview.save(file,row)
        }
        return verify(row)
    }
}
