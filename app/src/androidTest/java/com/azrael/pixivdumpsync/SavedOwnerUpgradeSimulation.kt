package com.azrael.pixivdumpsync

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusRegistry
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoPublication
import com.azrael.galleryflow.GalleryArchive
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.Prefs
import com.azrael.galleryflow.SourceEntity
import com.azrael.galleryflow.SourceId
import java.util.UUID

/** A direct upgrade with populated, previously closed donor stores.
 * All bytes and database names are underneath a fresh disposable context.
 * Neither the SAF provider nor an account or publisher is opened. */
internal object SavedOwnerUpgradeSimulation {
    private const val ALBUM="legacy-album"
    private const val SITE="https://example.org/creator/"
    private const val ARTICLE="https://example.org/creator/album"
    private val source=SourceId.COSPLAYTELE
    private val publisher=source.wireName

    fun run(context:AcquisitionRecoverySimulation.IsolatedContext){
        val stores=listOf("galleryflow.db","videoflow.sqlite","nocturne_ndus_queue.db","nexus_registry_v1.sqlite")
        check(stores.none{context.getDatabasePath(it).exists()})
        val registry=NexusRegistry(context)
        val imageBytes="old synthetic drawing".toByteArray()
        val videoBytes="old synthetic clip".toByteArray()
        fun register(bytes:ByteArray,name:String,mime:String,kind:String,key:String)=
            registry.ingestForPublication(bytes.inputStream(),name,mime,kind,"device",key,bytes.size.toLong(),null)
        val image=register(imageBytes,"first.png","image/png","downloader/kyora","$publisher:$ALBUM:drawing")
        val clip=register(videoBytes,"saved.mp4","video/mp4","downloader/videos",ARTICLE)
        val otherImage=register(imageBytes,"other.png","image/png","downloader/kyora","$publisher:other:elsewhere")
        val otherClip=register(videoBytes,"other.mp4","video/mp4","downloader/videos",ARTICLE+"/elsewhere")
        check(otherImage.sha256==image.sha256&&otherImage.locationId!=image.locationId)
        check(otherClip.sha256==clip.sha256&&otherClip.locationId!=clip.locationId)
        registry.setFileRating(image.sha256,86)
        val imageUri=NexusLibraryProvider.uriFor(context,image.sha256).toString()
        val videoUri=NexusLibraryProvider.uriFor(context,clip.sha256).toString()
        val account=UUID.randomUUID().toString()
        check(context.getSharedPreferences("galleryflow_prefs",Context.MODE_PRIVATE).edit()
            .putBoolean("auto_sync",false).putString("blocked_for_creator","持ち物,blocked").commit())

        context.openOrCreateDatabase(stores[0],0,null).use{db->
            galleryEight(db)
            db.execSQL("INSERT INTO entities(source,entity_id,display_name,canonical_url,kind,selected,live_enabled,"+
                "live_cursor,backfill_page) VALUES(?,'creator','Creator',?,'site',1,0,'keep-cursor',714)",
                arrayOf(publisher,SITE))
            db.execSQL("INSERT INTO galleries(source,gallery_id,entity_id,canonical_url,title,tags_json,retrieved_at,"+
                "media_count,state) VALUES(?,?,'creator',?,'Retained','[\"owner\"]',102,2,'retrying')",
                arrayOf(publisher,ALBUM,ARTICLE))
            for((ordinal,media)in listOf("drawing","cancelled").withIndex()){
                db.execSQL("INSERT INTO media(source,media_id,gallery_id,entity_id,media_index,url,content_uri,filename,"+
                    "mime_type,bytes,sha256,state,updated_at) VALUES(?,?,?,'creator',?,?,?,'first.png','image/png',?,?,?,103)",
                    arrayOf(publisher,media,ALBUM,ordinal,ARTICLE+"/"+media,imageUri,imageBytes.size.toLong(),image.sha256,
                        if(ordinal==0)"retrying" else "cancelled"))
            }
            db.execSQL("INSERT INTO backfill_retries VALUES(?,'creator',?,?,'Retained',?,4,'owner hold')",
                arrayOf(publisher,ALBUM,ARTICLE,Long.MAX_VALUE))
            db.execSQL("INSERT INTO archive_receipts VALUES(?,'drawing',?,'[\"first.png\"]',104)",
                arrayOf(publisher,image.sha256))
            db.version=8
        }
        context.openOrCreateDatabase(stores[1],0,null).use{db->
            videoNine(db)
            db.execSQL("INSERT INTO watches(id,address,label,enabled,cursor,revision) "+
                "VALUES(42,?,'Creator',0,'watch-cursor','retained-revision')",arrayOf(SITE))
            db.execSQL("INSERT INTO videos(id,url,title,state,progress,saved_uri,lease,updated) "+
                "VALUES(67,?,'Retained','done',100,?,29,105)",arrayOf(ARTICLE,videoUri))
            db.execSQL("INSERT INTO videos(id,url,title,state,progress,lease,watch_id,updated) "+
                "VALUES(68,?,'Owner pause','paused',43,32,42,106)",arrayOf(ARTICLE+"/paused"))
            db.version=9
        }
        context.openOrCreateDatabase(stores[2],0,null).use{db->
            outboxFive(db)
            db.execSQL("INSERT INTO jobs(category,name,content_uri,state,remote_path,remote_size,remote_fs_id,"+
                "remote_md5,verified_at,account_scope,destination_folder) "+
                "VALUES('videos','saved.mp4',?,'VERIFIED','/Videos/saved.mp4',?,7001,?,107,?,'/Videos')",
                arrayOf(videoUri,clip.length,"a".repeat(32),account))
            db.execSQL("INSERT INTO jobs(category,name,content_uri,state,attempts,retry_after,account_scope,"+
                "destination_folder) VALUES('kyora','first.png',?,'PAUSED',3,?,?,'/Drawings')",
                arrayOf(imageUri,Long.MAX_VALUE,account))
            db.version=5
        }

        // First reopen migrates, second verifies that a cold reopen neither
        // resubmits the held rows nor replaces the exact owner with an alias.
        var firstLedger:Long?=null
        repeat(2){
            GalleryDb(context).use{helper->
                val db=helper.readableDatabase
                db.checkOne("SELECT 1 FROM entities WHERE selected=1 AND live_enabled=0 AND live_cursor='keep-cursor' AND backfill_page=714")
                db.checkOne("SELECT 1 FROM galleries WHERE tags_json='[\"owner\"]' AND state='retrying' AND media_count=2")
                db.checkOne("SELECT 1 FROM backfill_retries WHERE entity_id='creator' AND retry_after=9223372036854775807 AND attempts=4 AND last_error='owner hold'")
                db.checkOne("SELECT 1 FROM media WHERE state='cancelled' AND content_uri=?",imageUri)
                db.checkOne("SELECT 1 FROM media WHERE state='retrying' AND content_uri=? AND sha256=?",imageUri,image.sha256)
                db.checkOne("SELECT 1 FROM archive_receipts WHERE primary_sha256=? AND members_json='[\"first.png\"]' AND verified_at=104",image.sha256)
                db.checkOne("SELECT 1 WHERE NOT EXISTS(SELECT 1 FROM native_gallery_history)")
                val card=helper.galleryCards("creator",1,source).single()
                check(card.hasReceipt&&card.previewUrl==null)
                checkLocal(Uri.parse(checkNotNull(card.firstUri)),image.locationId)
            }
            val site=SourceEntity(source,"creator","Creator",SITE,"site")
            check(Prefs.siteExcludedTags(context,site)=="持ち物,blocked")
            check(!context.getSharedPreferences("galleryflow_prefs",0).getBoolean("auto_sync",true))
            VideoDb(context).use{helper->
                val db=helper.readableDatabase
                db.checkOne("SELECT 1 FROM watches WHERE id=42 AND enabled=0 AND cursor='watch-cursor' AND revision='retained-revision'")
                db.checkOne("SELECT 1 FROM videos WHERE id=68 AND watch_id=42 AND state='paused' AND lease=32 AND progress=43")
                db.checkOne("SELECT 1 FROM videos WHERE id=67 AND state='done' AND saved_uri=? AND lease=29 AND publication_scope IS NULL",videoUri)
            }
            NduCloudQueue(context).use{queue->
                val old=checkNotNull(queue.savedOriginalPublication(videoUri,account,"videos","saved.mp4","/Videos",null))
                check(old.ledgerId>0&&(firstLedger==null||firstLedger==old.ledgerId))
                firstLedger=old.ledgerId
                check(old.path=="/Videos/saved.mp4"&&old.fsId==7001L&&old.size==clip.length&&old.verifiedAt==107L)
                check(old.state=="VERIFY_PENDING"&&!old.receiptValid&&old.sha256==null&&old.folderId==null)
                check(queue.savedOriginalPublication(videoUri,account,"videos","other.mp4","/Videos",null)==null)
                val paused=checkNotNull(queue.savedOriginalPublication(imageUri,account,"kyora","first.png","/Drawings",null))
                check(paused.state=="PAUSED"&&paused.retryAt==Long.MAX_VALUE&&paused.attempts==3)
                queue.readableDatabase.checkOne("SELECT 1 WHERE (SELECT count(*) FROM jobs)=2")
            }
            val drawing=GalleryArchive.page(context,source,ALBUM,null).rows.single()
            val article=GalleryArchive.relatedVideos(context,source,ALBUM,null).rows.single()
            checkLocal(checkNotNull(drawing.current(context).local).uri,image.locationId)
            checkLocal(checkNotNull(article.current(context).local).uri,clip.locationId)
            val reopened=NexusRegistry(context)
            check(reopened.fileRating(image.sha256)==86)
            check(reopened.original(image).readBytes().contentEquals(imageBytes))
            check(reopened.original(clip).readBytes().contentEquals(videoBytes))
        }
    }

