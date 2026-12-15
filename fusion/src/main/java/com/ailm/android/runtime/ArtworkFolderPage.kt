package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase

/** A connected source is not a manual Fusion collection. Stable identity
 * here is the exact folder URI; a display label or legacy hash never routes
 * navigation, picks the cover, or authorizes an original. */
internal data class ArtworkFolderPage(val stamp:String,val rows:List<Row>,val hasNext:Boolean){
    data class Row(val uri:String,val label:String,val count:Int,
                   val original:String?,val preview:String?){
        fun legacy():Map<String,Any> = mapOf(
            "collection_id" to uri.hashCode(),"name" to label,"kind" to "dynamic",
            "image_count" to count,"metadata" to mapOf("folder_uri" to uri,"enabled" to true),
        )
    }

    companion object {
        private const val CHANGED="Artwork folders changed. Refresh to browse the current list."
        private const val VISIBLE="""
            f.enabled=1 AND f.folder_uri!='' AND NOT EXISTS(
                SELECT 1 FROM nexus_artwork_catalog_roots root
                LEFT JOIN nexus_artwork_catalog_accounts account ON account.account=root.account
                WHERE root.folder_uri=f.folder_uri AND COALESCE(account.authorized,0)=0)
        """

        fun read(db:SQLiteDatabase,query:String,page:Int,size:Int,expected:String?,
                 preview:((String)->String?)?,signal:android.os.CancellationSignal):ArtworkFolderPage{
            require(page>0&&size in 1..200)
            val stamp=FusionCollectionRevision.stamp(db)
            check(expected==null||expected==stamp){CHANGED}
            val term=query.trim()
            val names=linkedMapOf<String,String>()
            var skip=(page-1L)*size
            var start=if(term.isBlank())skip else 0L
            if(term.isBlank())skip=0
            var more=false
            // Names may be percent-encoded or backed by a provider-specific
            // document ID. Compare the actual displayed label, not a URI-wide
            // LIKE on a whole catalogue or a post-filter on the first page.
            while(!more){
                signal.throwIfCanceled()
                var read=0
                db.rawQuery("""SELECT f.folder_uri FROM library_folders f
                    WHERE $VISIBLE ORDER BY f.added_at_ms,f.folder_uri LIMIT 64 OFFSET ?""",
                    arrayOf(start.toString()),signal).use{rows->
                    while(rows.moveToNext()){
                        read++
                        val uri=rows.getString(0)
                        val label=FolderUriUtils.registeredName(uri)
                        if(term.isNotBlank()&&!label.contains(term,ignoreCase=true))continue
                        if(skip>0){skip--;continue}
                        if(names.size==size){more=true;break}
                        names[uri]=label
                    }
                }
                if(read<64)break
                start+=read
            }
            if(names.isEmpty()){
                check(stamp==FusionCollectionRevision.stamp(db)){CHANGED}
                return ArtworkFolderPage(stamp,emptyList(),false)
            }
            // Count and choose only visible members of this bounded page.
            // Max stable ID names one real eligible original, independent
            // of whichever rows the full-screen gallery has in memory.
            val slots=names.keys.joinToString(","){"?"}
            val evidence=mutableMapOf<String,Pair<Int,String>>()
            db.rawQuery("""WITH covers AS (
                    SELECT i.folder_uri,COUNT(*) AS members,MAX(i.image_id) AS cover_id
                    FROM images i WHERE i.active=1 AND i.filename NOT LIKE '.%'
                    AND i.folder_uri IN ($slots) AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
                    GROUP BY i.folder_uri)
                SELECT c.folder_uri,c.members,i.uri FROM covers c
                JOIN images i ON i.image_id=c.cover_id AND i.folder_uri=c.folder_uri""",
                names.keys.toTypedArray(),signal).use{rows->
                while(rows.moveToNext())evidence[rows.getString(0)]=rows.getInt(1) to rows.getString(2)
            }
            val items=names.map{(uri,label)->
                signal.throwIfCanceled()
                val item=evidence[uri]
                val original=if(preview!=null)item?.second?.takeIf(String::isNotBlank) else null
                Row(uri,label,item?.first?:0,original,original?.let{preview?.invoke(it)})
            }
            check(stamp==FusionCollectionRevision.stamp(db)){CHANGED}
            return ArtworkFolderPage(stamp,items,more)
        }
    }
}
