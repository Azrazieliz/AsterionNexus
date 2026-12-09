package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** All comparisons are of retained source identities, not semantic
 * classification. A moved fs_id is updated; a removed location is not a
 * deletion of its original content or its other source identities. */
internal object NexusCatalogueDelta{
    private val P=NexusCorpusProtocol
    const val COLUMNS="asset_id,fs_id,path,bytes,md5,mime,revision,display_name,modified"
    fun stage(db:SQLiteDatabase){
        db.execSQL("CREATE TEMP TABLE nexus_capture_changed(asset_id TEXT PRIMARY KEY,fs_id INTEGER NOT NULL,path TEXT NOT NULL UNIQUE,bytes INTEGER NOT NULL,md5 TEXT NOT NULL,mime TEXT NOT NULL,revision TEXT NOT NULL,display_name TEXT NOT NULL,modified INTEGER NOT NULL)")
        db.execSQL("CREATE TEMP TABLE nexus_capture_removed(path TEXT PRIMARY KEY)")
    }
    fun drop(db:SQLiteDatabase){
        db.execSQL("DROP TABLE IF EXISTS temp.nexus_capture_changed")
        db.execSQL("DROP TABLE IF EXISTS temp.nexus_capture_removed")
    }
    fun materialize(db:SQLiteDatabase,id:String,baseline:String,expected:Long){
        P.require(expected in 0..1_000_000L,"RESOURCE","Catalogue population exceeds inventory budget")
        db.execSQL("""INSERT INTO inventory_entries(inventory_id,ordinal,$COLUMNS)
            SELECT ?,row_number() OVER (ORDER BY path COLLATE BINARY)-1,$COLUMNS FROM (
                SELECT $COLUMNS FROM inventory_entries old WHERE old.inventory_id=?
                AND NOT EXISTS(SELECT 1 FROM nexus_capture_removed d WHERE d.path=old.path)
                AND NOT EXISTS(SELECT 1 FROM nexus_capture_changed n WHERE n.asset_id=old.asset_id)
                AND NOT EXISTS(SELECT 1 FROM nexus_capture_changed n WHERE n.path=old.path)
                UNION ALL SELECT $COLUMNS FROM nexus_capture_changed
            )""",arrayOf(id,baseline))
        val count=db.rawQuery("SELECT COUNT(*) FROM inventory_entries WHERE inventory_id=?",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
        P.require(count==expected,"INTEGRITY","Catalogue delta population does not match the retained current catalogue")
    }
    fun counts(db:SQLiteDatabase,id:String,baseline:String):JSONObject{
        val changed="""n.revision<>o.revision OR n.path<>o.path OR n.display_name<>o.display_name OR n.mime<>o.mime"""
        var added=0L;var updated=0L;var unchanged=0L
        db.rawQuery("""SELECT COALESCE(SUM(CASE WHEN o.asset_id IS NULL THEN 1 ELSE 0 END),0),
            COALESCE(SUM(CASE WHEN o.asset_id IS NOT NULL AND ($changed) THEN 1 ELSE 0 END),0),
            COALESCE(SUM(CASE WHEN o.asset_id IS NOT NULL AND NOT ($changed) THEN 1 ELSE 0 END),0)
            FROM inventory_entries n LEFT JOIN inventory_entries o ON o.inventory_id=? AND o.asset_id=n.asset_id
            WHERE n.inventory_id=?""",arrayOf(baseline,id)).use{it.moveToFirst();added=it.getLong(0);updated=it.getLong(1);unchanged=it.getLong(2)}
        val removed=db.rawQuery("""SELECT COUNT(*) FROM inventory_entries o WHERE o.inventory_id=?
            AND NOT EXISTS(SELECT 1 FROM inventory_entries n WHERE n.inventory_id=? AND n.asset_id=o.asset_id)""",arrayOf(baseline,id)).use{it.moveToFirst();it.getLong(0)}
        val original=db.rawQuery("SELECT COUNT(*) FROM inventory_entries WHERE inventory_id=?",arrayOf(baseline)).use{it.moveToFirst();it.getLong(0)}
        val current=db.rawQuery("SELECT COUNT(*) FROM inventory_entries WHERE inventory_id=?",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
        P.require(original==removed+updated+unchanged&&current==added+updated+unchanged,"INTEGRITY","Catalogue delta conservation failed")
        return JSONObject().put("added",added).put("updated",updated).put("removed",removed).put("unchanged",unchanged)
    }
}