    private fun checkLocal(uri:Uri,location:Long){
        check(uri.getQueryParameter("location")==location.toString()&&uri.getQueryParameter("localReceipt")=="1")
    }
    private fun SQLiteDatabase.checkOne(sql:String,vararg args:String){
        rawQuery(sql,args).use{c->check(c.moveToFirst()&&c.getInt(0)==1&&!c.moveToNext())}
    }
    // Gallery v8 in 199028bf^; retain the pre-owner composite retry key.
    private fun galleryEight(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE entities( source TEXT NOT NULL, entity_id TEXT NOT NULL, display_name TEXT NOT NULL, canonical_url TEXT NOT NULL, kind TEXT NOT NULL, selected INTEGER NOT NULL DEFAULT 1, live_enabled INTEGER NOT NULL DEFAULT 1, archived INTEGER NOT NULL DEFAULT 0, live_cursor TEXT, backfill_page INTEGER NOT NULL DEFAULT 0, last_sync_at INTEGER, last_error TEXT, PRIMARY KEY(source, entity_id) )")
        db.execSQL("CREATE TABLE galleries( source TEXT NOT NULL, gallery_id TEXT NOT NULL, entity_id TEXT NOT NULL, canonical_url TEXT NOT NULL, title TEXT NOT NULL, tags_json TEXT, published_at TEXT, retrieved_at INTEGER, media_count INTEGER NOT NULL DEFAULT 0, state TEXT NOT NULL DEFAULT 'unseen', last_error TEXT, PRIMARY KEY(source, gallery_id) )")
        db.execSQL("CREATE TABLE media( source TEXT NOT NULL, media_id TEXT NOT NULL, gallery_id TEXT NOT NULL, entity_id TEXT NOT NULL, media_index INTEGER NOT NULL, url TEXT NOT NULL, normalized_url TEXT, referer TEXT, content_uri TEXT, filename TEXT, mime_type TEXT, bytes INTEGER, sha256 TEXT, ahash64 TEXT, duplicate_of TEXT, state TEXT NOT NULL DEFAULT 'unseen', updated_at INTEGER NOT NULL, PRIMARY KEY(source, media_id) )")
        db.execSQL("CREATE TABLE identity_aliases( canonical_identity TEXT NOT NULL, source TEXT NOT NULL, source_entity_id TEXT NOT NULL, confidence TEXT NOT NULL DEFAULT 'explicit', PRIMARY KEY(source, source_entity_id) )")
        db.execSQL("CREATE TABLE events( id INTEGER PRIMARY KEY AUTOINCREMENT, event_type TEXT NOT NULL, payload_json TEXT NOT NULL, created_at INTEGER NOT NULL )")
        db.execSQL("CREATE INDEX idx_media_hash ON media(sha256)")
        db.execSQL("CREATE TABLE IF NOT EXISTS archive_receipts( source TEXT NOT NULL,media_id TEXT NOT NULL,primary_sha256 TEXT NOT NULL, members_json TEXT NOT NULL,verified_at INTEGER NOT NULL, PRIMARY KEY(source,media_id))")
        db.execSQL("CREATE TABLE IF NOT EXISTS legacy_catalog_migrations( digest TEXT PRIMARY KEY, applied_at INTEGER NOT NULL, receipt_json TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS legacy_catalog_rows( digest TEXT NOT NULL, table_name TEXT NOT NULL, row_key TEXT NOT NULL, payload_json TEXT NOT NULL, applied_json TEXT, PRIMARY KEY(digest,table_name,row_key))")
        db.execSQL("CREATE TABLE IF NOT EXISTS backfill_retries ( source TEXT NOT NULL, entity_id TEXT NOT NULL, gallery_id TEXT NOT NULL, canonical_url TEXT NOT NULL, title TEXT NOT NULL, retry_after INTEGER NOT NULL DEFAULT 0, attempts INTEGER NOT NULL DEFAULT 0, last_error TEXT, PRIMARY KEY(source, gallery_id) )")
        db.execSQL("CREATE INDEX idx_media_gallery ON media(source, gallery_id)")
        db.execSQL("CREATE INDEX idx_gallery_retries_due ON backfill_retries(source,entity_id,retry_after)")
    }
    // Video v9 in 214ca22f^, prior to the episode admission columns.
    private fun videoNine(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE watches(id INTEGER PRIMARY KEY, address TEXT UNIQUE NOT NULL, label TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 1, last_check INTEGER NOT NULL DEFAULT 0, error TEXT, cursor TEXT, backfill_complete INTEGER NOT NULL DEFAULT 0, revision TEXT NOT NULL)")
        db.execSQL("CREATE TABLE videos(id INTEGER PRIMARY KEY, url TEXT UNIQUE NOT NULL, title TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'queued', progress INTEGER NOT NULL DEFAULT 0, saved_uri TEXT, error TEXT, watch_id INTEGER NOT NULL DEFAULT 0, updated INTEGER NOT NULL DEFAULT 0, attempts INTEGER NOT NULL DEFAULT 0, retry_after INTEGER NOT NULL DEFAULT 0, request_origin TEXT NOT NULL DEFAULT 'user', lease INTEGER NOT NULL DEFAULT 0, heartbeat_at INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX video_queue ON videos(state, updated)")
        VideoPublication.install(db)
        CreatorTransferGrant.install(db)
        CreatorTransferGrant.installRoutes(db)
    }
    private fun outboxFive(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE jobs(category TEXT NOT NULL,name TEXT NOT NULL,content_uri TEXT NOT NULL,state TEXT NOT NULL DEFAULT 'PENDING',attempts INTEGER NOT NULL DEFAULT 0,retry_after INTEGER NOT NULL DEFAULT 0,last_error TEXT,remote_path TEXT,remote_size INTEGER,remote_fs_id INTEGER,remote_md5 TEXT,verified_at INTEGER,account_scope TEXT NOT NULL DEFAULT '',destination_folder TEXT,PRIMARY KEY(category,content_uri,account_scope))")
    }
}
