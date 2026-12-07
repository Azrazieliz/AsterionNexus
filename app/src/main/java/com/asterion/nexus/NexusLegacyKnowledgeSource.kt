package com.asterion.nexus

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lossless, read-only canonical migration inputs. Imported Knowledge and
 * the Fusion projection are distinct historical sources, NOT two authorities
 * to merge here. No semantic interpretation, ID allocation, or writes.
 * Image-scoped records remain separately collection-authorized.
 */
internal object NexusLegacyKnowledgeSource {
    private val P=NexusCorpusProtocol
    private val fusionTables=listOf(
        "fusion_schema_history","fusion_integrity_runs","fusion_import_runs",
        "fusion_franchises","fusion_series","fusion_series_links","fusion_characters",
        "fusion_character_series","fusion_character_sheets","fusion_character_features",
        "fusion_character_aliases","fusion_tags","fusion_tag_aliases","fusion_tag_audit",
        "fusion_taxonomy_revision","fusion_outfits","fusion_weapons","fusion_artists",
        "fusion_character_outfits","fusion_character_weapons"
    )
    private val knowledgeTables=listOf(
        "knowledge_releases","knowledge_series","knowledge_series_aliases","knowledge_tags",
        "knowledge_tag_aliases","knowledge_characters","knowledge_character_aliases",
        "knowledge_character_features","knowledge_imported_documents","knowledge_character_sheets"
    )
    private fun quote(identifier:String):String="\""+identifier.replace("\"","\"\"")+"\""
    private fun cell(c:Cursor,i:Int):JSONObject=when(c.getType(i)){
        Cursor.FIELD_TYPE_NULL->JSONObject().put("type","null").put("value",JSONObject.NULL)
        Cursor.FIELD_TYPE_INTEGER->JSONObject().put("type","integer").put("value",c.getLong(i).toString())
        Cursor.FIELD_TYPE_FLOAT->JSONObject().put("type","real64").put("value",
            java.lang.Long.toHexString(java.lang.Double.doubleToRawLongBits(c.getDouble(i))).padStart(16,'0'))
        Cursor.FIELD_TYPE_STRING->JSONObject().put("type","text").put("value",c.getString(i))
        Cursor.FIELD_TYPE_BLOB->JSONObject().put("type","blob").put("value",
            android.util.Base64.encodeToString(c.getBlob(i),android.util.Base64.NO_WRAP))
        else->throw NexusCorpusProtocol.Denied("INTEGRITY","Unrecognized SQLite storage type")
    }
    private fun export(db:SQLiteDatabase,name:String,tables:List<String>,check:()->Unit,accept:(JSONObject)->Unit){
        P.require(db.inTransaction(),"STATE","Migration source must hold a database snapshot")
        for(table in tables){
            check()
            val schema=db.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name=?",arrayOf(table)).use{
                if(it.moveToFirst())it.getString(0) else null
            }
            P.require(schema!=null,"INCOMPLETE","Migration source table is absent: "+name+"/"+table)
            val columns=JSONArray()
            val primary=mutableListOf<Pair<Int,String>>()
            db.rawQuery("PRAGMA table_info("+quote(table)+")",null).use{c->
                while(c.moveToNext()){
                    val column=c.getString(1);val position=c.getInt(5)
                    columns.put(JSONObject().put("ordinal",c.getInt(0)).put("name",column)
                        .put("declaredType",c.getString(2)).put("notNull",c.getInt(3)!=0)
                        .put("defaultSql",if(c.isNull(4))JSONObject.NULL else c.getString(4)).put("primaryKeyPosition",position))
                    if(position>0)primary.add(position to column)
                }
            }
            P.require(primary.isNotEmpty(),"INTEGRITY","Migration table has no stable primary key: "+table)
            val keys=primary.sortedBy{it.first}.map{it.second}
            val count=db.rawQuery("SELECT COUNT(*) FROM "+quote(table),null).use{it.moveToFirst();it.getLong(0)}
            accept(JSONObject().put("kind","table").put("source",name).put("table",table)
                .put("schemaSql",schema).put("columns",columns).put("primaryKey",JSONArray(keys)).put("rowCount",count))
            var ordinal=0L
            db.rawQuery("SELECT * FROM "+quote(table)+" ORDER BY "+keys.joinToString(","){quote(it)+" COLLATE BINARY"},null).use{c->
                while(c.moveToNext()){
                    if(ordinal%64L==0L)check()
                    val data=JSONObject()
                    for(i in 0 until c.columnCount)data.put(c.getColumnName(i),cell(c,i))
                    val key=JSONArray(keys.map{data.getJSONObject(it)})
                    accept(JSONObject().put("kind","row").put("source",name).put("table",table)
                        .put("tableOrdinal",ordinal).put("key",key).put("values",data))
                    ordinal++
                }
            }
            P.require(ordinal==count,"INTEGRITY","Migration source count differs: "+name+"/"+table)
        }
    }
    fun forEachRecord(c:Context,fusion:SQLiteDatabase,check:()->Unit,accept:(JSONObject)->Unit){
        // No SQLiteOpenHelper upgrade or creation of a missing source.
        val file=c.getDatabasePath("asterion_knowledge.sqlite")
        P.require(file.isFile,"INCOMPLETE","Installed Knowledge source database is absent")
        val flags=if(Build.VERSION.SDK_INT>=35)SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.OPEN_READWRITE
        SQLiteDatabase.openDatabase(file.path,null,flags or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use{knowledge->
            if(Build.VERSION.SDK_INT>=35)knowledge.beginTransactionReadOnly() else knowledge.beginTransactionNonExclusive()
            try{
                accept(JSONObject().put("kind","manifest").put("schema","nexus-legacy-knowledge-source/1")
                    .put("sourceDatabases",JSONArray(listOf("Fusion","ImportedKnowledge")))
                    .put("fusionSchemaVersion",fusion.version).put("knowledgeSchemaVersion",knowledge.version)
                    .put("fusionTables",JSONArray(fusionTables)).put("knowledgeTables",JSONArray(knowledgeTables))
                    .put("authorityTransfer",false).put("crossDatabaseAtomic",false))
                export(fusion,"Fusion",fusionTables,check,accept)
                export(knowledge,"ImportedKnowledge",knowledgeTables,check,accept)
                knowledge.setTransactionSuccessful()
            }finally{knowledge.endTransaction()}
        }
    }
}
