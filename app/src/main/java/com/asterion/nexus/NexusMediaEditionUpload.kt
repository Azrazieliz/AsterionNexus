package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.azrael.pixivdumpsync.NduSettings

/** Read-only admission for the existing reviewed TeraBox picker. This is
 * not an upload grant. The publisher must also hash the selected local
 * original under its intake lock and rejoin this decision before enqueue. */
internal object NexusMediaEditionUpload {
    internal fun videoSelection(arguments:MutableList<String>,assembliesOnly:Boolean):String {
        arguments+=NexusOriginalStore.sourceKey("exact-packet-assembly")
        arguments+=NexusOriginalStore.sourceKey("timeline-export")
        val single=if(assembliesOnly)"" else " OR (l.source_kind='nexus-video-edit' AND c.kind='derived_from')"
        // Both renderers write INDEXED only after byte verification and
        // derivative linkage. Keep these tests ahead of history pagination;
        // reject an ambiguous re-render of a project on both paths.
        return """FROM locations l JOIN originals o ON o.sha256=l.sha256
            JOIN jobs j ON j.job_key=l.origin_key
            WHERE l.account_key='device' AND l.source_kind IN ('nexus-assembly','nexus-video-edit')
            AND o.mime='video/mp4' AND o.byte_length>0 AND lower(substr(l.display_name,-4))='.mp4'
            AND j.stage='INDEXED' AND j.received=o.byte_length AND COALESCE(j.error_code,'')=''
            AND NOT EXISTS(SELECT 1 FROM locations other WHERE other.origin_key=l.origin_key
                AND other.source_kind=l.source_kind AND other.id<>l.id)
            AND EXISTS(SELECT 1 FROM content_relations c WHERE c.output_sha=l.sha256
                AND c.source_sha<>l.sha256
                AND c.operation=CASE l.source_kind WHEN 'nexus-assembly' THEN ? ELSE ? END
                AND (c.kind='assembled_from'$single))"""
    }

    internal fun indexedVideo(db:SQLiteDatabase,item:NexusRegistry.Item):Boolean{
        if(item.mime!="video/mp4" || !item.displayName.endsWith(".mp4",true))return false
        val args=ArrayList<String>()
        val selection=videoSelection(args,false)
        args.addAll(listOf(item.locationId.toString(),item.sha256,item.sourceKind,item.displayName,item.length.toString()))
        return db.rawQuery("""SELECT 1 $selection AND l.id=? AND l.sha256=? AND l.source_kind=?
            AND l.display_name=? AND o.byte_length=?""",args.toTypedArray()).use{it.moveToFirst()}
    }

    internal fun indexedBookAssembly(db:SQLiteDatabase,item:NexusRegistry.Item):Boolean{
        if(item.sourceKind!=NexusBookAssembly.KIND||item.accountKey!="device"||item.locationId<=0||
            item.mime !in setOf("application/zip","application/epub+zip")||item.length<=0)return false
        val extension=if(item.mime=="application/zip")".zip" else ".epub"
        if(!item.displayName.endsWith(extension,true))return false
        return db.rawQuery("""SELECT 1 FROM locations l JOIN originals o ON o.sha256=l.sha256
            JOIN jobs j ON j.job_key=l.origin_key WHERE l.id=? AND l.sha256=? AND l.source_kind=?
            AND l.account_key='device' AND o.byte_length=? AND j.stage='INDEXED' AND j.received=o.byte_length
            AND COALESCE(j.error_code,'')='' AND (SELECT COUNT(DISTINCT source_sha) FROM content_relations c
                WHERE c.output_sha=l.sha256 AND c.kind='assembled_from' AND c.operation=?)>=2 LIMIT 1""",
            arrayOf(item.locationId.toString(),item.sha256,NexusBookAssembly.KIND,item.length.toString(),
                NexusOriginalStore.sourceKey("ordered-book-assembly"))).use{it.moveToFirst()}
    }

