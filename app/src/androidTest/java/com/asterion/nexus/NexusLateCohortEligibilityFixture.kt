package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import org.json.JSONArray
import org.json.JSONObject

/** Actual SQLite threshold triggers and production eligibility admission.
 * No raster, recognizer, owner data or identity claim is needed for this
 * bookkeeping fixture; the independently measured native comparison is not run. */
internal object NexusLateCohortEligibilityFixture {
    fun verify(){
        val db=SQLiteDatabase.create(null)
        try{
            db.execSQL("CREATE TABLE nx_unknown_view(image INTEGER PRIMARY KEY,sha TEXT,proof TEXT,scope TEXT,raster TEXT,features TEXT,witness TEXT)")
            db.execSQL("CREATE TABLE nx_unknown_pair(id TEXT PRIMARY KEY,left_image INTEGER,right_image INTEGER)")
            db.execSQL("CREATE TABLE nx_unknown_pending(image INTEGER PRIMARY KEY,due INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE fusion_native_recognition_evidence(image_id INTEGER PRIMARY KEY,proof TEXT,edition TEXT,authority INTEGER,evidence TEXT)")
            db.execSQL("CREATE TABLE fusion_automation_state(image_id INTEGER PRIMARY KEY,state TEXT,organization_complete INTEGER)")
            NexusUnknownSubjectGroups.install(db)
            val r=NexusUnknownSubjectReconsideration
            r.install(db)
            val ref=CoreOwnerArtworkAnalysis.Ref("e".repeat(64),1)
            val roster=NexusCoreRecognitionNative.RecognitionRoster("b".repeat(64),"c".repeat(64),3)
            val scope=NexusCorpusProtocol.digest(ref.edition+":"+ref.authority+":"+roster.characters)
            db.execSQL("INSERT INTO nx_unknown_reconsider_cursor VALUES(1,?,'zz',1)",arrayOf(scope))
            fun evidence(id:Int,old:Boolean)=JSONObject().put("schema","nexus.core-native-recognition/1")
                .put("interpretation","grounded-interpretation").put("originalCharacter",true).put("filingTaxonomy",JSONObject())
                .put("recognitionRosterDigest",if(old)"a".repeat(64)else roster.full)
                .put("recognitionCharacterRosterDigest",if(old)"d".repeat(64)else roster.characters).put("fixture",id)
                .put("subjects",JSONArray().put(JSONObject().put("identity",JSONObject.NULL).put("status","unknown-under-calibrated-scope")
                    .put("members",JSONArray().put(JSONObject().put("pageScanComplete",true).put("status","unknown-under-calibrated-scope")
                        .put("openSetHypothesis",JSONObject().put("state","supported-no-known-match").put("candidateCoverageComplete",true).put("missingCandidateComparisons",0))))))
            fun group(name:String,id:Int,old:Boolean,complete:Boolean=true):String{
                val e=evidence(id,old);val proof=NexusCorpusProtocol.digest(e)
                db.execSQL("INSERT INTO nx_unknown_group(id,scope,anchor,anchor_proof) VALUES(?,?,?,?)",arrayOf(name,"old-group",id,proof))
                db.execSQL("INSERT INTO nx_unknown_view VALUES(?,?,?,?,?,?,?)",arrayOf(id,"sha$id",proof,"old-group","raster$id","[]","{}"))
                db.execSQL("INSERT INTO fusion_native_recognition_evidence VALUES(?,?,?,?,?)",arrayOf(id,proof,ref.edition,ref.authority,e.toString()))
                db.execSQL("INSERT INTO fusion_automation_state VALUES(?,?,?)",arrayOf(id,if(complete)"complete"else "review_pending",if(complete)1 else 0))
                return proof
            }
            fun member(group:String,id:Int,proof:String){
                db.execSQL("INSERT INTO nx_unknown_group_member VALUES(?,?,?,?,?,?,?,?)",arrayOf(id,group,"sha$id","raster$id",proof,null,1.0,-1.0))
            }
            fun count(table:String)=db.rawQuery("SELECT COUNT(*) FROM $table",null).use{it.moveToFirst();it.getInt(0)}
            val old=group("aa",1,true);member("aa",1,old);member("aa",2,"x");check(count("nx_unknown_group_eligible")==0)
            member("aa",3,"x");check(count("nx_unknown_group_eligible")==1)
            check(r.advanceEligibility(db,ref,scope,roster));check(count("nx_unknown_reconsider_pending")==1&&count("nx_unknown_group_eligible")==0)
            // A repeated threshold crossing after an independently completed
            // attempt may be visited for bookkeeping, but not requeued.
            db.execSQL("INSERT INTO nx_unknown_reconsider_attempt VALUES(?,?,?,?,?)",arrayOf(1,scope,old,"","attempted"))
            db.execSQL("DELETE FROM nx_unknown_reconsider_pending")
            db.execSQL("DELETE FROM nx_unknown_group_member WHERE image=3");member("aa",3,"x")
            check(r.advanceEligibility(db,ref,scope,roster));check(count("nx_unknown_reconsider_pending")==0)
            val current=group("bb",4,false);member("bb",4,current);member("bb",5,"x");member("bb",6,"x")
            check(r.advanceEligibility(db,ref,scope,roster));check(count("nx_unknown_reconsider_pending")==0)
            val withdrawn=group("cc",7,true);member("cc",7,withdrawn);member("cc",8,"x");member("cc",9,"x")
            db.execSQL("DELETE FROM nx_unknown_view WHERE image=7")
            check(count("nx_unknown_group_eligible")==0&&count("nx_unknown_reconsider_pending")==0)
            val held=group("dd",10,true,false);member("dd",10,held);member("dd",11,"x");member("dd",12,"x")
            check(!r.advanceEligibility(db,ref,scope,roster));check(count("nx_unknown_group_eligible")==1&&count("nx_unknown_reconsider_pending")==0)
            db.execSQL("UPDATE fusion_automation_state SET state='complete',organization_complete=1 WHERE image_id=10")
            db.execSQL("UPDATE nx_unknown_group_eligible SET due=0 WHERE group_id='dd'")
            check(r.advanceEligibility(db,ref,scope,roster));check(count("nx_unknown_reconsider_pending")==1)
            check(db.rawQuery("SELECT after_group,complete FROM nx_unknown_reconsider_cursor WHERE slot=1",null).use{it.moveToFirst();it.getString(0)=="zz"&&it.getInt(1)==1})
        }finally{db.close()}
    }
}
