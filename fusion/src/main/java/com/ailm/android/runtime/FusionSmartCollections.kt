package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.util.UUID

/** Rule-backed collections on the existing Fusion collection tables. The
 * query uses canonical IDs, not display-name substring guesses. No separate
 * image catalog, rating store, or copied media bytes. */
class FusionSmartCollections(private val database:LocalDatabase){
    companion object{
        internal fun foldOption(value:String?):String=java.text.Normalizer
            .normalize(value.orEmpty(),java.text.Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT)
        internal fun aliasTerms(raw:String?):String {
            if(raw.isNullOrBlank())return ""
            val values=try{org.json.JSONArray(raw)}catch(_:org.json.JSONException){return ""}
            return buildString{
                for(i in 0 until values.length()){
                    val alias=values.opt(i) as? String?:continue
                    if(alias.isBlank())continue
                    if(isNotEmpty())append('\u001f')
                    append(foldOption(alias))
                }
            }
        }
        internal fun explicitRating(metadata:String?):Boolean{
            if(metadata.isNullOrBlank())return false
            return try{JSONObject(metadata).let{it.optBoolean("precision_overall_set",false)&&it.optString("precision_overall_scale")==PersonalRating.SCHEMA}}
                catch(_:org.json.JSONException){false}
        }
    }
    fun viewStamp():String=FusionCollectionRevision.stamp(database.readableDatabase)
    fun definition(id:String):Collection=get(database.readableDatabase,id)
    fun isCurrent(expected:Collection):Boolean=definition(expected.id)==expected
    data class Rule(val kind:String,val value:String,val minRating:Int=PersonalRating.UNRATED){
        init{
            require(kind in setOf("character","series","tag","artist","manual_rating","media_type","local_rating","offline_pin","continue_reading","continue_watching","related_output"))
            require(value.length<=128&&!value.any{it.isISOControl()})
            when(kind){
                "manual_rating","local_rating"->require(value.isEmpty()&&PersonalRating.isScore(minRating))
                "media_type"->require(value in setOf("image","video","audio","books","assets")&&minRating==PersonalRating.UNRATED)
                "offline_pin","continue_reading","continue_watching","related_output"->require(value.isEmpty()&&minRating==PersonalRating.UNRATED)
                else->require(value.isNotBlank()&&PersonalRating.isInput(minRating))
            }
        }
        val coreRule:Boolean get()=kind in setOf("character","series","tag","artist","manual_rating")
        fun json()=JSONObject().put("version","nexus.smart.signed.v2").put("kind",kind).put("value",value)
            .put("minimum_manual_rating",minRating).toString()
        companion object{
            fun parse(raw:String):Rule?=runCatching{
                val j=JSONObject(raw)
                val version=j.getString("version");require(version in setOf("nexus.smart.v1","nexus.smart.signed.v2"))
                val old=j.getInt("minimum_manual_rating")
                // A saved filter threshold is a control, never a rating.
                val threshold=if(version=="nexus.smart.v1"){
                    require(old in -1..100);if(old==-1)PersonalRating.UNRATED else old*2-100
                }else old
                Rule(j.getString("kind"),j.getString("value"),threshold)
            }.getOrNull()
        }
    }
    data class Option(val id:String,val title:String)
    data class Collection(val id:String,val name:String,val kind:String,val rule:Rule?,val supported:Boolean)
    data class Entry(val imageId:Int,val uri:String,val filename:String,val mime:String,val bytes:Long=-1,val modified:Long=0,val addedAt:Long=0)
    data class Page(val entries:List<Entry>,val next:Int?)
    private fun catalog(kind:String):Triple<String,String,String> = when(kind){
        "character"->Triple("fusion_characters","character_id","canonical_name")
        "series"->Triple("fusion_series","series_code","canonical_title")
        "tag"->Triple("fusion_tags","tag_id","canonical_name")
        "artist"->Triple("fusion_artists","artist_id","display_name")
        else->throw IllegalArgumentException("Invalid canonical rule")
    }
    data class OptionPage(val rows:List<Option>,val previous:Boolean,val next:Boolean)
    fun options(kind:String,query:String):List<Option> = optionPage(kind,query,limit=60).rows
    fun optionPage(kind:String,query:String,anchor:Option?=null,backwards:Boolean=false,limit:Int=24):OptionPage{
        require(limit in 1..100&&(!backwards||anchor!=null))
        val (table,id,name)=catalog(kind)
        val term=foldOption(query.trim())
        require(term.length<=512&&term.none{it.isISOControl()}){"Use a shorter search term"}
        // Names and aliases discover choices, never select an identity. In
        // particular a shared historical alias can produce multiple IDs.
        val args=mutableListOf<String>()
        val match=if(term.isEmpty())"1" else{
            val lookups=mutableListOf("instr(nexus_collection_fold(c.$name),?)>0","nexus_collection_fold(c.$id)=?")
            when(kind){
                "tag"->lookups.add("EXISTS(SELECT 1 FROM fusion_tag_aliases a WHERE a.tag_id=c.tag_id AND instr(nexus_collection_fold(a.alias_value),?)>0)")
                "character"->{
                    lookups.add("instr(nexus_collection_fold(c.localized_name),?)>0")
                    lookups.add("instr(nexus_collection_fold(c.romaji_name),?)>0")
                    lookups.add("EXISTS(SELECT 1 FROM fusion_character_aliases a WHERE a.character_id=c.character_id AND instr(nexus_collection_fold(a.alias_value),?)>0)")
                }
                "series"->{
                    lookups.add("instr(nexus_collection_fold(c.localized_title),?)>0")
                    lookups.add("instr(nexus_collection_aliases(c.aliases_json),?)>0")
                }
                "artist"->lookups.add("instr(nexus_collection_aliases(c.aliases_json),?)>0")
            }
            repeat(lookups.size){args.add(term)}
            lookups.joinToString(" OR ","(",")")
        }
        val db=database.readableDatabase
        val cmp=if(backwards)"<" else ">"
        val direction=if(backwards)"DESC" else "ASC"
        val resume=if(anchor==null)"" else{
            check(db.rawQuery("SELECT 1 FROM $table c WHERE $match AND c.$id=? AND c.$name=?",
                (args+anchor.id+anchor.title).toTypedArray()).use{it.moveToFirst()}){"Choices changed. Search again."}
            args.addAll(listOf(anchor.title,anchor.title,anchor.id))
            " AND (c.$name COLLATE NOCASE $cmp ? OR (c.$name COLLATE NOCASE=? AND c.$id $cmp ?))"
        }
        val rows=db.rawQuery("SELECT c.$id,c.$name FROM $table c WHERE $match$resume "+
            "ORDER BY c.$name COLLATE NOCASE $direction,c.$id $direction LIMIT ?",
            (args+(limit+1).toString()).toTypedArray()).use{c->
            buildList{while(c.moveToNext())add(Option(c.getString(0),c.getString(1)))}
        }
        val visible=rows.take(limit)
        return if(backwards)OptionPage(visible.reversed(),rows.size>limit,true)
            else OptionPage(visible,anchor!=null,rows.size>limit)
    }
    fun list(limit:Int=100,offset:Int=0):List<Collection>{
        require(limit in 1..200&&offset>=0)
        return database.readableDatabase.rawQuery("SELECT collection_id,collection_name,collection_kind,smart_filter_json FROM fusion_collections ORDER BY collection_name COLLATE NOCASE,collection_id LIMIT ? OFFSET ?",arrayOf(limit.toString(),offset.toString())).use{c->
            buildList{while(c.moveToNext()){
                val kind=c.getString(2);val rule=Rule.parse(c.getString(3))
                add(Collection(c.getString(0),c.getString(1),kind,rule,kind=="manual"||rule!=null))
            }}
        }
    }
    data class ManualPage(val rows:List<Collection>,val previous:Boolean,val next:Boolean)
    /** Search and filter before keyset paging. Compare ID as well as
     * title so colliding names are neither skipped nor silently combined. */
    fun manualPage(anchor:Collection?=null,backwards:Boolean=false,limit:Int=40):ManualPage=
        definitionPage("",anchor,backwards,limit,true)
    fun definitionPage(query:String,anchor:Collection?=null,backwards:Boolean=false,limit:Int=40,
                       manualOnly:Boolean=false):ManualPage{
        require(limit in 1..100&&(!backwards||anchor!=null))
        val term=foldOption(query.trim())
        require(term.length<=512&&term.none{it.isISOControl()}){"Use a shorter collection name."}
        val cmp=if(backwards)"<" else ">"
        val order=if(backwards)"DESC" else "ASC"
        val args=mutableListOf<String>()
        val filter=if(manualOnly)"collection_kind='manual'" else "1"
        val match=if(term.isEmpty())"" else{
            args.add(term)
            " AND instr(nexus_collection_fold(collection_name),?)>0"
        }
        val db=database.readableDatabase
        val after=if(anchor==null)"" else{
            check(get(db,anchor.id)==anchor&&(!manualOnly||anchor.kind=="manual")&&foldOption(anchor.name).contains(term)){
                "Collection changed. Refresh the list."
            }
            args.addAll(listOf(anchor.name,anchor.name,anchor.id))
            " AND (collection_name COLLATE NOCASE $cmp ? OR (collection_name COLLATE NOCASE = ? AND collection_id $cmp ?))"
        }
        val rows=db.rawQuery(
            "SELECT collection_id,collection_name,collection_kind,smart_filter_json FROM fusion_collections WHERE "+filter+match+after+
                " ORDER BY collection_name COLLATE NOCASE $order,collection_id $order LIMIT ?",
            (args+(limit+1).toString()).toTypedArray()
        ).use{c->buildList{while(c.moveToNext()){
            val kind=c.getString(2)
            val rule=Rule.parse(c.getString(3))
            add(Collection(c.getString(0),c.getString(1),kind,rule,kind=="manual"||rule!=null))
        }}}
        val page=rows.take(limit)
        return if(backwards)ManualPage(page.reversed(),rows.size>limit,true)
            else ManualPage(page,anchor!=null,rows.size>limit)
    }

