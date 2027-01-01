package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Binder
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Existing signed Control bridge adapts reviewed mutations to the one
 * Nexus-owned personal Knowledge authority. The journal stores delivery
 * state, not another learned preference model or copies of the Library. */
object NexusPreferenceBridge {
    const val CAPABILITIES="asterion.control.preference.v1.capabilities"
    private val p=NexusPreferencePeerContract
    internal val reads=setOf(p.SNAPSHOT,p.EVIDENCE,p.CALIBRATION,p.CALIBRATION_AGENDA,p.USAGE_AGENDA,
        p.OBJECTIVE_QUERY,p.MAINTENANCE_QUERY,p.UNKNOWN_SUBJECT_QUERY,p.IMPROVEMENT_QUERY,p.WORK_ASSESSMENT)
    internal val delivery=setOf(p.USAGE_RECEIPT,p.CALIBRATION_RECEIPT,p.IMPROVEMENT_RECEIPT)
    private val reviewed=p.operations-reads-delivery
    private fun short(op:String)=op.substringAfterLast('.')
    private fun check(c:Context,uid:Int){require(NexusControlCaller.check(c,uid)==NexusControlGrants.OWNER)}
    internal fun capabilities():JSONObject=JSONObject().put("schema",p.SCHEMA)
        .put("operations",JSONArray(p.operations.sorted().map{op->JSONObject().put("method",op)
            .put("access",when(op){in reads->"read";in delivery->"delivery";else->"reviewed"})}))
        .put("requestBytes",32*1024).put("responseBytes",p.RESPONSE_BYTES)
        .put("authority","Nexus").put("libraryGrant",false)
    @JvmStatic fun addReviewedActions(actions:JSONArray){
        for(op in reviewed.sorted())actions.put(JSONObject().put("name",op)
            .put("intent","preference."+short(op)).put("module","preferences"))
    }
    @JvmStatic fun handles(method:String)=method in reviewed
    private class Journal(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-control-preference-delivery.db",null,1){
        override fun onCreate(db:SQLiteDatabase){db.execSQL("""CREATE TABLE delivery(id TEXT PRIMARY KEY,method TEXT NOT NULL,
            digest TEXT NOT NULL,pending TEXT,result TEXT,created INTEGER NOT NULL) WITHOUT ROWID""")}
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unsupported preference delivery migration")
    }
    private data class Row(val method:String,val digest:String,val pending:String?,val result:String?)
    private fun row(db:SQLiteDatabase,id:String):Row?=db.rawQuery("SELECT method,digest,pending,result FROM delivery WHERE id=?",arrayOf(id)).use{
        if(!it.moveToFirst())null else Row(it.getString(0),it.getString(1),if(it.isNull(2))null else it.getString(2),if(it.isNull(3))null else it.getString(3))
    }
    private fun hash(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun event(id:String,suffix:String)=UUID.nameUUIDFromBytes("control-preference:$id:$suffix".toByteArray()).toString()
    private fun materialize(c:Context,method:String,id:String,raw:String):JSONObject{
        val command=JSONObject(raw)
        command.put("schema",p.SCHEMA).put("ownerConfirmed",true)
        if(method!=p.RETRACT&&!command.has("eventId"))command.put("eventId",event(id,"event"))
        if(method==p.OBJECTIVE_MUTATE){
            val action=command.getString("action")
            if(action=="create"){
                if(!command.has("objectiveId"))command.put("objectiveId",event(id,"objective"))
                if(!command.has("expectedRevision"))command.put("expectedRevision",0)
                val definition=command.getJSONObject("definition")
                if(!command.has("expectedAuthority")){
                    val observation=NexusPersistentIntent.query(c,NexusIntentContract.Query(definition.getString("kind"),null,0,1))
                    command.put("expectedAuthority",observation.getString("objectiveAuthority"))
                }
            }else require(command.has("objectiveId")&&command.has("expectedRevision")&&command.has("expectedAuthority"))
            return command
        }
        val state=NexusPersonalUnderstanding.authorityState(c)
        if(!command.has("expectedAuthority"))command.put("expectedAuthority",state.getString("knowledgeAuthority"))
        if(!command.has("expectedRevision"))command.put("expectedRevision",state.getLong("revision"))
        if(method!=p.RETRACT&&!command.has("observedAt"))command.put("observedAt",System.currentTimeMillis())
        if(method in setOf(p.STATEMENT,p.WORK_FEATURE_RATING)&&!command.has("ratingScale"))
            command.put("ratingScale",com.ailm.android.runtime.PersonalRating.SCHEMA)
        if(method in setOf(p.WORK_COMPARISON,p.WORK_FEATURE_RATING)&&!command.has("judgement"))command.put("judgement","personal-appreciation")
        if(method==p.RETRACT&&command.getString("eventId").startsWith("control:"))command.put("eventId",command.getString("eventId").removePrefix("control:"))
        if(method==p.CREATIVE_AMBITION&&!command.has("occasionId"))command.put("occasionId",event(id,"occasion"))
        return command
    }
    private fun envelope(method:String,id:String,ok:Boolean,status:String)=JSONObject().put("ok",ok).put("status",status)
        .put("request_id",id).put("action",method).put("package","com.asterion.nexus")
    private fun execute(c:Context,db:SQLiteDatabase,id:String,entry:Row):JSONObject{
        entry.result?.let{return JSONObject(it)}
        val command=checkNotNull(entry.pending)
        val result=try{NexusPreferencePeer.apply(c,entry.method,command)}
        catch(e:Exception){
            val reason=when(e.message){
                "PREFERENCE_REVISION_CONFLICT","OBJECTIVE_REVISION_CONFLICT"->"REVISION_CONFLICT"
                "PREFERENCE_AUTHORITY_CONFLICT","OBJECTIVE_AUTHORITY_CONFLICT"->"AUTHORITY_CONFLICT"
                else->if(e is IllegalArgumentException||e is org.json.JSONException)"INVALID_REQUEST" else "UNAVAILABLE_OR_INVALID"
            }
            // An uncertain non-conflict execution stays queryable with the
            // exact idempotent native event; never generate a new event.
            if(reason=="UNAVAILABLE_OR_INVALID")return envelope(entry.method,id,false,"outcome_unknown").put("reason",reason)
            val receipt=envelope(entry.method,id,false,"rejected").put("reason",reason)
            db.update("delivery",ContentValues().apply{put("result",receipt.toString());putNull("pending")},"id=?",arrayOf(id))
            return receipt
        }
        val receipt=envelope(entry.method,id,true,"completed")
            .put("preference_receipt",result).put("result_sha256",hash(result.toString()))
        require(receipt.toString().toByteArray(Charsets.UTF_8).size<=p.RESPONSE_BYTES){"Exact mutation receipt extent"}
        db.update("delivery",ContentValues().apply{put("result",receipt.toString());putNull("pending")},"id=?",arrayOf(id))
        return receipt
    }
    @JvmStatic @Synchronized fun submit(c:Context,uid:Int,method:String,id:String,raw:String):JSONObject{
        check(c,uid);require(method in reviewed&&raw.toByteArray(Charsets.UTF_8).size in 1..32*1024)
        val digest=hash(raw)
        val token=Binder.clearCallingIdentity()
        try{return Journal(c).use{journal->
            val db=journal.writableDatabase
            val existing=row(db,id)
            if(existing!=null){
                require(existing.method==method&&existing.digest==digest){"Conflicting exact preference delivery"}
                execute(c,db,id,existing)
            }else{
                val wire=materialize(c,method,id,raw).toString();p.parse(wire)
                db.insertOrThrow("delivery",null,ContentValues().apply{
                    put("id",id);put("method",method);put("digest",digest);put("pending",wire);put("created",System.currentTimeMillis())
                })
                execute(c,db,id,checkNotNull(row(db,id)))
            }
        }}finally{Binder.restoreCallingIdentity(token)}
    }
    /** Exact receiver-side admission probe for recovery of an already
     * reviewed delivery. Absence is explicit only after signed caller,
     * action and payload identity have been validated. A pending delivery
     * is safely resumed by its original deterministic materialized event. */
    @JvmStatic @Synchronized fun statusExact(c:Context,uid:Int,id:String,method:String,digest:String):JSONObject{
        check(c,uid);require(method in reviewed&&digest.matches(Regex("[a-f0-9]{64}")))
        val token=Binder.clearCallingIdentity()
        try{return Journal(c).use{journal->
            val db=journal.writableDatabase;val entry=row(db,id)
            if(entry==null)envelope(method,id,false,"not_found").put("preference_delivery_absent",true).put("payload_sha256",digest)
            else if(entry.method!=method||entry.digest!=digest)envelope(method,id,false,"request_id_collision")
            else execute(c,db,id,entry)
        }}finally{Binder.restoreCallingIdentity(token)}
    }
    @JvmStatic @Synchronized fun status(c:Context,uid:Int,id:String,cancel:Boolean):JSONObject?{
        if(runCatching{check(c,uid)}.isFailure)return null
        val token=Binder.clearCallingIdentity()
        try{return Journal(c).use{journal->
            val db=journal.writableDatabase;val entry=row(db,id)?:return@use null
            if(cancel)envelope(entry.method,id,false,"unsupported").put("reason","Retract the exact confirmed evidence instead")
            else execute(c,db,id,entry)
        }}finally{Binder.restoreCallingIdentity(token)}
    }
}
