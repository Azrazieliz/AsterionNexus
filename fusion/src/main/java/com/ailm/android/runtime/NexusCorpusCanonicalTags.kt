package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Historical receipt reader retained for recovery of earlier experimental
 * transactions. New canonical mutations are never routed into Fusion.
 */
class NexusCorpusCanonicalTags(private val helper:LocalDatabase){
    private fun prior(db:SQLiteDatabase,epoch:String,caller:String,key:String,digest:String):JSONObject?=
        db.rawQuery("SELECT mutation_digest,receipt_json FROM nexus_canonical_receipts WHERE authority_epoch=? AND caller=? AND mutation_key=?",
            arrayOf(epoch,caller,key)).use{
            if(!it.moveToFirst())null
            else if(it.getString(0)!=digest)base(key,digest,"conflict").put("reason","Idempotency key already binds different effects")
            else JSONObject(it.getString(1))
        }
    private fun base(key:String,digest:String,state:String)=JSONObject().put("idempotencyKey",key).put("mutationDigest",digest).put("state",state)
    fun status(epoch:String,caller:String,key:String,digest:String):JSONObject{
        val db=helper.readableDatabase
        val exists=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nexus_canonical_receipts'",null).use{it.moveToFirst()}
        return if(exists)prior(db,epoch,caller,key,digest)?:base(key,digest,"pending") else base(key,digest,"pending")
    }
}
