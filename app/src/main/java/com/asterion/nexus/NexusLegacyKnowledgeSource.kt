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
    private fun export(db:SQLiteDatabase,name:String,tables:List<String>,check:()->Unit,accept:(JSONObject)->Unit,
                       ownerAudit:Boolean=false){
        P.require(db.inTransaction(),"STATE","Migration source must hold a database snapshot")
        for(table in tables){
            check()
            val schema=db.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name=?",arrayOf(table)).use{
                if(it.moveToFirst())it.getString(0) else null
            }
            P.require(schema!=null,"INCOMPLETE","Migration source table is absent: "+name+"/"+table)
            val columns=JSONArray()
            val primary=mutableListOf<Pair<Int,String>>()
            val names=mutableListOf<String>()
            db.rawQuery("PRAGMA table_info("+quote(table)+")",null).use{c->
                while(c.moveToNext()){
                    val column=c.getString(1);val position=c.getInt(5)
                    names.add(column)
                    columns.put(JSONObject().put("ordinal",c.getInt(0)).put("name",column)
                        .put("declaredType",c.getString(2)).put("notNull",c.getInt(3)!=0)
                        .put("defaultSql",if(c.isNull(4))JSONObject.NULL else c.getString(4)).put("primaryKeyPosition",position))
                    if(position>0)primary.add(position to column)
                }
            }
            val actualKeys=primary.sortedBy{it.first}.map{it.second}
            // A raw owner audit must also retain tables without a declared
            // primary key. Use their actual SQLite rowid, never invent a
            // canonical identity. The partner migration contract is unchanged.
            val rowid=if(actualKeys.isEmpty()&&ownerAudit)
                listOf("_rowid_","rowid","oid").firstOrNull{alias->names.none{it.equals(alias,true)}}else null
            P.require(actualKeys.isNotEmpty()||rowid!=null,"INTEGRITY","Migration table has no stable row locator: "+table)
            if(rowid!=null)names.add(rowid)
            val keys=if(rowid==null)actualKeys else listOf(rowid)
            val count=db.rawQuery("SELECT COUNT(*) FROM "+quote(table),null).use{it.moveToFirst();it.getLong(0)}
            val tableRecord=JSONObject().put("kind","table").put("source",name).put("table",table)
                .put("schemaSql",schema).put("columns",columns).put("primaryKey",JSONArray(actualKeys)).put("rowCount",count)
            if(ownerAudit)tableRecord.put("rowLocator",if(rowid==null)"declared-primary-key" else "actual-sqlite-rowid")
                .put("rowLocatorFields",JSONArray(keys))
            accept(tableRecord)
            // Never ask CursorWindow to materialize a historical audit JSON
            // of arbitrary size. Inline small cells; emit larger TEXT/BLOB
            // values as consecutive exact byte chunks under the same row key.
            val projection=names.flatMap{column->
                val q=quote(column)
                val base=listOf("CASE WHEN typeof("+q+") IN ('text','blob') AND length(CAST("+q+" AS BLOB))>2048 THEN NULL ELSE "+q+" END",
                    "typeof("+q+")","CASE WHEN typeof("+q+") IN ('text','blob') THEN length(CAST("+q+" AS BLOB)) ELSE 0 END")
                if(ownerAudit)base+"CASE WHEN typeof("+q+")='text' AND length(CAST("+q+" AS BLOB))<=2048 THEN hex(CAST("+q+" AS BLOB)) ELSE NULL END" else base
            }.joinToString(",")
            val predicate=keys.joinToString(" AND "){quote(it)+" COLLATE BINARY=?"}
            var ordinal=0L
            db.rawQuery("SELECT "+projection+" FROM "+quote(table)+" ORDER BY "+keys.joinToString(","){quote(it)+" COLLATE BINARY"},null).use{c->
                while(c.moveToNext()){
                    if(ordinal%64L==0L)check()
                    val data=JSONObject()
                    val large=mutableListOf<Triple<String,String,Long>>()
                    names.forEachIndexed{i,column->
                        val start=i*(if(ownerAudit)4 else 3)
                        val kind=c.getString(start+1);val bytes=c.getLong(start+2)
                        if(kind in setOf("text","blob")&&bytes>2048){
                            P.require(column !in keys,"INTEGRITY","Oversized legacy primary key")
                            large.add(Triple(column,kind,bytes))
                            data.put(column,JSONObject().put("type",kind).put("chunked",true).put("byteLength",bytes))
                        }else{
                            val value=cell(c,start)
                            if(ownerAudit&&kind=="text"){
                                val raw=c.getString(start+3)
                                P.require(raw!=null&&raw.length.toLong()==bytes*2,"INTEGRITY","Exact SQLite text bytes changed")
                                value.put("rawTextHex",raw)
                            }
                            data.put(column,value)
                        }
                    }
                    val key=JSONArray(keys.map{data.getJSONObject(it)})
                    val bindings=keys.map{
                        val value=data.getJSONObject(it)
                        P.require(value.getString("type") in setOf("integer","text"),"INTEGRITY","Unsupported legacy primary key type")
                        value.getString("value")
                    }.toTypedArray()
                    accept(JSONObject().put("kind","row").put("source",name).put("table",table)
                        .put("tableOrdinal",ordinal).put("key",key).put("values",data))
                    for((column,kind,total) in large){
                        var offset=0L
                        while(offset<total){
                            check()
                            val extent=minOf(32*1024L,total-offset)
                            val bytes=db.rawQuery("SELECT hex(substr(CAST("+quote(column)+" AS BLOB),?,?)) FROM "+quote(table)+" WHERE "+predicate,
                                arrayOf((offset+1).toString(),extent.toString())+bindings).use{chunk->
                                P.require(chunk.moveToFirst(),"INTEGRITY","Legacy row disappeared within snapshot")
                                val value=chunk.getString(0)
                                P.require(!chunk.moveToNext()&&value.length.toLong()==extent*2,"INTEGRITY","Legacy cell extent changed")
                                value
                            }
                            accept(JSONObject().put("kind","cell-chunk").put("source",name).put("table",table)
                                .put("tableOrdinal",ordinal).put("key",key).put("column",column).put("type",kind)
                                .put("byteOffset",offset).put("byteLength",extent).put("totalBytes",total)
                                .put("encoding","hex").put("value",bytes))
                            offset+=extent
                        }
                    }
                    ordinal++
                }
            }
            P.require(ordinal==count,"INTEGRITY","Migration source count differs: "+name+"/"+table)
            if(ownerAudit)accept(JSONObject().put("kind","table-end").put("source",name).put("table",table).put("rowCount",ordinal))
        }
    }

    /** Owner-only installed evidence; never called through partner migration
     * transport. Capture actual source data, including image-scoped owner
     * decisions and raw recognition history. Excluded operational tables are
     * enumerated explicitly; arbitrary settings or credentials are not copied.
     * Each database is read in its own pinned transaction, not one globally
     * atomic cross-database snapshot. */
    private data class OwnerSource(val name:String,val filename:String,val required:List<String>,val select:(String)->Boolean)
    private val ownerSources=listOf(
        OwnerSource("Fusion","ailm_android.sqlite",fusionTables+listOf("images","library_folders","review_items",
            "fusion_collections","fusion_collection_images","fusion_image_profiles","fusion_image_series","fusion_image_characters",
            "fusion_image_tags","fusion_image_outfits","fusion_image_weapons","fusion_image_artists","fusion_image_fingerprints",
            "fusion_image_subjects","fusion_image_canonical_tags","fusion_character_visual_evidence","fusion_visual_checkpoints",
            "fusion_review_decisions","fusion_low_rating_kept","fusion_original_character_clusters","fusion_image_oc_clusters")){
            it.startsWith("fusion_")||it.startsWith("nexus_artwork_catalog_")||it in setOf("images","library_folders","review_items",
                "automation_relocation_journal","automation_folder_lookup","automation_filename_counters")
        },
        OwnerSource("ImportedKnowledge","asterion_knowledge.sqlite",knowledgeTables){it.startsWith("knowledge_")},
        OwnerSource("NexusRegistry","nexus_registry_v1.sqlite",listOf("originals","locations","file_ratings","remote_locations","remote_content_proofs",
            "device_content_proofs","content_relations","collection_members","local_evictions","publication_staging")){
            it in setOf("originals","locations","file_ratings","remote_locations","remote_content_proofs","device_content_proofs",
                "content_relations","collection_members","local_evictions","publication_staging","native_recognition_reviews",
                "native_reinspection_links","organization_review","pdf_source_receipts","gallery_routes","staging_cleanup")
        },
        OwnerSource("NexusSourceEvidence","nexus_source_evidence_v1.sqlite",listOf("evidence","evidence_imports","evidence_history","evidence_epoch")){
            it.startsWith("evidence")
        }
    )
    // Schema bookkeeping, user observations and personal ratings do not
    // allocate or mutate canonical IDs. Capture them too, but do not prevent
    // ordinary Library activity after an authorized transfer.
    internal val canonicalWriters=mapOf("Fusion" to fusionTables.filterNot{
        it in setOf("fusion_schema_history","fusion_integrity_runs","fusion_import_runs")
    },"ImportedKnowledge" to knowledgeTables)
    internal fun sourceFile(name:String)=ownerSources.single{it.name==name}.filename
    private data class OpenSource(val definition:OwnerSource,val db:SQLiteDatabase)
    fun forEachOwnerAuditRecord(c:Context,check:()->Unit,accept:(JSONObject)->Unit)=
        ownerAudit(c,null,check,accept,null){}
    internal fun whileWritersFrozen(c:Context,freeze:String,check:()->Unit,accept:(JSONObject)->Unit,
                                   legacy:(JSONObject)->Unit,commit:()->Unit)=
        ownerAudit(c,freeze,check,accept,legacy,commit)
    private fun ownerAudit(c:Context,freeze:String?,check:()->Unit,accept:(JSONObject)->Unit,legacy:((JSONObject)->Unit)?,commit:()->Unit){
        val opened=ArrayList<OpenSource>()
        val unavailable=HashSet<String>()
        val flags=(if(freeze==null&&Build.VERSION.SDK_INT>=35)SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.OPEN_READWRITE) or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        try{
            // Open and establish every independent snapshot before exporting
            // any records. No helper opens, upgrades, creates or repairs data.
            for(def in ownerSources){
                check()
                val file=c.getDatabasePath(def.filename)
                if(!file.isFile){unavailable.add(def.name);continue}
                val db=SQLiteDatabase.openDatabase(file.path,null,flags)
                try{
                    if(freeze==null&&Build.VERSION.SDK_INT>=35)db.beginTransactionReadOnly()else db.beginTransactionNonExclusive()
                    db.rawQuery("SELECT COUNT(*) FROM sqlite_master",null).use{P.require(it.moveToFirst(),"INTEGRITY","Source schema unavailable")}
                    opened.add(OpenSource(def,db))
                }catch(e:Throwable){db.close();throw e}
            }
            val guards=mutableMapOf<String,Set<String>>()
            if(freeze!=null){
                require(unavailable.isEmpty()){"Cannot reserve every reviewed database"}
                for((definition,db) in opened)if(definition.name in canonicalWriters)
                    guards[definition.name]=NexusK07WriterBoundary.requireLocked(db,definition.name,freeze)
                check(guards.keys==canonicalWriters.keys)
            }
            accept(JSONObject().put("kind","owner-manifest").put("schema","nexus-owner-installed-source/1")
                .put("sourceDatabases",JSONArray(ownerSources.map{it.name})).put("crossDatabaseAtomic",false)
                .put("canonicalAuthorityTransferred",false))
            for(def in ownerSources){
                check()
                val db=opened.firstOrNull{it.definition.name==def.name}?.db
                if(db==null){
                    require(def.name in unavailable)
                    accept(JSONObject().put("kind","source-missing").put("source",def.name)
                        .put("requiredTables",JSONArray(def.required)))
                    continue
                }
                val all=linkedMapOf<String,String>()
                db.rawQuery("SELECT name,sql FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name COLLATE BINARY",null).use{rows->
                    while(rows.moveToNext())all[rows.getString(0)]=rows.getString(1).orEmpty()
                }
                val selected=all.keys.filter{def.select(it)}.sorted()
                val excluded=JSONArray()
                for(name in all.keys.filter{it !in selected})excluded.put(JSONObject().put("table",name)
                    .put("reason","outside owner migration evidence scope; settings, operational caches and unrelated data are not inferred as canonical"))
                val missing=def.required.filter{it !in all}.sorted()
                val schema=JSONObject().put("kind","source-schema").put("source",def.name).put("schemaVersion",db.version)
                    .put("textEncoding",db.rawQuery("PRAGMA encoding",null).use{it.moveToFirst();it.getString(0)})
                    .put("selectedTables",JSONArray(selected)).put("missingRequiredTables",JSONArray(missing)).put("excludedTables",excluded)
                accept(schema)
                // Include exact schema objects for the selected tables. These
                // preserve actual keys, constraints, triggers and indexes,
                // without treating index pages or derived rows as authority.
                db.rawQuery("SELECT type,name,tbl_name,sql FROM sqlite_master WHERE type IN ('index','trigger') ORDER BY type,name COLLATE BINARY",null).use{rows->
                    val set=selected.toSet()
                    while(rows.moveToNext())if(rows.getString(2) in set){
                        // Compare the unmodified inventory, omitting ONLY
                        // our exact, already verified protective statements.
                        if(rows.getString(0)=="trigger"&&rows.getString(1) in guards[def.name].orEmpty())continue
                        check();accept(JSONObject().put("kind","schema-object").put("source",def.name)
                            .put("type",rows.getString(0)).put("name",rows.getString(1)).put("table",rows.getString(2))
                            .put("sql",if(rows.isNull(3))JSONObject.NULL else rows.getString(3)))
                    }
                }
                // SQLite's actual allocation history is not a canonical
                // allocator. Retain the exact selected table counters as such.
                val sequence=db.rawQuery("SELECT 1 FROM sqlite_master WHERE name='sqlite_sequence' AND type='table'",null).use{it.moveToFirst()}
                if(sequence)db.rawQuery("SELECT rowid,name,seq FROM sqlite_sequence ORDER BY name COLLATE BINARY,rowid",null).use{rows->
                    val set=selected.toSet()
                    while(rows.moveToNext())if(rows.getString(1) in set){
                        check();accept(JSONObject().put("kind","sqlite-allocation-counter").put("source",def.name)
                            .put("table",rows.getString(1)).put("rowid",rows.getLong(0)).put("value",cell(rows,2))
                            .put("canonicalAllocator",false))
                    }
                }
                // Every selected data table has a lossless row stream; do
                // not silently discard additional installed Fusion tables.
                export(db,def.name,selected,check,accept,true)
                accept(JSONObject().put("kind","source-end").put("source",def.name).put("tableCount",selected.size)
                    .put("missingRequiredCount",missing.size))
            }
            if(legacy!=null)exportCanonical(opened.single{it.definition.name=="Fusion"}.db,
                opened.single{it.definition.name=="ImportedKnowledge"}.db,check,legacy)
            check()
            commit()
        }finally{
            var failure:Throwable?=null
            for(entry in opened.asReversed()){
                try{entry.db.endTransaction()}catch(e:Throwable){if(failure==null)failure=e else failure.addSuppressed(e)}
                try{entry.db.close()}catch(e:Throwable){if(failure==null)failure=e else failure.addSuppressed(e)}
            }
            failure?.let{throw it}
        }
    }

    private fun exportCanonical(fusion:SQLiteDatabase,knowledge:SQLiteDatabase,check:()->Unit,accept:(JSONObject)->Unit){
        accept(JSONObject().put("kind","manifest").put("schema","nexus-legacy-knowledge-source/1")
            .put("sourceDatabases",JSONArray(listOf("Fusion","ImportedKnowledge")))
            .put("fusionSchemaVersion",fusion.version).put("knowledgeSchemaVersion",knowledge.version)
            .put("fusionTables",JSONArray(fusionTables)).put("knowledgeTables",JSONArray(knowledgeTables))
            .put("authorityTransfer",false).put("crossDatabaseAtomic",false)
            .put("fusionTextEncoding",fusion.rawQuery("PRAGMA encoding",null).use{it.moveToFirst();it.getString(0)})
            .put("knowledgeTextEncoding",knowledge.rawQuery("PRAGMA encoding",null).use{it.moveToFirst();it.getString(0)}))
        export(fusion,"Fusion",fusionTables,check,accept)
        export(knowledge,"ImportedKnowledge",knowledgeTables,check,accept)
    }

    fun forEachRecord(c:Context,fusion:SQLiteDatabase,check:()->Unit,accept:(JSONObject)->Unit){
        // No SQLiteOpenHelper upgrade or creation of a missing source.
        val file=c.getDatabasePath("asterion_knowledge.sqlite")
        P.require(file.isFile,"INCOMPLETE","Installed Knowledge source database is absent")
        val flags=if(Build.VERSION.SDK_INT>=35)SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.OPEN_READWRITE
        SQLiteDatabase.openDatabase(file.path,null,flags or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use{knowledge->
            if(Build.VERSION.SDK_INT>=35)knowledge.beginTransactionReadOnly() else knowledge.beginTransactionNonExclusive()
            try{
                exportCanonical(fusion,knowledge,check,accept)
                knowledge.setTransactionSuccessful()
            }finally{knowledge.endTransaction()}
        }
    }
}
