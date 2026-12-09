package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** Reconstructs a new retained metadata observation without traversing
 * unchanged registry locations or modifying any historical inventory. */
internal object NexusRegistryInventoryDelta{
    private val P=NexusCorpusProtocol
    const val COLUMNS="asset_id,fs_id,path,bytes,md5,mime,revision,display_name,modified,registered_donor"
    fun stage(db:SQLiteDatabase){
        db.execSQL("CREATE TEMP TABLE registry_delta_touched(fs_id INTEGER PRIMARY KEY)")
        db.execSQL("CREATE TEMP TABLE registry_delta_present(asset_id TEXT NOT NULL UNIQUE,fs_id INTEGER PRIMARY KEY,path TEXT NOT NULL UNIQUE,bytes INTEGER NOT NULL,md5 TEXT NOT NULL,mime TEXT NOT NULL,revision TEXT NOT NULL,display_name TEXT NOT NULL,modified INTEGER NOT NULL,registered_donor TEXT NOT NULL)")
    }
    fun drop(db:SQLiteDatabase){
        db.execSQL("DROP TABLE IF EXISTS temp.registry_delta_present")
        db.execSQL("DROP TABLE IF EXISTS temp.registry_delta_touched")
    }
    fun touch(db:SQLiteDatabase,location:Long,e:NexusCorpusInventory.Entry?){
        P.require(location>0&&(e==null||e.fsId==location),"INTEGRITY","Invalid registry change location")
        db.execSQL("INSERT INTO registry_delta_touched VALUES(?)",arrayOf(location))
        if(e!=null)db.execSQL("INSERT INTO registry_delta_present VALUES(?,?,?,?,?,?,?,?,?,?)",
            arrayOf(e.id,e.fsId,e.path,e.bytes,e.md5,e.mime,e.revision,e.name,e.modified,e.registeredDonor))
    }
    fun materialize(db:SQLiteDatabase,id:String,baseline:String,priorCount:Long):JSONObject{
        val touchedOld=db.rawQuery("SELECT COUNT(*) FROM inventory_entries o JOIN registry_delta_touched t ON t.fs_id=o.fs_id WHERE o.inventory_id=?",arrayOf(baseline)).use{it.moveToFirst();it.getLong(0)}
        val present=db.rawQuery("SELECT COUNT(*) FROM registry_delta_present",null).use{it.moveToFirst();it.getLong(0)}
        val expected=priorCount-touchedOld+present
        P.require(expected in 0..1_000_000L,"RESOURCE","Registered inventory population exceeds budget")
        db.execSQL("""INSERT INTO inventory_entries(inventory_id,ordinal,$COLUMNS)
            SELECT ?,row_number() OVER (ORDER BY fs_id)-1,$COLUMNS FROM (
                SELECT $COLUMNS FROM inventory_entries o WHERE o.inventory_id=?
                AND NOT EXISTS(SELECT 1 FROM registry_delta_touched t WHERE t.fs_id=o.fs_id)
                UNION ALL SELECT $COLUMNS FROM registry_delta_present
            )""",arrayOf(id,baseline))
        val changed=COLUMNS.split(",").filter{it!="fs_id"}.joinToString(" OR "){"n.$it<>o.$it"}
        var added=0L;var updated=0L
        db.rawQuery("""SELECT COALESCE(SUM(CASE WHEN o.fs_id IS NULL THEN 1 ELSE 0 END),0),
            COALESCE(SUM(CASE WHEN o.fs_id IS NOT NULL AND ($changed) THEN 1 ELSE 0 END),0)
            FROM registry_delta_present n LEFT JOIN inventory_entries o ON o.inventory_id=? AND o.fs_id=n.fs_id""",arrayOf(baseline)).use{
            it.moveToFirst();added=it.getLong(0);updated=it.getLong(1)
        }
        val removed=touchedOld-(present-added)
        val unchanged=priorCount-removed-updated
        val actual=db.rawQuery("SELECT COUNT(*) FROM inventory_entries WHERE inventory_id=?",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
        P.require(removed>=0&&unchanged>=0&&actual==expected&&actual==added+updated+unchanged,"INTEGRITY","Registered inventory delta conservation failed")
        return JSONObject().put("population",actual).put("added",added).put("updated",updated).put("removed",removed).put("unchanged",unchanged)
    }
}
