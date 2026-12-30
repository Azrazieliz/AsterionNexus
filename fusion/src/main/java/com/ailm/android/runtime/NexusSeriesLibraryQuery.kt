package com.ailm.android.runtime

import android.os.CancellationSignal

/** A read-only projection of accepted image identities and K07 relationships.
 * No materialized albums, files, copied bytes or independent ratings. */
class NexusSeriesLibraryQuery(private val database: LocalDatabase) {
    data class Group(val id:String,val name:String)
    data class Original(val imageId:Int,val uri:String,val filename:String,val mime:String,
        val bytes:Long,val modified:Long,val account:String?,val path:String?,val remoteId:Long,val checksum:String?)
    companion object {
        // Subject decisions are accepted by the E08 pipeline or explicitly
        // corrected in Review. Raw candidate lists and confidence guesses
        // never acquire membership. Explicit owner associations also count.
        internal val RELATIONS = """
            WITH native_current AS (
                SELECT n.* FROM fusion_native_series_membership n
                JOIN images i ON i.image_id=n.image_id
                JOIN fusion_image_fingerprints f ON f.image_id=n.image_id AND f.sha256=n.source_sha
                WHERE i.active=1 AND (${FusionArtworkOrder.currentFingerprint})
            ), accepted(image_id,character_id) AS (
                SELECT subject.image_id,subject.resolved_character_id FROM fusion_image_subjects subject
                JOIN images source ON source.image_id=subject.image_id
                JOIN fusion_automation_state state ON state.image_id=subject.image_id
                WHERE subject.status IN ('resolved','corrected') AND subject.resolved_character_id IS NOT NULL
                AND state.source_modified_at_ms=COALESCE(source.modified_at_ms,source.last_modified_ms,0)
                AND NOT EXISTS (SELECT 1 FROM fusion_native_series_membership n WHERE n.image_id=subject.image_id
                    AND n.subject_index=subject.subject_index)
                AND (subject.status='corrected' OR NOT EXISTS
                    (SELECT 1 FROM fusion_native_recognition_evidence e WHERE e.image_id=subject.image_id))
                UNION SELECT image_id,character_id FROM fusion_image_characters WHERE source='manual'
            ), canonical(character_id,series_code) AS (
                SELECT character_id,primary_series_code FROM fusion_characters WHERE primary_series_code IS NOT NULL
                UNION SELECT character_id,series_code FROM fusion_character_series
            ), membership(image_id,series_code,character_id) AS (
                SELECT image_id,series_code,character_id FROM native_current
                UNION SELECT a.image_id,c.series_code,a.character_id FROM accepted a JOIN canonical c USING(character_id)
                UNION SELECT image_id,series_code,NULL FROM fusion_image_series WHERE source='manual'
            ), visible_membership(image_id,series_code,character_id) AS (
                SELECT image_id,series_code,COALESCE(character_id,'~unidentified') FROM membership
                UNION SELECT i.image_id,'~unassigned','~unidentified' FROM images i
                    WHERE NOT EXISTS (SELECT 1 FROM membership m WHERE m.image_id=i.image_id)
            ), series_names(id,name,priority) AS (
                SELECT series_code,canonical_title,0 FROM fusion_series
                UNION ALL SELECT series_code,series_name,1 FROM native_current
                UNION ALL SELECT '~unassigned','Unassigned illustrations',1
            ), character_names(id,name,priority) AS (
                SELECT character_id,canonical_name,0 FROM fusion_characters
                UNION ALL SELECT character_id,character_name,1 FROM native_current
                UNION ALL SELECT '~unidentified','Unidentified / original subjects',1
            ), series_dictionary(id,name) AS (
                SELECT id,COALESCE(MAX(CASE WHEN priority=1 THEN name END),MAX(name)) FROM series_names GROUP BY id
            ), character_dictionary(id,name) AS (
                SELECT id,COALESCE(MAX(CASE WHEN priority=1 THEN name END),MAX(name)) FROM character_names GROUP BY id
            )
        """.trimIndent()
        internal val VISIBLE = """
            i.active=1 AND (${NexusArtworkCatalogStore.ELIGIBLE_SCOPE})
            AND (${NexusArtworkCatalogStore.VISUAL_BINDING})
            AND (b.image_id IS NULL OR (b.remote_id>0 AND i.size_bytes>=0 AND
                COALESCE(i.modified_at_ms,i.last_modified_ms,0)>0 AND length(b.checksum)=32
                AND lower(b.checksum) NOT GLOB '*[^a-f0-9]*'))
            AND (?='' OR b.account=?)
            AND (?='' OR (b.account IS NOT NULL AND (?='/' OR substr(b.path,1,length(?)+1)=? || '/')))
        """.trimIndent()
        private const val JOINS = " JOIN images i ON i.image_id=m.image_id LEFT JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id "
    }
    fun revision():String=FusionCollectionRevision.seriesStamp(database.readableDatabase)