    private fun acceptedBook(context:Context,registry:NexusRegistry,item:NexusRegistry.Item){
        // A CBZ lettering draft carries review JSON and original dialogue.
        // Never send that container through the final prose action.
        val ext=when(item.mime){
            "text/plain"->".txt"
            "application/epub+zip"->".epub"
            NexusDocxEdition.MIME->".docx"
            else->error("Not a finished English book")
        }
        check(item.displayName.endsWith(ext,true))
        val edition=NexusTranslationQueue.DB(context).use{helper->
            val db=helper.readableDatabase
            db.rawQuery(ACCEPTED_WORDING,arrayOf(item.sha256,item.locationId.toString())).use{row->
                check(row.moveToFirst()){"Review and accept this exact edition first."}
                val source=row.getString(0)
                val revision=row.getString(1)
                val language=row.getString(3)
                val receipt=Book(source,revision,row.getString(2),row.getLong(4),row.getString(6))
                check(row.getString(5)==NexusProseReview.run(source,revision) && !row.moveToNext())
                check(revision.endsWith(":passages-v1:$language:"+NexusProseReview.epoch(db,source,language)))
                receipt
            }
        }
        val original=checkNotNull(registry.findLocation(edition.location,edition.source))
        check(!NexusTranslationReadingReadiness.standaloneBook(context,original)){"A verified acquired book needs its canonical English EPUB"}
        val expected=if(original.mime=="application/pdf")"application/epub+zip" else original.mime
        check(original.mime==edition.mime && expected==item.mime && original.sha256!=item.sha256)
        check(NexusLoreStore(context).snapshot(edition.source).policy==edition.policy)
        check(registry.translationSourceMatches(item.sha256,edition.source,edition.revision))
        check(registry.findSourceIdentity("nexus-translation","device",
            edition.source+":"+edition.revision+":draft-v2")?.locationId==item.locationId)
    }

    internal val ACCEPTED_WORDING="""SELECT e.source_sha,e.revision,e.policy,e.language,t.source_location,e.run,e.mime
                FROM translation_locations t JOIN jobs j ON j.sha=t.source_sha
                    AND j.output=t.draft AND j.model=t.revision AND j.source_location=t.source_location
                JOIN prose_editions e ON e.source_sha=t.source_sha AND e.revision=t.revision
                    AND e.draft=t.draft AND e.language=j.language AND e.mime=j.mime
                WHERE t.draft=? AND t.draft_location=? AND j.language IN ('ja','ko','zh')
                    AND j.run_token IS NULL AND e.passages>0 AND e.parts=j.total
                    AND (${NexusTranslationQueue.REVIEW_DECISION})='wording'
                    AND (SELECT d.address='' AND d.decision='accepted' FROM prose_decisions d
                         WHERE d.run=e.run AND d.draft=e.draft ORDER BY d.id DESC LIMIT 1)
                LIMIT 2"""

    private data class Book(val source:String,val revision:String,val policy:String,val location:Long,val mime:String)

    /** Visibility is not approval. Re-open on the command and again in
     * the reviewed upload flow, never relying on this display-time result. */
    fun available(context:Context,item:NexusRegistry.Item):Boolean=try{
        val current=resolve(context,NexusLibraryProvider.uriForItem(context,item))
        current.locationId==item.locationId && current.sha256==item.sha256 &&
            current.displayName==item.displayName && current.length==item.length &&
            current.mime==item.mime && current.accountKey==item.accountKey && current.sourceKind==item.sourceKind
    }catch(_:Exception){false}