    /** As in controlProject, hold the definition for just the local
     * membership mutation, never for network, UI or provider I/O. */
    fun <T> withManual(selected:Collection,action:()->T):T {
        val db=database.writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val current=get(db,selected.id)
            check(current.kind=="manual"&&current.name==selected.name){"Collection changed. Choose it again."}
            val result=action()
            db.setTransactionSuccessful()
            return result
        }finally{db.endTransaction()}
    }

    fun create(name:String,rule:Rule?):String=create(name,rule,null)
    fun create(name:String,rule:Rule?,expected:Option?):String{
        val title=name.trim()
        require(title.length in 1..100&&!title.any{it.isISOControl()}){"Use a name of 1 to 100 characters."}
        val db=database.writableDatabase
        db.beginTransactionNonExclusive()
        try{
            if(rule!=null&&rule.coreRule&&rule.kind!="manual_rating"){
                val (table,id,label)=catalog(rule.kind)
                val chosen=db.rawQuery("SELECT $label FROM $table WHERE $id=?",arrayOf(rule.value)).use{
                    if(it.moveToFirst())Option(rule.value,it.getString(0))else null
                }
                check(chosen!=null&&(expected==null||chosen==expected)){"Identity changed. Choose it again."}
            }else require(expected==null)
            val id="nexus-"+UUID.randomUUID()
            val now=System.currentTimeMillis()
            db.insertOrThrow("fusion_collections",null,ContentValues().apply{
                put("collection_id",id);put("collection_name",title)
                put("collection_kind",if(rule==null)"manual" else "smart")
                put("smart_filter_json",rule?.json()?:"{}")
                put("metadata_json",JSONObject().put("origin","nexus").toString())
                put("created_at_ms",now);put("updated_at_ms",now)
            })
            db.setTransactionSuccessful()
            return id
        }finally{db.endTransaction()}
    }
    /** Never substitute a user folder with a similar name. The ID is
     * derived from the Nexus-approved project and Control certificate.
     * Only the definition lives here; bytes, membership and the receipt
     * commit together in NexusRegistry. No Fusion image rows are added. */
    fun <T> controlProject(id:String, project:String, create:Boolean, action:()->T):T {
        require(id.matches(Regex("nexus-control-v1-[0-9a-f]{64}")) &&
            project.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")))
        val title="Control · "+project
        val metadata=JSONObject().put("origin","nexus-control/1").put("project",project).toString()
        val db=if(create) database.writableDatabase else database.readableDatabase
        fun requireProject(){
            db.rawQuery("SELECT collection_name,collection_kind,parent_collection_id,smart_filter_json,metadata_json FROM fusion_collections WHERE collection_id=?",
                arrayOf(id)).use { row ->
                check(row.moveToFirst() && row.getString(0)==title && row.getString(1)=="manual" &&
                    row.isNull(2) && row.getString(3)=="{}" && row.getString(4)==metadata)
            }
        }
        if(!create){requireProject();return action()}
        // Commit the dedicated (possibly empty) definition first. A crash
        // must never leave a successful Nexus receipt for a rolled-back ID.
        val now=System.currentTimeMillis()
        db.execSQL("INSERT INTO fusion_collections(collection_id,collection_name,collection_kind,metadata_json,created_at_ms,updated_at_ms) "+
            "SELECT ?,?,'manual',?,?,? WHERE NOT EXISTS (SELECT 1 FROM fusion_collections WHERE collection_id=?)",
            arrayOf(id,title,metadata,now,now,id))
        // Pin it against rename/removal only over the short registry commit.
        db.beginTransactionNonExclusive()
        try {
            requireProject()
            val result=action()
            db.setTransactionSuccessful()
            return result
        } finally {db.endTransaction()}
    }
    private fun get(db:SQLiteDatabase,id:String):Collection{
        return db.rawQuery("SELECT collection_name,collection_kind,smart_filter_json FROM fusion_collections WHERE collection_id=?",arrayOf(id)).use{c->
            check(c.moveToFirst()){"Collection no longer exists"}
            val kind=c.getString(1);val rule=Rule.parse(c.getString(2))
            Collection(id,c.getString(0),kind,rule,kind=="manual"||rule!=null)
        }
    }
    internal fun predicate(rule:Rule):Pair<String,List<String>>{
        val clauses=ArrayList<String>();val args=ArrayList<String>()
        when(rule.kind){
            "tag"->{
                clauses.add("i.image_id IN (SELECT image_id FROM fusion_image_canonical_tags WHERE tag_id=? AND tag_scope<>'character_reference' AND (source='manual' OR confidence>=0.65))")
                args.add(rule.value)
            }
            "character","series","artist"->{
                val (table,column)=when(rule.kind){
                    "character"->"fusion_image_characters" to "character_id"
                    "series"->"fusion_image_series" to "series_code"
                    else->"fusion_image_artists" to "artist_id"
                }
                clauses.add("i.image_id IN (SELECT image_id FROM "+table+" WHERE "+column+"=? AND (source='manual' OR confidence>=0.65))")
                args.add(rule.value)
            }
        }
        if(PersonalRating.isScore(rule.minRating)){
            // Distinguish an explicitly saved zero from the default zero.
            clauses.add("i.image_id IN (SELECT image_id FROM fusion_image_profiles WHERE rating BETWEEN CAST(? AS INTEGER) AND 100 AND nexus_explicit_rating(COALESCE(metadata_json,''))='1')")
            args.add(rule.minRating.toString())
        }
        check(clauses.isNotEmpty())
        return clauses.joinToString(" AND ") to args
    }
    fun visibleCount(collection:Collection,view:FusionCollectionOrder.View):Long{
        val manual=collection.kind=="manual"
        val (where,args)=if(manual)"m.collection_id=?" to listOf(collection.id)
            else predicate(checkNotNull(collection.rule).also{require(it.coreRule)})
        val filter=FusionCollectionOrder.filter(view)
        val sql="SELECT COUNT(*) FROM images i "+(if(manual)"JOIN fusion_collection_images m ON m.image_id=i.image_id " else "")+
            "WHERE i.active=1 AND ("+NexusArtworkCatalogStore.ELIGIBLE_SCOPE+") AND ("+where+") AND ("+filter.sql+")"
        return database.readableDatabase.rawQuery(sql,(args+filter.args).toTypedArray()).use{c->
            check(c.moveToFirst()){"Collection count unavailable"}
            c.getLong(0)
        }
    }

    /** Exact generic Library links only. The unique URI index bounds the
     * overlap walk; no borrowed path or equal filename implies identity. */
    fun manualOriginalLinks(id:String,prefix:String,after:String,view:FusionCollectionOrder.View,limit:Int):List<String>{
        require(prefix.startsWith("content://")&&prefix.endsWith("/original/")&&limit in 1..100)
        require(after.isEmpty()||after.matches(Regex("[a-f0-9]{64}")))
        val filter=FusionCollectionOrder.filter(view)
        val sql="SELECT i.uri FROM images i JOIN fusion_collection_images m ON m.image_id=i.image_id "+
            "WHERE m.collection_id=? AND i.active=1 AND ("+NexusArtworkCatalogStore.ELIGIBLE_SCOPE+") AND ("+filter.sql+") "+
            "AND i.uri>? AND i.uri<? AND length(i.uri)=length(?)+64 AND substr(i.uri,length(?)+1) NOT GLOB '*[^a-f0-9]*' "+
            "ORDER BY i.uri LIMIT ?"
        val args=listOf(id)+filter.args+listOf(prefix+after,prefix+"g",prefix,prefix,limit.toString())
        return database.readableDatabase.rawQuery(sql,args.toTypedArray()).use{c->
            buildList{while(c.moveToNext())add(c.getString(0).removePrefix(prefix))}
        }
    }

    fun page(id:String,after:Int=0,limit:Int=60,view:FusionCollectionOrder.View=FusionCollectionOrder.View()):Page{
        require(after>=0&&limit in 1..100)
        val db=database.readableDatabase
        val collection=get(db,id)
        check(collection.supported){"Existing collection rule format is not supported by this viewer"}
        if(collection.kind!="manual"&&collection.rule?.coreRule==false)return Page(emptyList(),null)
        if(collection.kind=="manual")return query(db,"m.collection_id=?",listOf(id),after,limit,view,manual=true)
        val (where,args)=predicate(collection.rule!!)
        return query(db,where,args,after,limit,view)
    }
    /** Exact lookup for an owner-selected manual cover. Do not scan pages
     * or let a deleted member borrow another picture's canonical identity. */
    fun manualCover(id:String,imageId:Int):Entry? {
        require(imageId>0)
        val db=database.readableDatabase
        check(get(db,id).kind=="manual")
        return query(db,"m.collection_id=? AND i.image_id=?",listOf(id,imageId.toString()),
            0,1,FusionCollectionOrder.View(),manual=true).entries.singleOrNull()
    }
    fun previewRule(rule:Rule,after:Int,limit:Int,view:FusionCollectionOrder.View=FusionCollectionOrder.View()):Page{
        require(rule.coreRule&&after>=0&&limit in 1..100)
        val (where,args)=predicate(rule)
        return query(database.readableDatabase,where,args,after,limit,view)
    }
    private fun query(db:SQLiteDatabase,where:String,args:List<String>,after:Int,limit:Int,view:FusionCollectionOrder.View,manual:Boolean=false):Page{
        val filter=FusionCollectionOrder.filter(view)
        val from=if(manual)" FROM fusion_collection_images m JOIN images i ON i.image_id=m.image_id WHERE " else " FROM images i WHERE "
        val byOrdinal=manual&&view.order=="Collection order"
        val selected="i.active=1 AND ("+NexusArtworkCatalogStore.ELIGIBLE_SCOPE+") AND ("+where+") AND ("+filter.sql+")"
        val bound=args+filter.args
        // Never claim the WAL writer for anchor + page reads. Reject an
        // intervening mutation rather than exposing a mixed snapshot.
        val before=FusionCollectionRevision.stamp(db)
        val added=if(manual)"m.added_at_ms" else "0"
        val ordinal=if(manual)"m.ordinal" else "0"
        var position=0L
        val anchor=if(after==0||(!manual&&view.order=="Collection order"))null else db.rawQuery(
            "SELECT i.image_id,i.filename,COALESCE(i.size_bytes,-1),COALESCE(i.modified_at_ms,0),"+ordinal+
                from+selected+" AND i.image_id=?",(bound+after.toString()).toTypedArray()).use{c->
            check(c.moveToFirst()){"Collection membership or metadata changed; refresh the view"}
            position=c.getLong(4)
            FusionCollectionOrder.Anchor(c.getLong(0),c.getString(1),c.getLong(2),c.getLong(3))
        }
        val continuation=if(byOrdinal&&after>0)FusionCollectionOrder.Predicate(
            "(m.ordinal>CAST(? AS INTEGER) OR (m.ordinal=CAST(? AS INTEGER) AND i.image_id>CAST(? AS INTEGER)))",
            listOf(position.toString(),position.toString(),after.toString())
        )else FusionCollectionOrder.after(view,after.toLong(),anchor)
        val order=if(byOrdinal)"m.ordinal ASC,i.image_id ASC" else FusionCollectionOrder.orderBy(view)
        val rows=db.rawQuery("SELECT i.image_id,i.uri,i.filename,i.mime_type,COALESCE(i.size_bytes,-1),COALESCE(i.modified_at_ms,0),"+added+
            from+selected+" AND ("+continuation.sql+") ORDER BY "+order+" LIMIT ?",
            (bound+continuation.args+(limit+1).toString()).toTypedArray()).use{c->
            buildList{while(c.moveToNext())add(Entry(c.getInt(0),c.getString(1),c.getString(2),c.getString(3)?:"image/*",c.getLong(4),c.getLong(5),c.getLong(6)))}
        }
        check(before==FusionCollectionRevision.stamp(db)){"Collection changed during query; refresh the view"}
        val items=rows.take(limit)
        return Page(items,if(rows.size>limit)items.last().imageId else null)
    }
    /** A hash-equivalent image at another URI is not the selected source. */
    fun directEntry(uri:String):Entry?=database.readableDatabase.rawQuery(
        "SELECT i.image_id,i.uri,i.filename,i.mime_type,COALESCE(i.size_bytes,-1),COALESCE(i.modified_at_ms,0) "+
        "FROM images i WHERE i.uri=? AND i.active=1 AND ("+NexusArtworkCatalogStore.ELIGIBLE_SCOPE+")",
        arrayOf(uri)
    ).use{c->if(c.moveToFirst())Entry(c.getInt(0),c.getString(1),c.getString(2),c.getString(3)?:"image/*",c.getLong(4),c.getLong(5))else null}

    /** Recheck a retained card at decode/open time; a visible metadata
     * snapshot is not permission to read an original after revocation. */
    fun stillVisible(entry:Entry):Boolean=database.readableDatabase.rawQuery(
        """SELECT 1 FROM images i WHERE i.image_id=? AND i.uri=? AND i.active=1
           AND COALESCE(i.size_bytes,-1)=CAST(? AS INTEGER)
           AND COALESCE(i.modified_at_ms,0)=CAST(? AS INTEGER)
           AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}""",
        arrayOf(entry.imageId.toString(),entry.uri,entry.bytes.toString(),entry.modified.toString())
    ).use{it.moveToFirst()}

    fun add(id:String,imageId:Int){
        require(imageId>0)
        val db=database.writableDatabase
        db.beginTransactionNonExclusive()
        try{
            check(get(db,id).kind=="manual"){"Smart collection membership is determined by its rule"}
            check(db.rawQuery("SELECT 1 FROM images i WHERE i.image_id=? AND i.active=1 AND "+NexusArtworkCatalogStore.ELIGIBLE_SCOPE,
                arrayOf(imageId.toString())).use{it.moveToFirst()}){"Artwork unavailable. Refresh the source."}
            db.execSQL("INSERT OR IGNORE INTO fusion_collection_images(collection_id,image_id,ordinal,added_at_ms) SELECT ?,?,COALESCE(MAX(ordinal),-1)+1,? FROM fusion_collection_images WHERE collection_id=?",arrayOf(id,imageId,System.currentTimeMillis(),id))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun remove(id:String,imageId:Int){
        removeCount(id,imageId)
    }
    /** Intersect just this bounded registry prefix with the filtered manual
     * collection, including the core entries outside the resident pager.
     * Only identical stored URI values suppress a duplicate presentation. */
    fun manualVisibleUris(id:String,uris:List<String>,view:FusionCollectionOrder.View):Set<String>{
        require(uris.size in 1..100&&uris.none{it.isBlank()})
        val filter=FusionCollectionOrder.filter(view)
        val db=database.readableDatabase
        check(get(db,id).kind=="manual")
        return db.rawQuery("SELECT i.uri FROM images i JOIN fusion_collection_images m ON m.image_id=i.image_id "+
            "WHERE m.collection_id=? AND i.active=1 AND ("+NexusArtworkCatalogStore.ELIGIBLE_SCOPE+") AND ("+filter.sql+") "+
            "AND i.uri IN ("+uris.joinToString(","){"?"}+")",(listOf(id)+filter.args+uris).toTypedArray()).use{c->
            buildSet{while(c.moveToNext())add(c.getString(0))}
        }
    }
    fun memberIdsForUris(id:String,uris:List<String>):List<Int>{
        require(uris.size in 1..4&&uris.all{it.isNotBlank()})
        val db=database.readableDatabase
        check(get(db,id).kind=="manual")
        return db.rawQuery("SELECT i.image_id FROM images i JOIN fusion_collection_images m ON m.image_id=i.image_id WHERE m.collection_id=? AND i.active=1 AND "+
            NexusArtworkCatalogStore.ELIGIBLE_SCOPE+" AND i.uri IN ("+
            uris.joinToString(","){"?"}+") ORDER BY i.image_id",(listOf(id)+uris).toTypedArray()).use{c->
            buildList{while(c.moveToNext())add(c.getInt(0))}
        }
    }
    fun removeCount(id:String,imageId:Int):Int{
        val db=database.writableDatabase
        db.beginTransactionNonExclusive()
        try{
            check(get(db,id).kind=="manual")
            val removed=db.delete("fusion_collection_images","collection_id=? AND image_id=?",arrayOf(id,imageId.toString()))
            db.setTransactionSuccessful()
            return removed
        }finally{db.endTransaction()}
    }
}
