package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** Device document IDs are opaque. The actual observed parent-child
 * membership, not string path prefix, determines a retained subtree.
 * This is a local metadata lineage, not an Android provider change token. */
internal object NexusDeviceInventoryDelta{
    private val P=NexusCorpusProtocol
    const val COLUMNS="asset_id,fs_id,path,bytes,md5,mime,revision,display_name,modified,registered_donor"
    fun install(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE device_layout(inventory_id TEXT PRIMARY KEY REFERENCES inventory(id) ON DELETE CASCADE,root TEXT NOT NULL,baseline TEXT NOT NULL DEFAULT '',target TEXT NOT NULL,complete INTEGER NOT NULL DEFAULT 0,baseline_count INTEGER NOT NULL DEFAULT 0,added INTEGER,updated INTEGER,removed INTEGER,unchanged INTEGER)")
        db.execSQL("CREATE TABLE device_members(inventory_id TEXT NOT NULL REFERENCES inventory(id) ON DELETE CASCADE,child TEXT NOT NULL,parent TEXT NOT NULL,directory INTEGER NOT NULL CHECK(directory IN (0,1)),PRIMARY KEY(inventory_id,child),CHECK(child<>parent))")
        db.execSQL("CREATE INDEX device_members_parent ON device_members(inventory_id,parent,child)")
    }
    fun begin(db:SQLiteDatabase,id:String,root:String){
        db.execSQL("INSERT INTO device_layout(inventory_id,root,target) VALUES(?,?,?)",arrayOf(id,root,root))
    }
    fun member(db:SQLiteDatabase,id:String,parent:String,child:String,directory:Boolean){
        val root=db.rawQuery("SELECT root FROM device_layout WHERE inventory_id=?",arrayOf(id)).use{if(it.moveToFirst())it.getString(0)else null}?:return
        P.require(child!=root&&child!=parent,"STALE","Device provider returned a cyclic directory")
        P.require(db.rawQuery("SELECT 1 FROM device_members WHERE inventory_id=? AND child=?",arrayOf(id,child)).use{!it.moveToFirst()},
            "STALE","Repeated or multiply linked document; observe its common ancestor")
        db.execSQL("INSERT INTO device_members VALUES(?,?,?,?)",arrayOf(id,child,parent,if(directory)1 else 0))
    }
    fun root(db:SQLiteDatabase,id:String):String?=db.rawQuery("SELECT root FROM device_layout WHERE inventory_id=? AND complete=1",arrayOf(id)).use{
        if(it.moveToFirst())it.getString(0)else null
    }
    fun targetKnown(db:SQLiteDatabase,id:String,target:String,root:String):Boolean=
        target==root||db.rawQuery("SELECT 1 FROM device_members WHERE inventory_id=? AND child=? AND directory=1",arrayOf(id,target)).use{it.moveToFirst()}
    fun matchesRequest(db:SQLiteDatabase,id:String,baseline:String,target:String):Boolean=
        db.rawQuery("SELECT 1 FROM device_layout WHERE inventory_id=? AND baseline=? AND target=?",arrayOf(id,baseline,target)).use{it.moveToFirst()}
    /** Caller holds the exact journal transaction and authorizes both
     * historical source and current target. Copy only unaffected rows. */
    fun seed(db:SQLiteDatabase,id:String,baseline:String,target:String,priorCount:Long):Long{
        val root=root(db,baseline)?:throw NexusCorpusProtocol.Denied("STALE","A complete directory-membership baseline is required")
        P.require(targetKnown(db,baseline,target,root),"STALE","Folder was not in retained baseline; observe its known parent")
        db.execSQL("CREATE TEMP TABLE device_refresh_descendants(id TEXT PRIMARY KEY)")
        try{
            db.execSQL("""INSERT INTO device_refresh_descendants
                WITH RECURSIVE subtree(id) AS (
                    SELECT child FROM device_members WHERE inventory_id=? AND parent=?
                    UNION SELECT m.child FROM device_members m JOIN subtree t ON m.parent=t.id WHERE m.inventory_id=?
                ) SELECT id FROM subtree""",arrayOf(baseline,target,baseline))
            db.execSQL("INSERT INTO device_layout(inventory_id,root,baseline,target,baseline_count) VALUES(?,?,?,?,?)",arrayOf(id,root,baseline,target,priorCount))
            db.execSQL("""INSERT INTO inventory_entries(inventory_id,ordinal,$COLUMNS)
                SELECT ?,row_number() OVER (ORDER BY ordinal)-1,$COLUMNS FROM inventory_entries o
                WHERE o.inventory_id=? AND NOT EXISTS(SELECT 1 FROM device_refresh_descendants d WHERE d.id=o.path)""",arrayOf(id,baseline))
            db.execSQL("""INSERT INTO device_members(inventory_id,child,parent,directory)
                SELECT ?,child,parent,directory FROM device_members m WHERE m.inventory_id=?
                AND NOT EXISTS(SELECT 1 FROM device_refresh_descendants d WHERE d.id=m.child)""",arrayOf(id,baseline))
            db.execSQL("""INSERT INTO folders(inventory_id,path,page,complete,boundary)
                SELECT ?,path,page,1,boundary FROM folders f WHERE f.inventory_id=? AND f.path<>?
                AND NOT EXISTS(SELECT 1 FROM device_refresh_descendants d WHERE d.id=f.path)""",arrayOf(id,baseline,target))
            db.execSQL("INSERT INTO folders(inventory_id,path) VALUES(?,?)",arrayOf(id,target))
            val copied=db.rawQuery("SELECT COUNT(*) FROM inventory_entries WHERE inventory_id=?",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
            val omitted=db.rawQuery("SELECT COUNT(*) FROM device_members m JOIN device_refresh_descendants d ON d.id=m.child WHERE m.inventory_id=? AND m.directory=0",arrayOf(baseline)).use{it.moveToFirst();it.getLong(0)}
            P.require(copied+omitted==priorCount,"INTEGRITY","Device subtree baseline population differs")
            return copied
        }finally{db.execSQL("DROP TABLE IF EXISTS temp.device_refresh_descendants")}
    }
    /** Verify exact local membership and calculate observed differences.
     * Removals apply only to this observation; never delete provider files. */
    fun complete(db:SQLiteDatabase,id:String,count:Long){
        val info=db.rawQuery("SELECT baseline,baseline_count FROM device_layout WHERE inventory_id=?",arrayOf(id)).use{
            if(it.moveToFirst())it.getString(0) to it.getLong(1)else null
        }?:return
        val files=db.rawQuery("SELECT COUNT(*) FROM device_members WHERE inventory_id=? AND directory=0",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
        val dirs=db.rawQuery("SELECT COUNT(*) FROM device_members WHERE inventory_id=? AND directory=1",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
        val folders=db.rawQuery("SELECT COUNT(*) FROM folders WHERE inventory_id=? AND complete=1",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
        val mismatch=db.rawQuery("""SELECT 1 FROM inventory_entries e LEFT JOIN device_members m ON m.inventory_id=e.inventory_id AND m.child=e.path AND m.directory=0
            WHERE e.inventory_id=? AND m.child IS NULL LIMIT 1""",arrayOf(id)).use{it.moveToFirst()}
        P.require(files==count&&folders==dirs+1&&!mismatch,"INTEGRITY","Retained device directory membership is incomplete")
        if(info.first.isNotEmpty()){
            // A baseline cannot be silently cancelled before delta closure.
            P.require(root(db,info.first)!=null,"STALE","Retained device baseline unavailable")
            val changed=COLUMNS.split(",").filter{it!="asset_id"}.joinToString(" OR "){"n.$it<>o.$it"}+" OR nm.parent<>om.parent"
            val counts=db.rawQuery("""SELECT
                COALESCE(SUM(CASE WHEN o.asset_id IS NULL THEN 1 ELSE 0 END),0),
                COALESCE(SUM(CASE WHEN o.asset_id IS NOT NULL AND ($changed) THEN 1 ELSE 0 END),0),
                COALESCE(SUM(CASE WHEN o.asset_id IS NOT NULL AND NOT ($changed) THEN 1 ELSE 0 END),0)
                FROM inventory_entries n LEFT JOIN inventory_entries o ON o.inventory_id=? AND o.asset_id=n.asset_id
                JOIN device_members nm ON nm.inventory_id=n.inventory_id AND nm.child=n.path
                LEFT JOIN device_members om ON om.inventory_id=o.inventory_id AND om.child=o.path
                WHERE n.inventory_id=?""",arrayOf(info.first,id)).use{
                it.moveToFirst();longArrayOf(it.getLong(0),it.getLong(1),it.getLong(2))
            }
            val removed=info.second-counts[1]-counts[2]
            P.require(removed>=0&&count==counts.sum(),"INTEGRITY","Device delta population conservation failed")
            db.execSQL("UPDATE device_layout SET complete=1,added=?,updated=?,removed=?,unchanged=? WHERE inventory_id=?",arrayOf(counts[0],counts[1],removed,counts[2],id))
        }else db.execSQL("UPDATE device_layout SET complete=1 WHERE inventory_id=?",arrayOf(id))
    }
    fun report(db:SQLiteDatabase,id:String):JSONObject?=db.rawQuery("SELECT root,baseline,target,complete,baseline_count,added,updated,removed,unchanged FROM device_layout WHERE inventory_id=?",arrayOf(id)).use{
        if(!it.moveToFirst())null else {
            val root=it.getString(0);val baseline=it.getString(1);val target=it.getString(2)
            val direct=NexusDeviceDirectoryDelta.report(db,id)
            JSONObject().put("method",if(direct!=null)"device-direct-directory-delta" else if(baseline.isEmpty())"device-full-traversal" else "device-targeted-subtree")
                .put("rootDocumentId",root).put("baselineInventoryId",baseline.takeIf{it.isNotEmpty()}?:JSONObject.NULL)
                .put("observedSubtreeDocumentId",target).put("complete",it.getInt(3)==1)
                .put("untouchedMetadataReobserved",direct==null&&(baseline.isEmpty()||root==target))
                .put("directDirectoryObservation",direct?:JSONObject.NULL)
                .put("providerAtomicRevision",false).put("baselinePopulation",if(baseline.isEmpty())JSONObject.NULL else it.getLong(4))
                .apply{if(!it.isNull(5))put("delta",JSONObject().put("added",it.getLong(5)).put("updated",it.getLong(6)).put("removed",it.getLong(7)).put("unchanged",it.getLong(8)))}
        }
    }
}