    /** Additional review veto, never an upload grant. Resolve the exact
     * issued location, not the first alias with these bytes. No file read. */
    @JvmStatic fun allowedForPublication(context:Context,item:NexusRegistry.Item):Boolean=when(item.sourceKind){
        "nexus-translation","nexus-comic-release"->{
            val registry=NexusRegistry(context)
            if(registry.localPresent(item))available(context,item)
            else runCatching{
                // Read-only retained publication recovery after certified
                // staging release. Keep private review authority; do not
                // demand another permanent local copy of the reading file.
                val exact=checkNotNull(registry.findLocation(item.locationId,item.sha256))
                check(NexusRegistry.sameDeviceChoice(exact,item)&&registry.recordedEvictionReadSurvivor(item)!=null)
                when(item.sourceKind){
                    "nexus-comic-release"->NexusComicRelease.requireCurrent(context,registry,item)
                    else->if(!NexusTranslationReadingReadiness.readyProse(context,item))acceptedBook(context,registry,item)else Unit
                }
                true
            }.getOrDefault(false)
        }
        // The worker may also be doing read-only relocation verification
        // after an MP4's temporary bytes were evicted. Check its exact
        // indexed render here; only resolve() and a new send require bytes.
        NexusBookAssembly.KIND->NexusRegistry(context).retainedResultIndex().use{indexedBookAssembly(it.readableDatabase,item)}
        NexusEpisodeSubtitleAssembly.KIND->NexusEpisodeSubtitleAssembly.admitted(context,item)
        "nexus-assembly","nexus-video-edit"->NexusRegistry(context).retainedResultIndex().use{
            indexedVideo(it.readableDatabase,item)
        }
        else->true
    }

    fun resolve(context:Context,uri:Uri):NexusRegistry.Item {
        val registry=NexusRegistry(context)
        val item=NexusLibraryProvider.selectedOriginal(context,uri)
        check(uri==NexusLibraryProvider.uriForItem(context,item) && item.accountKey=="device" && item.length>0)
        // No network fallback, no pin, no other same-digest location.
        registry.original(item)
        when(item.sourceKind){
            NexusEpisodeSubtitleAssembly.KIND->check(NexusEpisodeSubtitleAssembly.admitted(context,item)){"Reopen the verified subtitle companion."}
            "nexus-assembly","nexus-video-edit"->registry.retainedResultIndex().use{
                check(indexedVideo(it.readableDatabase,item)){"Reopen the completed MP4."}
            }
            NexusBookAssembly.KIND->registry.retainedResultIndex().use{
                check(indexedBookAssembly(it.readableDatabase,item)){"Reopen the completed assembled book."}
            }
            "nexus-translation"->if(!NexusTranslationReadingReadiness.readyProse(context,item))acceptedBook(context,registry,item)else Unit
            "nexus-comic-release"->NexusComicRelease.requireCurrent(context,registry,item)
            else->error("Not an independently issued edition")
        }
        return item
    }

    /** Browser and upload scopes are distinct IDs. Preserve prior source
     * account restrictions as well as any already recorded output binding. */
    fun requireDestination(context:Context,item:NexusRegistry.Item,browserScope:String){
        if(item.sourceKind==NexusEpisodeSubtitleAssembly.KIND)
            check(NexusEpisodeSubtitleAssembly.admitted(context,item,browserScope)){"Subtitle belongs to another assembly account"}
        val account=checkNotNull(NduSettings.uploadAccount(context,browserScope))
        check(account.browserScope==browserScope && NduSettings.stillAuthorized(context,account))
        val registry=NexusRegistry(context)
        registry.retainedResultIndex().use{helper->
            helper.readableDatabase.rawQuery("""WITH RECURSIVE lineage(sha) AS (
                SELECT ? UNION SELECT c.source_sha FROM content_relations c JOIN lineage l ON c.output_sha=l.sha
                  WHERE c.kind IN ('translated_from','assembled_from','derived_from'))
                SELECT 1 FROM remote_locations WHERE sha256 IN (SELECT sha FROM lineage) AND account<>?
                UNION ALL SELECT 1 FROM locations WHERE sha256 IN (SELECT sha FROM lineage)
                    AND ((source_kind='cloud-verified' AND account_key<>?) OR
                        ((source_kind LIKE 'downloader/%' OR source_kind='downloader-direct')
                            AND account_key<>'device' AND account_key<>?)) LIMIT 1""",
                arrayOf(item.sha256,browserScope,browserScope,account.scope)).use{
                check(!it.moveToFirst()){"This edition belongs to a different TeraBox account."}
            }
        }
    }
}