    fun groups(account:String,series:String?,query:String,after:Group?,limit:Int,signal:CancellationSignal?=null,folderPath:String?=null):List<Group>{
        require(limit>0)
        val isSeries=series==null
        val membershipTable=if(folderPath==null)"membership" else "visible_membership"
        val table=if(isSeries)"series_dictionary" else "character_dictionary"
        val id=if(isSeries)"series_code" else "character_id"
        val name="name"
        val extra=if(isSeries)"" else " AND m.series_code=?"
        val cursor=if(after==null)"" else " AND (g.$name COLLATE NOCASE>? OR (g.$name COLLATE NOCASE=? AND g.id>?))"
        // EXISTS lets an indexed identity terminate on its first eligible original.
        val sql=RELATIONS+" SELECT g.id,g.$name FROM $table g WHERE instr(nexus_collection_fold(g.$name),?)>0"+
            cursor+" AND EXISTS (SELECT 1 FROM $membershipTable m"+JOINS+" WHERE m.$id=g.id"+extra+
            " AND "+VISIBLE+") ORDER BY g.$name COLLATE NOCASE,g.id LIMIT ?"
        val args=mutableListOf(FusionSmartCollections.foldOption(query))
        after?.let{args+=listOf(it.name,it.name,it.id)}
        series?.let{args+=it};args+=listOf(account,account)+List(4){folderPath.orEmpty()}+limit.toString()
        return database.readableDatabase.rawQuery(sql,args.toTypedArray(),signal).use{rows->
            buildList{while(rows.moveToNext())add(Group(rows.getString(0),rows.getString(1)))}
        }
    }
    fun originals(account:String,series:String,character:String?,after:Int,limit:Int,signal:CancellationSignal?=null,folderPath:String?=null):List<Original>{
        require(limit>0&&after>=0)
        val membershipTable=if(folderPath==null)"membership" else "visible_membership"
        val extra=if(character==null)"" else " AND m.character_id=?"
        val sql=RELATIONS+""" SELECT DISTINCT i.image_id,i.uri,i.filename,i.mime_type,i.size_bytes,
            COALESCE(i.modified_at_ms,i.last_modified_ms,0),b.account,b.path,COALESCE(b.remote_id,0),b.checksum
            FROM $membershipTable m"""+JOINS+" WHERE m.series_code=?"+extra+
            " AND i.image_id>? AND "+VISIBLE+" ORDER BY i.image_id LIMIT ?"
        val args=mutableListOf(series);character?.let{args+=it}
        args+=listOf(after.toString(),account,account)+List(4){folderPath.orEmpty()}+limit.toString()
        return database.readableDatabase.rawQuery(sql,args.toTypedArray(),signal).use{rows->
            buildList{while(rows.moveToNext())add(Original(rows.getInt(0),rows.getString(1),rows.getString(2),
                rows.getString(3)?:"image/*",rows.getLong(4),rows.getLong(5),rows.getString(6),rows.getString(7),
                rows.getLong(8),rows.getString(9)))}
        }
    }
}
